package dev.nargarnd.xrbuddy.media.depth

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import dev.nargarnd.xrbuddy.BuildConfig
import dev.nargarnd.xrbuddy.text.us
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.zip.ZipFile
import kotlin.math.sqrt

/**
 * The Snapdragon NPU for the depth model, with Qualcomm's QNN runtime supplied by the
 * user. Qualcomm's licence doesn't fit GPL-3.0, so the APK carries only Google's two LiteRT
 * libraries for Qualcomm NPUs (Apache-2.0); the user downloads Qualcomm's `qnn-runtime` AAR once
 * (Settings › 3D), and this class checks it against [RELEASES] before anything in it is
 * loaded (native code in this process could use the Shizuku shell connection), keeps the libraries
 * this chip needs in [dir], compiles both depth models once and keeps them in LiteRT's compile
 * cache. The GPU stays the default until all of that has worked, and is the fallback for any error.
 */
class NpuRuntime(private val context: Context, private val log: (String) -> Unit) {

    /** A Qualcomm runtime release this app knows: the Maven Central AAR and its SHA-256. */
    data class Release(val version: String, val sha256: String, val bytes: Long) {
        val fileName get() = "qnn-runtime-$version.aar"
        val url get() = "https://repo1.maven.org/maven2/com/qualcomm/qti/qnn-runtime/$version/$fileName"
        val megabytes get() = (bytes + 500_000) / 1_000_000
    }

    sealed interface State {
        /** This phone can't use it; [reason] is shown on the greyed row. */
        data class Unavailable(val reason: String) : State
        data object NotSetUp : State
        /** [percent] is null until the size is known. */
        data class Downloading(val percent: Int?) : State
        data object Checking : State
        data class Preparing(val step: String) : State
        data class Ready(val version: String, val enabled: Boolean) : State
        /** Setup stopped; [message] says what to do, [detail] which step failed and how. The GPU is used. */
        data class Failed(val message: String, val detail: String) : State
    }

    private val prefs = context.getSharedPreferences("npu", Context.MODE_PRIVATE)
    /** Setup: download, checks, unpacking, compiles. One step at a time. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    /**
     * Background compiles for a depth engine that started on the GPU, and [remove] /
     * [forgetCompiled], which must not delete files under a compile that is reading or writing them.
     */
    private val compiler = Executors.newSingleThreadExecutor { Thread(it, "npu-compile").apply { isDaemon = true } }
    /** Engines waiting for a background compile, by profile. */
    private val waiting = mutableMapOf<DepthEngine.Profile, MutableList<() -> Unit>>()

    val hexagon: Int? = hexagonFor(Build.SOC_MANUFACTURER, Build.SOC_MODEL)
    private val unavailable: String? = unavailableReason(Build.SOC_MANUFACTURER, Build.SOC_MODEL)

    private val _state = MutableStateFlow(initialState())
    val state: StateFlow<State> = _state

    private val root get() = File(context.noBackupFilesDir, "npu")
    private val cacheDir get() = File(context.noBackupFilesDir, "npu-cache")
    private fun versionDir(version: String) = File(root, version)
    /** Where a file being set up is copied first: everything is checked and unpacked from this copy. */
    private val incoming get() = File(context.cacheDir, "npu-incoming.aar")

    /** The version being set up, before it is [State.Ready]. */
    @Volatile private var preparing: String? = null
    private val activeVersion: String? get() = preparing ?: (_state.value as? State.Ready)?.version

    /** The installed runtime's folder, when it is set up and turned on: depth engines use the NPU then. */
    val dir: File? get() = (_state.value as? State.Ready)?.takeIf { it.enabled }?.let { versionDir(it.version) }

