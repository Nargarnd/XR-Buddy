package dev.nargarnd.xrbuddy.util

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import dev.nargarnd.xrbuddy.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The last time XR Buddy closed by an error (#194), kept for the next start. The main screen shows
 * it ("XR Buddy closed last time", with Copy and Dismiss); the device report, Settings ›
 * Diagnostics & logs and diag `crash` include it. It comes from one of two sources:
 *  - an uncaught exception: the handler of [install] writes the stack trace, then gives the
 *    exception to the handler that was there before (Android's, which closes the app);
 *  - Android's record of how the last process ended ([ApplicationExitInfo]): a native crash, an
 *    "app not responding", or a crash that the handler did not record. Read at the next start.
 *
 * One small file in the app's no-backup files. It holds the app's version, the phone's model,
 * Android version, chip and build fingerprint, and the error ([scrub]: no paths in shared storage,
 * no IPv4 addresses): no app lists, account names or serial numbers.
 */
object CrashRecord {
    /** [id]: when the record was written; Dismiss keeps it, so the notice stays closed for this record. */
    data class Record(val id: Long, val text: String) {
        /** The error, in one line, for the notice. */
        val headline: String get() = headlineOf(text)
    }

    private val _last = MutableStateFlow<Record?>(null)
    /** The last record, also after Dismiss; null when the app never closed by an error. */
    val last: StateFlow<Record?> = _last

    private val _unseen = MutableStateFlow<Record?>(null)
    /** [last] until the user dismisses it: the main screen's notice. */
    val unseen: StateFlow<Record?> = _unseen

    private fun file(context: Context) = File(context.noBackupFilesDir, FILE)
    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * Records an uncaught exception, then hands it on to the handler that was there before.
     * [starting]: true while the app's start (`XrBuddyApp.onCreate`) has not ended.
     */
    fun install(context: Context, starting: () -> Boolean) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try {
                val during = if (runCatching(starting).getOrDefault(false)) "the app's start" else "use"
                write(app, format(System.currentTimeMillis(), "${thread.name} thread", during, e.stackTraceToString()))
            } catch (_: Throwable) {
                // Nothing more to do: Android's own handler still reports the crash.
            }
            if (previous != null) previous.uncaughtException(thread, e)
            else { android.os.Process.killProcess(android.os.Process.myPid()); kotlin.system.exitProcess(10) }
        }
    }

    /**
     * Reads the record, and adds Android's record of the last process's end when that was an error
     * the handler did not write. Off the main thread: it reads a file and asks Android.
     */
    fun load(context: Context, log: (String) -> Unit) {
        try {
            val f = file(context)
            val prefs = prefs(context)
            exitRecord(context, if (f.exists()) f.lastModified() else null, prefs.getLong(KEY_EXIT_SEEN, 0L))?.let { (exitAt, text) ->
                prefs.edit().putLong(KEY_EXIT_SEEN, exitAt).apply()
                if (text != null) { write(context, text); log("Crash record: Android reports the last end as ${headlineOf(text)}") }
            }
            val record = if (f.exists()) Record(f.lastModified(), f.readText()) else null
            _last.value = record
            _unseen.value = record?.takeIf { it.id != prefs.getLong(KEY_SEEN, 0L) }
            record?.let { log("Crash record: XR Buddy closed last time: ${it.headline}") }
        } catch (e: Exception) {
            log("Crash record: can't be read: $e")
        }
    }

    /** The notice's Dismiss: the record stays for the device report and Diagnostics. */
    fun dismiss(context: Context) {
        val r = _unseen.value ?: return
        prefs(context).edit().putLong(KEY_SEEN, r.id).apply()
        _unseen.value = null
    }

    /** Diag `crash:forget`: the record is deleted. */
    fun forget(context: Context) {
        file(context).delete()
        _last.value = null
        _unseen.value = null
    }

    /** The handler (any thread) and [load] can write at the same time. */
    private fun write(context: Context, text: String) = synchronized(this) {
        val f = file(context)
        f.parentFile?.mkdirs()
        f.writeText(text)
    }

    /**
     * Android's record of the newest end of the app's main process: its time, and the text of a
     * record to write (null when it needs none). Null when there is no end newer than [seenExitAt].
     */
    private fun exitRecord(context: Context, fileAt: Long?, seenExitAt: Long): Pair<Long, String?>? {
        val am = context.getSystemService(ActivityManager::class.java)
        val exit = am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
            .firstOrNull { it.processName == context.packageName } ?: return null
        if (exit.timestamp <= seenExitAt) return null
        val kind = when (exit.reason) {
            ApplicationExitInfo.REASON_CRASH -> ExitKind.Crash
            ApplicationExitInfo.REASON_CRASH_NATIVE -> ExitKind.NativeCrash
            ApplicationExitInfo.REASON_ANR -> ExitKind.NotResponding
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> ExitKind.StartFailed
            else -> null
        }
        if (kind == null || !recordsExit(kind, exit.timestamp, fileAt)) return exit.timestamp to null
        val detail = buildString {
            append("Android's record: ${kind.label}")
            if (kind == ExitKind.NativeCrash) append(" (signal ${exit.status})")
            exit.description?.let { append(": $it") }
            if (kind == ExitKind.NotResponding) mainThreadOf(exit)?.let { append("\n").append(it) }
        }
        return exit.timestamp to format(exit.timestamp, "process ${exit.pid}", "not known (Android's record)", detail)
    }

    /** The main thread's part of an "app not responding" trace, or null. */
    private fun mainThreadOf(exit: ApplicationExitInfo): String? = runCatching {
        exit.traceInputStream?.bufferedReader()?.use { r ->
            r.lineSequence().dropWhile { !it.startsWith("\"main\"") }.takeWhile { it.isNotBlank() }.take(60).joinToString("\n")
        }?.ifEmpty { null }
    }.getOrNull()

    /** How the process ended, for a record. */
    internal enum class ExitKind(val label: String) {
        Crash("crash"), NativeCrash("native crash"), NotResponding("app not responding"), StartFailed("start failed"),
    }

    /**
     * An end that Android recorded at [exitAt] gets a record of its own: an error of [kind], unless
     * it is a crash the handler wrote down ([fileAt], written a moment before the process ended).
     */
    internal fun recordsExit(kind: ExitKind?, exitAt: Long, fileAt: Long?): Boolean = when (kind) {
        null -> false
        ExitKind.Crash -> fileAt == null || fileAt < exitAt - HANDLER_SLACK_MS
        else -> true
    }

    /** The record's text: [error] is the stack trace (its first line names the exception). */
    internal fun format(
        atMs: Long, where: String, during: String, error: String,
        version: String = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}, ${BuildConfig.BUILD_TYPE})",
        phone: String = "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}",
        fingerprint: String = Build.FINGERPRINT,
    ): String = buildString {
        appendLine("XR Buddy closed last time")
        appendLine("Time: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date(atMs))}")
        appendLine("App: XR Buddy $version")
        appendLine("Phone: $phone")
        appendLine("Build: $fingerprint")
        appendLine("During: $during, $where")
        append("Error: ").append(scrub(error.trim()).take(MAX_ERROR_CHARS))
    }

    /**
     * [text] without what can name the user's files or network: a path in shared storage keeps
     * only its extension (a film's name), and an IPv4 address (a Moonlight PC's) becomes a mark.
     */
    internal fun scrub(text: String): String = text
        .replace(STORAGE_FILE) { m -> "<file>.${m.groupValues[1]}" }
        .replace(STORAGE_PATH, "<file>")
        .replace(IPV4, "<address>")

    /** A file in shared storage, spaces in its name included, up to its extension. */
    private val STORAGE_FILE = Regex("""(?:/storage/|/sdcard/|/mnt/media_rw/)[^\n'"<>]*?\.([A-Za-z0-9]{1,5})(?=$|[\s'"),:;\]>])""", RegexOption.MULTILINE)
    /** Any other path in shared storage (a folder, a name with no extension), up to a space, quote or bracket. */
    private val STORAGE_PATH = Regex("""(?:/storage/|/sdcard/|/mnt/media_rw/)[^\s'"()\[\]<>,;]*""")
    private val IPV4 = Regex("""\b(?:\d{1,3}\.){3}\d{1,3}\b""")

    /** The first line after "Error: ", or "unknown error". */
    internal fun headlineOf(text: String): String =
        text.lineSequence().firstOrNull { it.startsWith(ERROR) }?.removePrefix(ERROR)?.trim()?.ifEmpty { null } ?: "unknown error"

    private const val FILE = "last-crash.txt"
    private const val PREFS = "crash_record"
    private const val KEY_SEEN = "dismissed"
    private const val KEY_EXIT_SEEN = "exitSeen"
    private const val ERROR = "Error: "
    /** The handler writes its file a moment before the process ends; a minute is ample. */
    private const val HANDLER_SLACK_MS = 60_000L
    private const val MAX_ERROR_CHARS = 16_000
}
