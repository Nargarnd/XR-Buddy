package dev.nargarnd.xrbuddy.session

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.RemoteException
import android.os.SystemClock
import dev.nargarnd.xrbuddy.BuildConfig
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.shell.ShellClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit

/**
 * The other XR Buddy build on this phone. The debug build has its own id, so it installs next to the
 * release, and only one of the two may drive the glasses at a time.
 *
 * The debug build is the one under test: starting it takes the glasses from the release, which
 * stops its session. The release never takes them from the debug build: its Start is greyed out
 * while the debug build holds them, and it doesn't auto-start then.
 *
 * A build holds the glasses from a session start until a requested stop or until the glasses are
 * unplugged ([SessionManager]); the restarts in between (on Android 17 every canvas switch re-plugs
 * the display) keep the hold. The two builds talk through [SiblingProvider], which answers the other
 * build's package and no one else.
 *
 * A call to the provider starts the other build's process when it isn't running, and a build woken
 * that way could start a session the user had just stopped by force-stopping it. So
 * the other build is only asked while its process runs, which the shell tells ([running]). A build
 * whose process doesn't run can't drive the glasses: it counts as not holding them.
 */
class SiblingBuild(private val context: Context, private val shell: ShellClient, private val log: (String) -> Unit) {
    /** The other build's application id. */
    val id: String = BuildConfig.SIBLING_ID

    /** True in the debug build: it takes the glasses; the release gives them up. */
    val takesOver: Boolean = BuildConfig.DEBUG

    private val _holds = MutableStateFlow(false)

    /** Whether the other build holds the glasses, as it last said. For the UI; decisions ask [state]. */
    val holds: StateFlow<Boolean> = _holds