    init {
        if (unavailable == null) {
            if (prefs.getLong(KEY_DOWNLOAD, -1L) >= 0) {
                // A download that was running when the app stopped: pick it up.
                _state.value = State.Downloading(null)
                scope.launch { followDownload() }
            } else scope.launch {
                // Left behind by a setup the app didn't finish (it was closed or died).
                context.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS)?.listFiles()
                    ?.filter { it.name.startsWith("qnn-runtime-") }?.forEach { it.delete() }
                incoming.delete()
                root.listFiles()?.filter { it.name.endsWith(".tmp") || it.name != prefs.getString(KEY_VERSION, null) }?.forEach { it.deleteRecursively() }
            }
        }
    }

    private fun initialState(): State {
        unavailable?.let { return State.Unavailable(it) }
        val version = prefs.getString(KEY_VERSION, null)
        if (version == null || RELEASES.none { it.version == version } || !versionDir(version).isDirectory) return State.NotSetUp
        return State.Ready(version, prefs.getBoolean(KEY_ENABLED, true))
    }

    // ---- setup ------------------------------------------------------------------------------------

    /** Downloads [LATEST] with Android's download manager, then sets it up. */
    fun download() {
        if (unavailable != null || busy) return
        val folder = context.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS)
            ?: return fail("The phone's storage isn't available right now. Try again in a moment.", "no external files dir")
        if (!enoughSpace()) return
        File(folder, LATEST.fileName).delete() // the download manager would name a second copy "-1"
        val id = runCatching {
            val request = DownloadManager.Request(Uri.parse(LATEST.url))
                .setTitle("Qualcomm runtime for faster AI 3D")
                .setDescription(LATEST.fileName)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                .setDestinationInExternalFilesDir(context, android.os.Environment.DIRECTORY_DOWNLOADS, LATEST.fileName)
            context.getSystemService(DownloadManager::class.java).enqueue(request)
        }.getOrElse {
            return fail("Android's download manager isn't available. Turn it on in the phone's settings, or download the file in a browser and tap \"I already have the file\".", "enqueue: $it")
        }
        prefs.edit().putLong(KEY_DOWNLOAD, id).apply()
        log("NPU: downloading ${LATEST.url} (download $id)")
        _state.value = State.Downloading(null)
        scope.launch { followDownload() }
    }

    private suspend fun followDownload() {
        val dm = context.getSystemService(DownloadManager::class.java)
        val id = prefs.getLong(KEY_DOWNLOAD, -1L)
        while (true) {
            val (status, percent) = runCatching {
                dm.query(DownloadManager.Query().setFilterById(id))?.use { c ->
                    if (!c.moveToFirst()) return@use DownloadManager.STATUS_FAILED to null
                    val done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                    val total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                    c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) to (if (total > 0) (100 * done / total).toInt() else null)
                }
            }.getOrNull() ?: (DownloadManager.STATUS_FAILED to null)
            when (status) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    // Read through the download manager, not by path: storage may have moved since.
                    try {
                        setUp("download $id") { android.os.ParcelFileDescriptor.AutoCloseInputStream(dm.openDownloadedFile(id)) }
                    } finally {
                        dm.remove(id) // deletes the downloaded file too
                        prefs.edit().remove(KEY_DOWNLOAD).apply()
                    }
                    return
                }
                DownloadManager.STATUS_FAILED -> {
                    dm.remove(id)
                    prefs.edit().remove(KEY_DOWNLOAD).apply()
                    fail("The download failed. Check your connection and tap Download again.", "download $id failed")
                    return
                }
                else -> _state.value = State.Downloading(percent)
            }
            delay(500)
        }
    }

    /** A file the user picked ("I already have the file"). */
    fun install(uri: Uri) {
        if (unavailable != null || busy) return
        _state.value = State.Checking
        scope.launch { setUp(uri.toString()) { context.contentResolver.openInputStream(uri)!! } }
    }

    /** Debug (diag `npu:install:<path>`): a file the app can read. */
    fun install(file: File) {
        if (unavailable != null || busy) return
        _state.value = State.Checking
        scope.launch { setUp(file.path) { file.inputStream() } }
    }

    private val busy get() = _state.value.let { it is State.Downloading || it is State.Checking || it is State.Preparing }

    /** About what a setup needs free: the copy of the file (82 MB), the libraries (122 MB), the compiled models (112 MB). */
    private fun enoughSpace(): Boolean {
        val free = context.noBackupFilesDir.usableSpace
        if (free >= SPACE_NEEDED) return true
        fail("The phone needs about ${SPACE_NEEDED / 1_000_000} MB free to set this up. Free some space and try again.", "only ${free / 1_000_000} MB free")
        return false
    }

    /** Copies the file from [open] into [incoming], then checks and sets up that copy. */
    private suspend fun setUp(label: String, open: () -> InputStream) {
        _state.value = State.Checking
        if (!enoughSpace()) return
        try {
            val copied = runCatching { open().use { input -> incoming.outputStream().use { input.copyTo(it) } } }
            if (copied.isFailure) return fail("XR Buddy could not read that file. Tap Download to get it.", "reading $label: ${copied.exceptionOrNull()}")
            installFile(incoming)
        } finally { incoming.delete() }
    }

    /** Checks [file] against [RELEASES], keeps this chip's libraries, compiles the models and tests the NPU. */
    private fun installFile(file: File) {
        val t0 = SystemClock.elapsedRealtime()
        val hash = runCatching { file.inputStream().use(::sha256) }.getOrNull()
        val release = RELEASES.firstOrNull { it.sha256 == hash }
            ?: return fail("This isn't the file XR Buddy needs. Tap Download to get it.", "${file.name}: SHA-256 $hash is not a known release")
        val hex = hexagon ?: return fail("This phone's NPU isn't supported.", "no Hexagon version for ${Build.SOC_MODEL}")
        val target = versionDir(release.version)
        val tmp = File(root, "${release.version}.tmp")
        val unpacked = runCatching {
            tmp.deleteRecursively(); tmp.mkdirs()
            ZipFile(file).use { zip ->
                for (name in neededLibraries(hex)) {
                    val entry = zip.getEntry("jni/arm64-v8a/$name") ?: throw MissingLibrary(name)
                    zip.getInputStream(entry).use { input -> File(tmp, name).outputStream().use { input.copyTo(it) } }
                }
            }
            copyGoogleLibraries(tmp)
            target.deleteRecursively()
            check(tmp.renameTo(target)) { "could not move ${tmp.path}" }
        }
        unpacked.exceptionOrNull()?.let { e ->
            tmp.deleteRecursively()
            return fail(
                if (e is MissingLibrary) "This Qualcomm file has no runtime for this phone's chip (Hexagon v$hex), so AI 3D stays on the GPU."
                else "XR Buddy could not unpack the file; the phone may be short of space. Free some space and try again.",
                "unpacking ${release.version}: $e",
            )
        }
        log("NPU: Qualcomm runtime ${release.version} checked and unpacked for Hexagon v$hex in ${SystemClock.elapsedRealtime() - t0} ms")

        // Compile and test both depth models now, so the first AI 3D start is already fast. Nothing
        // is recorded as set up until both have passed: a setup cut short (the app closed) leaves
        // the GPU in use and the files to the next start's cleanup.
        preparing = release.version
        try {
            cacheDir.deleteRecursively()
            prefs.edit().let { e -> DepthEngine.Profile.entries.forEach { e.remove(compiledKey(it)) }; e.apply() }
            for (profile in DepthEngine.Profile.entries) {
                _state.value = State.Preparing("Preparing AI 3D for your phone (about 10 s)…")
                // The last such line before a stop or a hang says which model it was.
                log("NPU: compiling and testing the ${profile.name} model for Hexagon v$hex")
                val result = runCatching { DepthEngine.prepareNpu(context, profile, this, test = true, log = log) }
                val err = result.exceptionOrNull() ?: result.getOrNull()?.takeIf { !it.ok }?.let { IllegalStateException(it.detail) }
                if (err != null) {
                    target.deleteRecursively(); cacheDir.deleteRecursively()
                    return fail("XR Buddy couldn't prepare the NPU on this phone, so AI 3D stays on the GPU.", "${profile.name}: ${err.message ?: err.toString()}")
                }
                result.getOrNull()?.detail?.let { log("NPU: ${profile.name}: $it") }
            }
        } finally { preparing = null }
        // Another version that was installed before: its files go.
        root.listFiles()?.filter { it.name != release.version }?.forEach { it.deleteRecursively() }
        prefs.edit().putString(KEY_VERSION, release.version).putBoolean(KEY_ENABLED, true).remove(KEY_LAST_FAILURE).commit()
        log("NPU: ready in ${SystemClock.elapsedRealtime() - t0} ms")
        _state.value = State.Ready(release.version, enabled = true)
    }

    private class MissingLibrary(name: String) : Exception("$name is missing")

    private fun fail(message: String, detail: String) {
        log("NPU: setup failed: $detail")
        // Kept for the device report: a user often restarts the app before sending one.
        prefs.edit().putString(KEY_LAST_FAILURE, detail).apply()
        // A refused file leaves a runtime that is already set up as it was.
        _state.value = initialState().takeIf { it is State.Ready } ?: State.Failed(message, detail)
    }

    /**
     * Google's dispatch library and compiler plugin go next to Qualcomm's: LiteRT takes one folder
     * for both. Read from the APK (its native libraries are not unpacked on install).
     */
    private fun copyGoogleLibraries(dir: File) {
        val apk = context.applicationInfo.sourceDir
        ZipFile(apk).use { zip ->
            for (name in GOOGLE_LIBRARIES) {
                val entry = zip.getEntry("lib/arm64-v8a/$name")
                val out = File(dir, name)
                if (entry != null) zip.getInputStream(entry).use { input -> out.outputStream().use { input.copyTo(it) } }
                else File(context.applicationInfo.nativeLibraryDir, name).copyTo(out, overwrite = true)
            }
        }
    }

    // ---- use --------------------------------------------------------------------------------------

    fun setEnabled(on: Boolean) {
        val s = _state.value as? State.Ready ?: return
        prefs.edit().putBoolean(KEY_ENABLED, on).apply()
        _state.value = s.copy(enabled = on)
        log("NPU: ${if (on) "on" else "off"} for depth engines opened from now on")
    }

    /** Deletes the runtime and the compiled models, after any background compile that is running. */
    fun remove() {
        if (busy) return
        _state.value = State.NotSetUp.takeIf { unavailable == null } ?: _state.value
        compiler.execute {
            root.deleteRecursively(); cacheDir.deleteRecursively()
            prefs.edit().clear().commit()
            _state.value = initialState()
            log("NPU: Qualcomm runtime removed")
        }
    }

    /** Debug (diag `npu:recompile`): forget the compiled models, so the next AI 3D start compiles again. */
    fun forgetCompiled() = compiler.execute {
        cacheDir.deleteRecursively()
        prefs.edit().let { e -> DepthEngine.Profile.entries.forEach { e.remove(compiledKey(it)) }; e.commit() }
        log("NPU: compiled models forgotten")
    }

    /**
     * A LiteRT environment for the NPU: the libraries in [dir] and the compile cache on. The cache
     * option (kLiteRtEnvOptionTagCompilerCacheDir) has no name in LiteRT's Kotlin API, so the public
     * native call behind [Environment.create] takes it. If that call is gone (a LiteRT update), this
     * throws: without the cache every start would compile for about 9 s, so the NPU isn't used then.
     */
    fun environment(): Environment {
        val d = checkNotNull(activeVersion?.let(::versionDir)) { "the NPU is not set up" }
        refreshGoogleLibraries(d)
        cacheDir.mkdirs()
        return runCatching {
            val handle = Environment::class.java.getMethod("access\$nativeCreate", IntArray::class.java, Array<String>::class.java)
                .invoke(null, intArrayOf(TAG_PLUGIN_DIR, TAG_DISPATCH_DIR, TAG_CACHE_DIR), arrayOf(d.path, d.path, cacheDir.path)) as Long
            Environment::class.java.getConstructor(Long::class.javaPrimitiveType, kotlin.jvm.internal.DefaultConstructorMarker::class.java)
                .newInstance(handle, null)
        }.getOrElse { throw IllegalStateException("LiteRT's compile cache can't be set in this build (${it.cause ?: it})", it) }
    }

    /** After an app update, Google's two libraries in [dir] are copied again from the new APK. */
    private fun refreshGoogleLibraries(d: File) {
        val updated = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        if (GOOGLE_LIBRARIES.all { File(d, it).let { f -> f.isFile && f.lastModified() >= updated } }) return
        runCatching { copyGoogleLibraries(d) }.onFailure { log("NPU: could not refresh LiteRT's Qualcomm libraries: $it") }
    }

    /**
     * Whether [profile]'s model ([modelKey]) is in the compile cache for this runtime, phone build and
     * app build, and its cache file is still there: otherwise loading it would compile for seconds on
     * the depth thread, where the GPU-then-NPU path keeps depth going.
     */
    fun isCompiled(profile: DepthEngine.Profile, modelKey: String): Boolean {
        val record = prefs.getString(compiledKey(profile), null) ?: return false
        val file = record.substringAfterLast('|')
        return record.substringBeforeLast('|') == compiledRecord(modelKey) && file.isNotEmpty() && File(cacheDir, file).isFile
    }

    /**
     * Runs [block] with the NPU compiles serialised: a compile and its [markCompiled] see only the cache
     * files that compile wrote, so one profile's record never takes another profile's file (#57).
     */
    fun <T> compiling(block: () -> T): T = synchronized(compileLock) { block() }
    private val compileLock = Any()

    /** The cache's files and their size and time, taken before a compile for [markCompiled]. */
    fun cacheSnapshot(): Map<String, Pair<Long, Long>> =
        cacheDir.walkTopDown().filter { it.isFile }.associate { it.relativeTo(cacheDir).path to (it.length() to it.lastModified()) }

    /**
     * Records [profile]'s model as compiled, with the cache file the compile wrote or changed since
     * [before]. When it wrote nothing (LiteRT found the model in its cache), the previous record's file
     * is this model's compile and stays; nothing is pruned then, as nothing tells which file is whose.
     */
    fun markCompiled(profile: DepthEngine.Profile, modelKey: String, before: Map<String, Pair<Long, Long>>) = synchronized(compileLock) {
        val written = cacheDir.walkTopDown().filter { it.isFile }
            .filter { before[it.relativeTo(cacheDir).path] != (it.length() to it.lastModified()) }
            .maxByOrNull { it.lastModified() }
        val file = written?.relativeTo(cacheDir)?.path
            ?: prefs.getString(compiledKey(profile), null)?.substringAfterLast('|')?.takeIf { it.isNotEmpty() && File(cacheDir, it).isFile }
            ?: return@synchronized log("NPU: no compiled model in the cache for ${profile.name}; not recorded")
        prefs.edit().putString(compiledKey(profile), compiledRecord(modelKey) + "|" + file).commit()
        if (written != null) pruneCache()
    }

    /**
     * Deletes what no compile record points to: another model's compile after a model change (#57),
     * or a profile's older compile. Each record keeps the one cache file it uses.
     */
    private fun pruneCache() {
        val keep = DepthEngine.Profile.entries.mapNotNull { prefs.getString(compiledKey(it), null)?.substringAfterLast('|') }
            .filter { it.isNotEmpty() }.map { File(cacheDir, it).canonicalFile }.toSet()
        var freed = 0L
        cacheDir.walkBottomUp().forEach { f ->
            when {
                f.isFile && f.canonicalFile !in keep -> { freed += f.length(); f.delete() }
                f.isDirectory && f != cacheDir && f.list()?.isEmpty() == true -> f.delete()
            }
        }
        if (freed > 0) log("NPU: removed ${freed shr 20} MB of compiled models no record uses")
    }

    private fun compiledRecord(modelKey: String) =
        listOf(activeVersion, Build.FINGERPRINT, BuildConfig.VERSION_CODE, modelKey).joinToString("|")

    private fun compiledKey(profile: DepthEngine.Profile) = "compiled.${profile.name}"

    /**
     * Compiles [profile]'s model for the NPU on a background thread, which fills the compile cache,
     * then calls [done]. For a depth engine that started on the GPU because the model wasn't compiled
     * (a system or app update); it switches over when [done] runs. Every engine that asks while a
     * compile of the same profile runs is told when it is done.
     */
    fun compileInBackground(profile: DepthEngine.Profile, modelKey: String, compile: (Environment) -> CompiledModel, done: () -> Unit) {
        synchronized(waiting) {
            waiting[profile]?.let { it += done; return }
            waiting[profile] = mutableListOf(done)
        }
        compiler.execute {
            var ok = false
            try {
                if (dir != null) compiling {
                    val t = SystemClock.elapsedRealtime()
                    val before = cacheSnapshot()
                    val env = environment()
                    try { compile(env).close() } finally { env.close() }
                    markCompiled(profile, modelKey, before)
                    log("NPU: ${profile.name} model compiled in the background in ${SystemClock.elapsedRealtime() - t} ms")
                    ok = true
                }
            } catch (t: Throwable) {
                log("NPU: background compile of ${profile.name} failed: ${t.message}")
            } finally {
                val callbacks = synchronized(waiting) { waiting.remove(profile).orEmpty() }
                if (ok) callbacks.forEach { runCatching(it) }
            }
        }
    }

    /** For diag `npu` and the device report. */
    fun report(): String = buildString {
        append("NPU: ")
        append(when (val s = _state.value) {
            is State.Unavailable -> "unavailable (${s.reason})"
            State.NotSetUp -> "not set up"
            is State.Downloading -> "downloading ${s.percent?.let { "$it %" } ?: ""}"
            State.Checking -> "checking the file"
            is State.Preparing -> "preparing"
            is State.Ready -> "Qualcomm runtime ${s.version}, ${if (s.enabled) "on" else "off"}"
            is State.Failed -> "setup failed: ${s.message}"
        })
        prefs.getString(KEY_LAST_FAILURE, null)?.let { append("; last setup failure: $it") }
        append("; chip ${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}${hexagon?.let { " (Hexagon v$it)" } ?: ""}")
        DepthEngine.Profile.entries.forEach { p -> append("; ${p.name} compiled: ${prefs.getString(compiledKey(p), null)?.substringAfterLast('|')?.let { File(cacheDir, it).isFile } ?: false}") }
        val cached = cacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val libs = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        append("; files ${libs / 1_000_000} MB, compiled models ${cached / 1_000_000} MB")
    }

    companion object {
        /** Known Qualcomm runtime releases, newest last. A new one needs a test on a phone first. */
        val RELEASES = listOf(
            Release("2.52.0", "02fb79bc70368e86a27c4d26f54cb030f51575f18ee1cc9bd5f2fdf195b30f6c", 82_248_067),
        )
        val LATEST get() = RELEASES.last()

        /** Qualcomm's terms, as the Maven entry of qnn-runtime names them. */
        const val TERMS_URL = "https://softwarecenter.qualcomm.com/api/download/software/licenses/ai_model_hub/v1/LICENSE.pdf"

        /**
         * Chips LiteRT's Qualcomm NPU support lists (its supported_soc.csv), by the start of
         * Build.SOC_MODEL, and their Hexagon version. A chip variant (SM8650-AC) shares its NPU.
         * SM8950, SM8975, CQ8845 and CQ8850 are only on LiteRT's main branch (December 2026), not in
         * the LiteRT release the app uses; the compile on the phone lets Qualcomm's runtime find the
         * chip, and the setup's test decides. Qualcomm's runtime has the v85 libraries from QAIRT 2.52.0.
         */
        private val HEXAGON = listOf(
            "SM7425" to 69, "SM7450" to 69, "SM7475" to 69, "SM8450" to 69, "SM8475" to 69,
            "SM6450" to 73, "SM7435" to 73, "SM7550" to 73, "SM7675" to 73, "SM8550" to 73, "SM8635" to 73,
            "SM8650" to 75,
            "SM8750" to 79,
            "SM8845" to 81, "SM8850" to 81, "CQ8845" to 81, "CQ8850" to 81,
            "SM8950" to 85, "SM8975" to 85,
        )

        /** Android gives "QTI" for Snapdragon chips; LiteRT also accepts "Qualcomm". */
        private fun isQualcomm(manufacturer: String) =
            manufacturer.equals("QTI", ignoreCase = true) || manufacturer.equals("Qualcomm", ignoreCase = true)

        fun hexagonFor(manufacturer: String, model: String): Int? =
            if (!isQualcomm(manufacturer)) null else HEXAGON.firstOrNull { model.startsWith(it.first, ignoreCase = true) }?.second

        fun unavailableReason(manufacturer: String, model: String): String? = when {
            !isQualcomm(manufacturer) -> "Needs a phone with a Qualcomm Snapdragon chip"
            // A chip that is not in the list can be older or newer than the ones in it (#198).
            hexagonFor(manufacturer, model) == null -> "XR Buddy doesn't support the NPU of this chip ($model) yet"
            else -> null
        }

        /** Qualcomm's libraries for Hexagon [hexagon]: four to run the model, one (HtpPrepare) to compile it. */
        fun neededLibraries(hexagon: Int) = listOf(
            "libQnnHtp.so", "libQnnHtpV${hexagon}Stub.so", "libQnnHtpV${hexagon}Skel.so", "libQnnSystem.so", "libQnnHtpPrepare.so",
        )

        /** Google's, in the APK (com.google.ai.edge.litert:litert-npu-runtime-qualcomm, Apache-2.0). */
        val GOOGLE_LIBRARIES = listOf("libLiteRtDispatch_Qualcomm.so", "libLiteRtCompilerPlugin_Qualcomm.so")

        /** The NPU options every compile uses: the compile cache only matches the same options. */
        fun options(): CompiledModel.Options = CompiledModel.Options(Accelerator.NPU).also {
            // The default mode took 65 ms per inference on the SM8850; sustained high performance 14-18 ms
            // and the least power.
            it.qualcommOptions = CompiledModel.QualcommOptions(htpPerformanceMode = CompiledModel.QualcommOptions.HtpPerformanceMode.SUSTAINED_HIGH_PERFORMANCE)
        }

        fun sha256(input: InputStream): String {
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(1 shl 16)
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
            return md.digest().joinToString("") { "%02x".us(it) }
        }

        /** Pearson correlation of two depth outputs (the NPU's against the CPU's in the setup test). */
        fun correlation(a: FloatArray, b: FloatArray): Double {
            require(a.size == b.size && a.isNotEmpty())
            val ma = a.average(); val mb = b.average()
            var sab = 0.0; var saa = 0.0; var sbb = 0.0
            for (i in a.indices) { val x = a[i] - ma; val y = b[i] - mb; sab += x * y; saa += x * x; sbb += y * y }
            return if (saa == 0.0 || sbb == 0.0) 0.0 else sab / sqrt(saa * sbb)
        }

        /** The setup test passes at this correlation or better (measured at 0.99997 against the CPU). */
        const val MIN_CORRELATION = 0.999

        private const val TAG_PLUGIN_DIR = 0
        private const val TAG_DISPATCH_DIR = 1
        private const val TAG_CACHE_DIR = 18 // kLiteRtEnvOptionTagCompilerCacheDir

        private const val KEY_VERSION = "version"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_DOWNLOAD = "download"
        private const val KEY_LAST_FAILURE = "lastFailure"

        /** Free space a setup needs: the copy of the file, the libraries and the compiled models, with room to spare. */
        private const val SPACE_NEEDED = 350_000_000L
    }
}
