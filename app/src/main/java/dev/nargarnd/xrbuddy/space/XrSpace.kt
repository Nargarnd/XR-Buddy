package dev.nargarnd.xrbuddy.space

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.view.Display
import dev.nargarnd.xrbuddy.glasses.XrGlasses
import dev.nargarnd.xrbuddy.shell.IShellService
import dev.nargarnd.xrbuddy.space.input.SpacePointer
import dev.nargarnd.xrbuddy.space.render.SpaceCamera
import dev.nargarnd.xrbuddy.space.render.SpaceChromeAtlas
import dev.nargarnd.xrbuddy.space.render.SpacePerf
import dev.nargarnd.xrbuddy.space.render.SpaceScene
import dev.nargarnd.xrbuddy.space.render.SpaceSurfaces
import dev.nargarnd.xrbuddy.space.render.SpaceView
import dev.nargarnd.xrbuddy.space.tracking.HeadTracking
import dev.nargarnd.xrbuddy.space.tracking.Quat
import dev.nargarnd.xrbuddy.space.windows.SpaceWindows
import dev.nargarnd.xrbuddy.text.UiText
import dev.nargarnd.xrbuddy.text.us
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** XR Space as the session sees it: open, and in which host. Part of `SessionManager.State.Active`. */
data class SpaceState(val host: XrSpace.Host)

/** What Glasses Home's XR Space entry shows (mockup 1C, the plan's phase 8). */
sealed interface SpaceEntryState {
    /**
     * It can open; [lastWindows] windows come back with it: kept since an Exit, or stored (Restore
     * last space). [refused]: why the last try did not open (the head tracking check, #101).
     */
    data class Ready(val lastWindows: Int, val refused: UiText? = null) : SpaceEntryState
    /** It can't open now, and why (`SessionManager.spaceUnavailable`). */
    data class Unavailable(val reason: UiText) : SpaceEntryState
    /**
     * Only the display mode keeps it closed ([reason]: HUD, the 3D desktop, the Wide canvas), and the
     * glasses can show Standard: a tap switches to Standard, then opens it (#147).
     */
    data class ViaStandard(val reason: UiText) : SpaceEntryState
    /** It is open with [windows] windows: a tap brings it back in front. */
    data class Running(val windows: Int) : SpaceEntryState
}

/**
 * XR Space's host and head tracking. A layer on top of what the session shows, like Moonlight: the
 * session decides when it opens and closes (`SessionManager.openSpace` and its rules), this class
 * does it.
 *
 * Head tracking runs from [open] to [close]. [hideHost] closes only the host, for a session restart
 * that brings the space back: the tracker keeps its pose and bias meanwhile.
 *
 * Main thread, except [report].
 */