    /** The other build's name as the launcher shows it ("XR Buddy", "XR Buddy debug"). */
    val name: String
        get() = try {
            context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(id, 0)).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            id
        }

    fun installed(): Boolean = try {
        context.packageManager.getPackageInfo(id, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    /** What the other build says; null when it isn't installed, isn't running or doesn't answer. Blocking IPC. */
    fun state(): State? {
        val b = call(METHOD_STATE)
        _known.value = true
        if (b == null) return null
        return State(holding = b.getBoolean(KEY_HOLDING), busy = b.getBoolean(KEY_BUSY)).also { learned(it.holding) }
    }

    /**
     * Called (on the thread that learned it) each time the other build says it holds the glasses,
     * in an answer to [state] or by telling us. Set by the session: a build that doesn't hold them
     * closes its own USB link then, or the other build's link can't connect until ours idles out.
     */
    @Volatile var onOtherHolds: (() -> Unit)? = null

    private fun learned(holding: Boolean) {
        _holds.value = holding
        if (holding) onOtherHolds?.invoke()
    }

    /** [state] was asked once (answered or not), or the other build told us. */
    private val _known = MutableStateFlow(false)

    /** Whether the other build's word on the glasses is known yet: until then it may hold them. For the UI. */
    val known: StateFlow<Boolean> = _known

    /**
     * Whether the other build may be driving the glasses: installed, and holding them by its last
     * word, or not asked yet (just after this process started). Not blocking on IPC.
     */
    fun mayHoldGlasses(): Boolean = installed() && (!_known.value || _holds.value)

    /** Asks the other build to stop its session and give up the glasses; true when it agreed. Blocking IPC. */
    fun requestYield(): Boolean = call(METHOD_YIELD)?.getBoolean(KEY_OK) == true

    /** Tells the other build whether this one holds the glasses now. Blocking IPC. */
    fun tell(holding: Boolean) {
        call(METHOD_CHANGED, Bundle().apply { putBoolean(KEY_HOLDING, holding) })
    }

    /** The other build told us (through [SiblingProvider]). */
    internal fun received(holding: Boolean) { _known.value = true; learned(holding) }

    /** When this object was made: just after the process started, the shell service is still binding. */
    private val createdAt = SystemClock.uptimeMillis()

    /**
     * Whether the other build's process runs, by the shell's `pidof`; null when the shell can't
     * tell (Shizuku not running or not allowed). Within [SHELL_WAIT_MS] of this process's start it
     * waits for the shell service to bind (about 0.35 s on the POCO F8 Ultra). Blocking IPC.
     */
    fun running(): Boolean? = check().also { lastRunning = it }

    /** The last [running] answer, for the diag. */
    @Volatile var lastRunning: Boolean? = null
        private set

    private fun check(): Boolean? {
        val service = shell.service ?: run {
            val wait = createdAt + SHELL_WAIT_MS - SystemClock.uptimeMillis()
            if (wait <= 0) return null
            // Unavailable is waited out: Shizuku's binder arrives a moment after the start. No
            // permission, or a failure, stays so until the user acts.
            runBlocking {
                withTimeoutOrNull(wait) {
                    shell.state.first { it is ShellClient.State.Ready || it is ShellClient.State.NeedsPermission || it is ShellClient.State.Failed }
                }
            }
            shell.service
        } ?: return null
        val t0 = SystemClock.uptimeMillis()
        val output = try {
            service.exec(runningCommand(id))
        } catch (e: RemoteException) {
            logOnce("Can't tell whether $id runs (asking it anyway): $e")
            null
        }
        lastCheckMs = SystemClock.uptimeMillis() - t0
        return parseRunning(output).also { if (it == null && output != null) logOnce("Can't tell whether $id runs (asking it anyway): '${output.trim().take(120)}'") }
    }

    /** How long the last [running] check took through the shell, in ms; -1 before the first. For the diag. */
    @Volatile var lastCheckMs = -1L
        private set

    @Volatile private var lastLogged: String? = null
    private fun logOnce(line: String) { if (line != lastLogged) { lastLogged = line; log(line) } }

    private fun call(method: String, extras: Bundle? = null): Bundle? {
        if (!installed()) { _holds.value = false; return null }
        // Not running: asking would start it. When the shell can't tell, ask anyway: the other build
        // may hold the glasses, and only its answer says so.
        if (running() == false) { _holds.value = false; return null }
        return runCatching { context.contentResolver.call(authority(id), method, null, extras) }
            .onFailure { log("Other build ($id) didn't answer $method: ${it.message}") }
            .getOrNull()
    }

    /** [holding]: it holds the glasses; [busy]: its session isn't idle (running, starting or stopping). */
    data class State(val holding: Boolean, val busy: Boolean)

    /** What a requested start does, given what the other build said ([Rules.startByHand]). */
    enum class Start { Go, TakeOver, Refuse }

    /**
     * Who may start, as pure functions of what each build knows. [other] is the other build's answer,
     * null when it isn't installed, isn't running or doesn't answer (nothing to settle with).
     */
    object Rules {
        /**
         * Auto-start (plug-in, Shizuku ready, a display back after a re-plug). With the other build
         * installed, the debug build ([takesOver]) only resumes a session it holds; the release only
         * starts when the debug build neither holds the glasses nor runs or winds down a session.
         */
        fun autoStart(installed: Boolean, takesOver: Boolean, holding: Boolean, other: State?): Boolean = when {
            !installed -> true
            takesOver -> holding
            else -> other == null || (!other.holding && !other.busy)
        }

        /**
         * Start asked for by hand (Start, tile, diag): the debug build takes over, the release gives
         * way, also while a debug session still winds down (its display restore would race ours).
         */
        fun startByHand(takesOver: Boolean, other: State?): Start = when {
            other == null || (!other.holding && !other.busy) -> Start.Go
            takesOver -> Start.TakeOver
            else -> Start.Refuse
        }

        /** Any other start (a mode change restarting the session) by a build that doesn't hold the glasses. */
        fun startWithoutHold(other: State?): Boolean = other?.holding != true

        /**
         * The other build holds the glasses: whether this one closes its USB link now.
         * Not when it holds them itself; not while its session runs or winds down ([idle] false:
         * the yield path closes the link once its stop is done). An Error state counts as idle.
         */
        fun closeLink(holding: Boolean, idle: Boolean): Boolean = !holding && idle
    }

    companion object {
        const val METHOD_STATE = "state"
        const val METHOD_YIELD = "yield"
        const val METHOD_CHANGED = "changed"
        const val KEY_HOLDING = "holding"
        const val KEY_BUSY = "busy"
        const val KEY_OK = "ok"

        /** How long after the process start [running] waits for the shell service. */
        const val SHELL_WAIT_MS = 3_000L

        fun authority(applicationId: String) = "$applicationId.sibling"

        /** A shell command that prints `running` or `stopped`: whether a process named [applicationId] runs. */
        fun runningCommand(applicationId: String) = "pidof $applicationId >/dev/null && echo running || echo stopped"

        /** [runningCommand]'s output: true, false, or null for anything else (no `pidof`, an error). */
        fun parseRunning(output: String?): Boolean? = when (output?.trim()) {
            "running" -> true
            "stopped" -> false
            else -> null
        }
    }
}

/**
 * [SiblingBuild]'s endpoint. Exported, but every call from a uid that doesn't own the other build's
 * package is refused; the release also wants that package to be a debuggable app, which no app from
 * a store is. Calls arrive on binder threads.
 */
class SiblingProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val ctx = context ?: return null
        val callers = ctx.packageManager.getPackagesForUid(Binder.getCallingUid())
        if (callers?.contains(BuildConfig.SIBLING_ID) != true) throw SecurityException("Only ${BuildConfig.SIBLING_ID} may call this")
        if (!BuildConfig.DEBUG) {
            val info = try { ctx.packageManager.getApplicationInfo(BuildConfig.SIBLING_ID, 0) } catch (_: PackageManager.NameNotFoundException) { null }
            if (info == null || info.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) throw SecurityException("${BuildConfig.SIBLING_ID} is not a debug build")
        }
        val app = XrBuddyApp.from(ctx)
        // A call can wake this process up: providers are published before Application.onCreate ends.
        if (!app.ready.await(10, TimeUnit.SECONDS)) return null
        return app.session.onSiblingCall(method, extras)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?) = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
