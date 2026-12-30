package dev.nargarnd.xrbuddy.desktop

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.util.Size
import android.view.Surface
import dev.nargarnd.xrbuddy.media.EyeLayout
import dev.nargarnd.xrbuddy.media.HudStyle
import dev.nargarnd.xrbuddy.media.SbsSession
import dev.nargarnd.xrbuddy.media.StereoFrame
import dev.nargarnd.xrbuddy.media.depth.DepthEngine
import dev.nargarnd.xrbuddy.shell.ShellClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The virtual desktop behind the 3D desktop and HUD mode: apps run on a virtual display instead of
 * the glasses, and the glasses show that display through [Desktop3DActivity]: in the 3D SBS canvas
 * made stereo by the same depth pipeline as Immersive 3D video ([Look.Stereo]), or in the Standard
 * canvas through the HUD shader ([Look.Hud]).
 *
 * The virtual display has to be created by the Shizuku service: only a shell-owned display can be
 * trusted, and Android refuses to put third-party tasks on an untrusted one (verified: an app-owned
 * display sends them to the phone). It renders straight into the activity's [StereoView] surface.
 * Without a depth model the desktop still works, flat, the same picture in both eyes.
 *
 * Owned by the session: [start] when a session starts in desktop mode, [stop] when it ends.
 */