class XrSpace(
    private val context: Context,
    private val tracking: HeadTracking,
    private val glasses: XrGlasses,
    private val shell: () -> IShellService?,
    private val log: (String) -> Unit,
) {
    /** What the view draws; it outlives every host. */
    val scene = SpaceScene()
    /** The windows' textures: they outlive every host, so their displays keep their surfaces. */
    val surfaces = SpaceSurfaces(log)
    /** What the last frames cost (diag `space:perf`). */
    val perf = SpacePerf()
    val windows = SpaceWindows(context, surfaces, scene, shell, log)
    /** The status line, handle bars and dock (2A); their display outlives every host, like the windows'. */
    val chrome = SpaceChrome(context, surfaces, scene, windows.chips, {
        runCatching { (context.applicationContext as dev.nargarnd.xrbuddy.XrBuddyApp).homeLayout.layout }.getOrNull()
    }, log)

    /** Where XR Space is drawn (see the plan, 3b.1). */
    enum class Host(val label: String) {
        /** Android 17+: an overlay window on the glasses display, over the work display's ([SpaceOverlay]). */
        Overlay("overlay window"),
        /** Android 15-16, apps on the glasses display: an activity there ([XrSpaceActivity]). */
        Activity("activity"),
    }

    /** Called when the host went away by itself (not after [hideHost] or [close]). */
    var onGone: (() -> Unit)? = null

    /** Called (main thread) when the renderer could not start on this phone: the space can't go on. */
    var onRendererFailed: ((reason: String) -> Unit)? = null

    /** Called (main thread) when head tracking stopped by itself while the space had it: the space can't go on. */
    var onTrackingLost: ((reason: String) -> Unit)? = null

    private val settingsStore = SpaceSettingsStore(context, log)
    private val _settings = kotlinx.coroutines.flow.MutableStateFlow(settingsStore.load())
    /** Settings › XR Space. */
    val settings: kotlinx.coroutines.flow.StateFlow<SpaceSettings> = _settings

    /** Changes the settings; they apply at once (the density through [act], as it resizes the windows' displays). */
    fun updateSettings(transform: (SpaceSettings) -> SpaceSettings) {
        val before = _settings.value
        val now = transform(before)
        _settings.value = now
        if (now != before) log("XR Space: settings: $now")
        settingsStore.save(now)
        applySettings(now)
        // Only while the space shows: a space suspended for a restart applies it as it comes back,
        // and a closed one opens its windows at the new density.
        if (now.densityDpi != before.densityDpi && hostShown) act("density") { it.applyDensity() }
    }

    private fun applySettings(s: SpaceSettings) {
        scene.pitchOffsetDeg = s.pitchOffsetDeg
        scene.rollOffsetDeg = s.rollOffsetDeg
        scene.paused = s.paused
        pointer?.speed = s.pointerSpeed
    }

    /** Runs a change of the windows with the session's lock held ([SpacePointer]'s clicks). */
    var act: (String, suspend (SpaceWindows) -> Unit) -> Unit = { _, _ -> }

    /** The trackpad's pointer while the space is open; null while it is closed. */
    var pointer: SpacePointer? = null
        private set

    init {
        windows.onChange = { chrome.update(it, tracking.tracker != null) }
        windows.densityDpi = { _settings.value.densityDpi }
        applySettings(_settings.value)
        windows.onNotice = { chrome.notice(it) }
        windows.gazeYawDeg = ::gazeYawDeg
        windows.pxPerRad = { pxPerRad }
        windows.refreshHz = { context.getSystemService(DisplayManager::class.java).getDisplay(displayId)?.refreshRate ?: 60f }
        windows.glassesKey = {
            glasses.state.value.let { s ->
                GlassesKey.of(s.snHash, s.marketName).also { key ->
                    // A space kept under the model's name, from before the serial was read (#103).
                    // Under the lock, before the key is returned: no save or load on another thread
                    // uses the key while the space moves to it.
                    if (s.snHash.isNotEmpty()) synchronized(adopted) {
                        if (key !in adopted) { windows.adoptStore(GlassesKey.legacy(s.marketName), key); adopted.add(key) }
                    }
                }
            }
        }
        // The last window closed: the next space starts straight ahead (the plan, 5.3).
        windows.onEmptied = { tracking.tracker?.let { it.recenter(); log("XR Space: the last window closed; straight ahead is where the head looks now") } }
        tracking.onStopped = { reason ->
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (tracked) { tracked = false; onTrackingLost?.invoke(reason.toString()) }
            }
        }
    }

    /** The host asked for and not closed since; null while there is none. */
    @Volatile var host: Host? = null
        private set
    @Volatile private var displayId = Display.INVALID_DISPLAY
    private var overlay: SpaceOverlay? = null
    /** The serial keys whose space kept under the model's name was looked for, in this process. */
    private val adopted = HashSet<String>()
    private var activity: XrSpaceActivity? = null
    @Volatile private var view: SpaceView? = null
    private var tracked = false
    @Volatile private var openedAtMs = 0L

    /** Head tracking runs for the space (open, or its host closed for a restart). */
    val isOpen: Boolean get() = tracked

    /** The host is on the glasses now. */
    val hostShown: Boolean get() = overlay != null || activity != null

    /**
     * Starts head tracking if it does not run yet, and shows [kind] of host on the glasses display
     * [displayId]. Null when the host was asked for (an activity comes up a moment later:
     * [awaitHost]); otherwise why it could not be.
     */
    fun open(displayId: Int, kind: Host): String? {
        hideHost()
        // A tracker that stopped by itself dropped its users: ask for it again.
        if (!tracked || tracking.tracker == null) {
            if (!tracking.acquire()) return tracking.unavailable?.toString() ?: "Head tracking did not start"
            // The tracker can run already for another user (calibration, a diag): its first second
            // was judged then, maybe with the glasses elsewhere. This open gets a check of its own.
            tracking.restartCheck()
            tracked = true
            openedAtMs = SystemClock.uptimeMillis()
        }
        this.displayId = displayId
        host = kind
        val error = when (kind) {
            Host.Overlay -> {
                val display = context.getSystemService(DisplayManager::class.java).getDisplay(displayId)
                if (display == null) "The glasses display $displayId is gone"
                else runCatching { SpaceOverlay(context, display, ::newView, ::overlayGone).also { it.show(); overlay = it } }
                    .exceptionOrNull()?.let { "The overlay window could not be added ($it)" }
            }
            Host.Activity -> runCatching { startActivity() }.exceptionOrNull()?.let { "The activity could not be started (${it.message})" }
        }
        if (error != null) host = null
        else {
            val mode = context.getSystemService(DisplayManager::class.java).getDisplay(displayId)?.mode
            val height = mode?.physicalHeight ?: DEFAULT_HEIGHT_PX
            val width = mode?.physicalWidth ?: DEFAULT_WIDTH_PX
            pxPerRad = SpaceCamera().apply { setLens(fov(), width, height) }.pxPerRad
            // A restart can bring the space back on a display of another size: the pointer follows it.
            pointer?.takeIf { it.viewWidth != width || it.viewHeight != height }?.let { it.release(); pointer = null }
            if (pointer == null) pointer = SpacePointer(
                scene, windows, shell, width, height, fov(), { what, block -> act(what, block) },
                { chrome.dockComponents() }, { recenter() },
                { scene.chrome && surfaces[SpaceChromeAtlas.ID]?.framed == true }, log,
            ).also { it.speed = _settings.value.pointerSpeed }
            chrome.show(height)
            chrome.update(windows.count, tracking.tracker != null)
        }
        return error
    }

    /**
     * The head tracker's start check (#101), waited for up to [ms]: Failed when XR Buddy reads these
     * glasses' motion sensor wrong; Stopped, at once, when head tracking ended meanwhile; Pending
     * when it has no verdict in time (the space opens then).
     */
    suspend fun awaitStartCheck(ms: Long): dev.nargarnd.xrbuddy.space.tracking.StartCheck.Verdict {
        val v = withTimeoutOrNull(ms) {
            while (tracking.startVerdict() == dev.nargarnd.xrbuddy.space.tracking.StartCheck.Verdict.Pending) kotlinx.coroutines.delay(50)
            tracking.startVerdict()
        } ?: tracking.startVerdict()
        tracking.lastCheck = when (v) {
            is dev.nargarnd.xrbuddy.space.tracking.StartCheck.Verdict.Passed -> "passed: ${v.figures}"
            is dev.nargarnd.xrbuddy.space.tracking.StartCheck.Verdict.Failed -> "failed: ${v.reason} (${v.figures})"
            is dev.nargarnd.xrbuddy.space.tracking.StartCheck.Verdict.Stopped -> "no verdict: head tracking stopped (${v.reason})"
            else -> "no verdict within ${ms / 1000} s"
        }
        return v
    }

    /** Waits up to [ms] for the host to be on the glasses; false if it did not come. */
    suspend fun awaitHost(ms: Long): Boolean = withTimeoutOrNull(ms) {
        while (!hostShown) { if (host == null) return@withTimeoutOrNull false; delay(50) }
        true
    } ?: false

    /** Brings the activity host in front again (apps opened on the glasses display went over it). */
    fun bringToFront(): Boolean = activity != null && runCatching { startActivity() }.isSuccess

    /** Closes the host only; head tracking goes on. Nothing is reported to [onGone]. */
    fun hideHost() {
        host = null
        view = null
        overlay?.let { overlay = null; it.hide() }
        activity?.let { activity = null; it.finishAndRemoveTask() }
    }

    /** A short line on the space's status line, as the windows' notices. */
    fun notice(text: UiText) = chrome.notice(text)

    /** The app's language changed: the controls and the windows' names follow, whether the space is open or not. */
    fun languageChanged() {
        windows.languageChanged()
        chrome.languageChanged()
    }

    /** Straight ahead is where the head looks now (the dock's Recenter, the notification's). */
    fun recenter() {
        tracking.tracker?.recenter()
        // Paused, the frozen picture shows the new straight ahead (the dock's Recenter is in reach then, #136).
        if (scene.paused) scene.reposeOnce()
        log("XR Space: recentered")
    }

    /** Closes the host and stops head tracking. A pause ends with the space. */
    fun close() {
        if (_settings.value.paused) { _settings.value = _settings.value.copy(paused = false); applySettings(_settings.value) }
        pointer?.release(); pointer = null
        hideHost()
        chrome.release()
        if (tracked) { tracked = false; tracking.release() }
    }

    /** View pixels per radian on the glasses in use: how wide a window is in degrees. */
    private var pxPerRad = SpaceWindows.DEFAULT_PX_PER_RAD

    /**
     * Where the head looks, in degrees of yaw (+ left); straight ahead without head tracking. While
     * tracking is paused, where the frozen picture looks: a window put there is in view.
     */
    private fun gazeYawDeg(): Float {
        val q = FloatArray(4); val a = FloatArray(3)
        if (scene.paused && scene.drawn.valid) {
            scene.drawn.get(q, FloatArray(2))
            Quat.yawPitchRollDeg(q, a)
            return a[0]
        }
        val t = tracking.tracker ?: return 0f
        if (!t.pose(q, FloatArray(4))) return 0f
        Quat.yawPitchRollDeg(q, a)
        return a[0]
    }

    /** The view that draws the space now; null while it is closed. */
    internal val picture: android.view.SurfaceView? get() = view

    /** The view each host holds; one at a time. */
    internal fun newView(context: Context, display: Display): SpaceView =
        SpaceView(context, scene, surfaces, perf, { tracking.tracker }, fov(), display.refreshRate, log) { why ->
            android.os.Handler(android.os.Looper.getMainLooper()).post { if (host != null) onRendererFailed?.invoke(why) }
        }.also { view = it }

    private fun fov(): Float = glasses.capabilities.value.fovDiagonalDeg ?: run {
        log("XR Space: the field of view of these glasses is not known; drawing with ${FALLBACK_FOV_DEG.toInt()} degrees")
        FALLBACK_FOV_DEG
    }

    private fun startActivity() {
        val intent = Intent(context, XrSpaceActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent, ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle())
    }

    /** From [XrSpaceActivity.onCreate]: false when no activity host is expected on its display. */
    internal fun attach(a: XrSpaceActivity): Boolean {
        if (host != Host.Activity || a.display.displayId != displayId) return false
        activity?.takeIf { it !== a }?.finishAndRemoveTask()
        activity = a
        return true
    }

    /** From [XrSpaceActivity.onDestroy]. */
    internal fun detached(a: XrSpaceActivity) {
        if (activity !== a) return
        activity = null
        view = null
        gone()
    }

    private fun overlayGone() {
        overlay = null
        view = null
        gone()
    }

    private fun gone() {
        if (host == null) return
        log("XR Space: its ${host?.label} went away")
        host = null
        onGone?.invoke()
    }

    /** For diag `space:state`; blocks for a second to count frames. Any thread. */
    fun report(): String {
        val kind = host ?: return when {
            tracked -> "host closed, head tracking on (waiting for the session)"
            windows.parked -> "closed; ${windows.count} window(s) kept, displays off: ${windows.describe()}"
            else -> "closed"
        }
        val v = view
        val f0 = v?.frames ?: 0L
        Thread.sleep(1_000)
        val fps = (v?.frames ?: 0L) - f0
        val t = tracking.tracker
        val pose = if (t == null) "head tracking off" else {
            val q = FloatArray(4); val a = FloatArray(3)
            t.pose(q, FloatArray(4))
            Quat.yawPitchRollDeg(q, a)
            "pose yaw %.1f pitch %.1f roll %.1f, %d samples".us(a[0], a[1], a[2], t.samples)
        }
        val s = (SystemClock.uptimeMillis() - openedAtMs) / 1000
        val controls = when {
            !chrome.shown -> "controls not shown"
            surfaces[SpaceChromeAtlas.ID]?.framed != true -> "controls shown, no frame yet"
            !scene.chrome -> "controls off (diag)"
            else -> "controls drawn, dock ${chrome.dockApps} app(s), hint ${if (scene.hintDrawn) "shown" else "hidden"}, " +
                "status line ${if (scene.statusFaded) "faded" else "full"}, ${scene.markers.size} marker(s)"
        }
        return "open for $s s (${kind.label} on display $displayId, ${if (v == null) "no view yet" else "$fps frames/s"}); $pose; ${windows.describe()}; $controls"
    }

    private companion object {
        /** Only for glasses whose field of view is not in the model table (none with head tracking today). */
        const val FALLBACK_FOV_DEG = 50f
        /** The glasses display's size when it can't be read (the Beast's). */
        const val DEFAULT_WIDTH_PX = 1920
        const val DEFAULT_HEIGHT_PX = 1200
    }
}