class Desktop3D(
    private val context: Context,
    private val shell: ShellClient,
    private val log: (String) -> Unit,
) {
    /** What the renderer draws; null while stopped. */
    private val _frame = MutableStateFlow<StereoFrame?>(null)
    val frame: StateFlow<StereoFrame?> = _frame

    /** Depth source for the renderer; null while stopped or without a model. */
    private val _depth = MutableStateFlow<DepthEngine?>(null)
    val depth: StateFlow<DepthEngine?> = _depth

    /** The virtual display apps run on, or -1. */
    @Volatile var displayId = -1
        private set

    /** Called when the renderer goes away on its own while running; the session restarts the desktop. */
    var onGone: (() -> Unit)? = null

    private var surfaceWaiter: CompletableDeferred<Surface>? = null

    /** How the desktop is drawn on the glasses. */
    sealed interface Look {
        /** 3D SBS canvas: both eyes, synthesized from depth at [strength]; [game] picks the game depth profile. */
        data class Stereo(val strength: SbsSession.Strength, val game: Boolean = false) : Look
        /** Standard canvas: one view through the HUD shader. */
        data class Hud(val style: HudStyle) : Look
        /**
         * The glasses' own canvas, unchanged: Android 17+ glasses displays can't host apps, so every
         * session runs on a virtual display of the glasses' size shown through [RendererOverlay].
         */
        data object Plain : Look
    }

    /** Android 17+ renderer (an overlay window), or null when the renderer is [Desktop3DActivity]. */
    private var overlay: RendererOverlay? = null
    private var size = Size(WIDTH, HEIGHT)

    /** The view that draws what the glasses show, or null where apps draw on the glasses' display themselves. */
    val picture: android.view.SurfaceView? get() = overlay?.picture

    private var shift = 0 to 0
    /** Moves the picture on the glasses by a few pixels, also in later sessions; false where there is no overlay to move. Main thread. */
    fun shift(dx: Int, dy: Int): Boolean {
        shift = dx to dy
        return overlay?.shift(dx, dy) != null
    }

    private var look: Look? = null
    private val label get() = when { look is Look.Hud -> "HUD"; look is Look.Plain -> "Work display"; (look as? Look.Stereo)?.game == true -> "3D Game"; else -> "3D desktop" }

    /**
     * Opens the renderer on [physicalDisplayId] and creates the virtual display behind it. Returns its
     * id, or null. [useOverlay]: an overlay window instead of an activity (Android 17+). [plainSize]:
     * the virtual display's size for [Look.Plain] (the glasses display's own). [density]: the
     * virtual display's, the user's choice for the glasses (Settings › Display › Density).
     */
    suspend fun start(physicalDisplayId: Int, look: Look, density: Int = DENSITY, useOverlay: Boolean = false, plainSize: Size? = null): Int? {
        stop()
        this.look = look
        size = if (look is Look.Plain) plainSize ?: Size(WIDTH, HEIGHT) else Size(WIDTH, HEIGHT)
        val waiter = CompletableDeferred<Surface>().also { surfaceWaiter = it }
        if (look is Look.Stereo) {
            _depth.value = DepthEngine.open(context, log, if (look.game) DepthEngine.Profile.Game else DepthEngine.Profile.Video)
        }
        setLook(look)
        if (useOverlay || look is Look.Plain) {
            val display = context.getSystemService(DisplayManager::class.java).getDisplay(physicalDisplayId)
                ?: run { log("$label: display $physicalDisplayId is gone"); stop(); return null }
            withContext(Dispatchers.Main) {
                overlay = runCatching {
                    RendererOverlay(context, display, plain = look is Look.Plain, bufferSize = size, onSurface = ::onSurface, onGone = ::onRendererGone)
                        .also { it.show(); it.shift(shift.first, shift.second); it.stereo?.frame = _frame.value; it.stereo?.depth = _depth.value }
                }.onFailure { log("$label: overlay window failed: $it") }.getOrNull()
            }
            if (overlay == null) { stop(); return null }
        } else {
            launchRenderer(physicalDisplayId)
        }
        val surface = withTimeoutOrNull(8_000) { waiter.await() }
        if (surface == null) { log("$label: the renderer did not come up"); stop(); return null }
        val service = shell.service ?: run { log("$label: no shell service"); stop(); return null }
        val id = withContext(Dispatchers.IO) {
            // At the glasses' refresh rate (120 Hz on the Beast's standard canvas), not the default 60.
            val hz = context.getSystemService(DisplayManager::class.java).getDisplay(physicalDisplayId)?.refreshRate ?: 60f
            runCatching { service.createVirtualDisplayAt(NAME, size.width, size.height, density, FLAGS, surface, hz) }
                .recoverCatching { service.createVirtualDisplay(NAME, size.width, size.height, density, FLAGS, surface) }
                .getOrDefault(-1)
        }
        if (id < 0) { log("$label: creating the virtual display failed (see logcat XrBuddyShell)"); stop(); return null }
        displayId = id
        if (mirrorWanted) log("$label: mirror ${applyMirror()}") else mirrorState = "off"
        log("$label: apps on display $id (${size.width}x${size.height} @$density dpi), shown on display $physicalDisplayId" +
            (if (overlay != null) " by an overlay window" else "") +
            when {
                look is Look.Plain -> ""
                look is Look.Hud -> " through the HUD shader"
                _depth.value == null -> " in stereo without depth (no model)"
                else -> " in stereo"
            })
        return id
    }

    /** Changes strength or HUD style while running; the kind of look (stereo or HUD) is fixed by [start]. */
    fun setLook(look: Look) {
        if (this.look != null && this.look!!::class != look::class) return
        this.look = look
        _frame.value = when (look) {
            is Look.Stereo -> StereoFrame(
                EyeLayout.Mono, WIDTH.toFloat() / HEIGHT,
                immersive = if (_depth.value != null) look.strength.shift else 0f, refine = !look.game, pinStatic = look.game, warpDepth = look.game,
            )
            is Look.Hud -> StereoFrame(EyeLayout.Mono, WIDTH.toFloat() / HEIGHT, hud = look.style)
            Look.Plain -> null
        }
        overlay?.stereo?.frame = _frame.value
    }

    /**
     * While [mirrorWanted], the plain overlay shows a mirror of the work display's windows over the
     * picture the virtual display composed: the glasses compose the apps' own layers, one composition
     * less, for every app (Settings › Advanced › Glasses picture). Kept across restarts of the
     * desktop. Where it is refused, the composed picture stays: nothing is lost.
     */
    @Volatile var mirrorWanted = false
        private set

    /** What the mirror did last, for the diag log and the device report. */
    @Volatile var mirrorState = "off"
        private set

    /** Sets [mirrorWanted] for the next start without touching a running desktop. */
    fun wantMirror(on: Boolean) { mirrorWanted = on }

    /**
     * Set when the phone refused the mirror: later starts of the work display skip it until the app
     * starts again, as each refusal holds the start for up to 1 s (the shell retries a display that is
     * new to the window manager). A choice in Settings › Advanced › Glasses picture ([setMirror]) asks again.
     */
    @Volatile private var mirrorRefused = false

    /**
     * The mirror is held off while XR Space covers the work display: it would compose layers nobody
     * sees. Kept across restarts of the desktop until XR Space lets it go.
     */
    @Volatile var mirrorHeld = false
        private set

    /**
     * Holds the mirror off ([mirrorHeld]) or lets it come back as [mirrorWanted] says; returns what
     * happened. [apply] false changes only the hold, for a desktop that is about to stop.
     */
    suspend fun holdMirror(hold: Boolean, apply: Boolean = true): String {
        mirrorHeld = hold
        return if (apply) applyMirror() else mirrorState
    }

    /** Turns the mirror on or off now (and for later starts); returns what happened. */
    suspend fun setMirror(on: Boolean): String {
        mirrorWanted = on
        mirrorRefused = false
        return applyMirror()
    }

    private suspend fun applyMirror(): String {
        val result = mirrorOutcome()
        mirrorState = result
        return result
    }

    private suspend fun mirrorOutcome(): String {
        val o = overlay ?: return "off (no overlay renderer)"
        val id = displayId
        if (!mirrorWanted || mirrorHeld || look !is Look.Plain || id < 0) {
            withContext(Dispatchers.Main) { o.setMirror(null, size) }
            return when {
                !mirrorWanted -> "off"
                mirrorHeld -> "off (held while XR Space is open)"
                else -> "off (only the plain work display)"
            }
        }
        if (mirrorRefused) return "refused before, composed picture kept (choose a glasses picture again to retry)"
        val service = shell.service ?: return "no shell service, composed picture kept"
        val sc = withContext(Dispatchers.IO) { runCatching { service.mirrorDisplay(id) } }
            .getOrElse { return "failed, composed picture kept ($it)" }
            ?: run { mirrorRefused = true; return "refused, composed picture kept (see logcat XrBuddyShell)" }
        return withContext(Dispatchers.Main) { if (o.setMirror(sc, size)) "on, display $id mirrored" else "could not attach, composed picture kept" }
    }

    /**
     * Releases the virtual display and closes the renderer. Apps still on the display move to the
     * phone, the same as when the glasses are unplugged; they can be reopened on the glasses.
     */
    fun stop() {
        val id = displayId
        displayId = -1
        surfaceWaiter = null
        mirrorState = "off"
        if (id >= 0) runCatching { shell.service?.releaseVirtualDisplay(id) }.onFailure { log("3D desktop: release failed: $it") }
        Desktop3DActivity.current?.let { runCatching { it.finishAndRemoveTask() } }
        overlay?.let { o -> overlay = null; android.os.Handler(android.os.Looper.getMainLooper()).post { o.hide() } }
        _depth.value?.close()
        _depth.value = null
        _frame.value = null
        look = null
    }

    private fun launchRenderer(displayId: Int) {
        val intent = Intent(context, Desktop3DActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent, ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle()) }
            .onFailure { log("3D desktop: starting the renderer on display $displayId failed: ${it.message}") }
    }

    /** From the renderer: its input surface is ready (first time) or was recreated (GL context lost). */
    internal fun onSurface(surface: Surface) {
        val w = surfaceWaiter
        if (w != null && !w.isCompleted) { w.complete(surface); return }
        if (displayId >= 0) { log("$label: renderer surface recreated; restarting the desktop"); onGone?.invoke() }
    }

    /** From the renderer: it was destroyed. Expected after [stop]; otherwise the desktop lost its screen. */
    internal fun onRendererGone() {
        if (displayId >= 0) { log("$label: the renderer closed"); onGone?.invoke() }
    }

    companion object {
        private const val NAME = "XR Buddy 3D desktop"

        /** One eye of the 3D SBS canvas is 1920x1200; 240 dpi (the default density) gives the 1280x800 dp layout the UI is designed for. */
        const val WIDTH = 1920
        const val HEIGHT = 1200
        const val DENSITY = 240

        // VIRTUAL_DISPLAY_FLAG_*: PUBLIC | PRESENTATION | OWN_CONTENT_ONLY | SUPPORTS_TOUCH | TRUSTED |
        // OWN_DISPLAY_GROUP | ALWAYS_UNLOCKED. TRUSTED is what lets other apps' tasks live there.
        // No DESTROY_CONTENT_ON_REMOVAL: on release, apps move to the phone instead of being killed.
        internal const val FLAGS = 1 or 2 or 8 or 64 or 1024 or 2048 or 4096
    }
}
