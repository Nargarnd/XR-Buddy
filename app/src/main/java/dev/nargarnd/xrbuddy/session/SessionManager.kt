package dev.nargarnd.xrbuddy.session

import android.content.Context
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.Bundle
import android.view.InputDevice
import android.view.KeyEvent
import android.provider.Settings
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.glasses.Canvas
import dev.nargarnd.xrbuddy.glasses.GlassesController
import dev.nargarnd.xrbuddy.glasses.Viture
import dev.nargarnd.xrbuddy.desktop.Desktop3D
import dev.nargarnd.xrbuddy.media.SbsSession
import dev.nargarnd.xrbuddy.shell.ShellClient
import dev.nargarnd.xrbuddy.text.UiText
import dev.nargarnd.xrbuddy.text.us
import dev.nargarnd.xrbuddy.trackpad.CursorOverlay
import dev.nargarnd.xrbuddy.trackpad.PointerController
import dev.nargarnd.xrbuddy.trackpad.TrackpadActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import dev.nargarnd.xrbuddy.glasses.XrGlasses
import dev.nargarnd.xrbuddy.space.SpaceRules
import dev.nargarnd.xrbuddy.space.SpaceState
import dev.nargarnd.xrbuddy.space.XrSpace
import dev.nargarnd.xrbuddy.space.windows.SpaceWindows
import dev.nargarnd.xrbuddy.space.tracking.HeadTracking
import dev.nargarnd.xrbuddy.space.tracking.awaitFirst1sSample

/**
 * The session state machine.
 *
 *   Idle ──(glasses display appears, auto-start on)──▶ Starting ──▶ Active
 *   Active ──(display removed / Stop)──▶ Restoring ──▶ Idle
 *
 * Starting = wait for the shell service, configure the display, put the Beast in standard mode,
 * launch Glasses Home, raise the foreground service, create the pointer + cursor overlay.
 */
class SessionManager(
    private val context: Context,
    private val shell: ShellClient,
    private val displays: GlassesDisplayMonitor,
    private val glasses: XrGlasses,
    /** VITURE-only settings (SDK log level, display-mode probes), whichever glasses are in use. */
    private val viture: GlassesController,
    /** The other XR Buddy build installed next to this one, if any ([SiblingBuild]). */
    private val siblingBuild: SiblingBuild,
    /** The head tracker on the glasses in use, for XR Space. */
    private val headTracking: HeadTracking,
    private val log: (String) -> Unit,
) {
    sealed interface State {
        data object Idle : State
        data class Starting(val displayId: Int, val step: UiText) : State
        /**
         * [displayId] is the glasses display; [workDisplayId] is where apps, Glasses Home and the
         * pointer live: the same display normally, the virtual display of the 3D desktop otherwise.
         * [space]: XR Space is open, a layer on top of what the session shows ([openSpace]).
         */
        data class Active(
            val displayId: Int,
            val workDisplayId: Int = displayId,
            val plainWork: Boolean = false,
            val space: dev.nargarnd.xrbuddy.space.SpaceState? = null,
        ) : State {
            /** Apps run on the 3D desktop's (or HUD's) virtual display. */
            val desktop3d get() = workDisplayId != displayId && !plainWork
        }
        data object Restoring : State
        /** [message]: shown in the user's language, logged in English. */
        data class Error(val message: UiText) : State
    }

    /** When the glasses USB control link is held open (callbacks only arrive while it is). */
    enum class LinkPolicy { OnDemand, DuringSession, Always }

    data class Settings(
        val autoStart: Boolean = true,
        val applyGlassesMode: Boolean = true,
        val openTrackpadOnStart: Boolean = true,
        /** Pointer speed multiplier (0.5 .. 2). */
        val pointerSpeed: Float = 1f,
        /** Scroll speed multiplier (0.5 .. 2). */
        val scrollSpeed: Float = 1f,
        /** An external mouse's speed multiplier (0.5 .. 2), apart from the trackpad's ([input]). */
        val mouseSpeed: Float = 1f,
        /** Dim the phone panel while the trackpad is in front (the glasses are the screen that matters). */
        val dimTrackpad: Boolean = true,
        /** Use Xiaomi's RecentsActivity on the glasses instead of the running-apps row. */
        val useXiaomiRecents: Boolean = false,
        /** Flattened ComponentName of an app to open on the glasses right after Glasses Home, or null. */
        val launchOnConnect: String? = null,
        /** Glasses USB control link: on demand, held while a session runs (default), or always. */
        val linkPolicy: LinkPolicy = LinkPolicy.DuringSession,
        /** libglasses log level mirrored into the app log (0 off, 1 errors, 2 info, 3 debug). */
        val sdkLogLevel: Int = Viture.LOG_ERROR,
        /** What the glasses display is: Standard 1920x1200, UltraWide or 3D SBS 3840x1200. */
        val canvas: Canvas = Canvas.Standard,
        /** 1920x1200 @120 Hz instead of @60 for the standard canvas (verified; a switch re-plugs the display, see [setRefresh120]). */
        val refresh120: Boolean = true,
        /** Draw the cursor overlay on the glasses (off = no cursor, for audio A/B testing). */
        val drawCursor: Boolean = true,
        /** How apps reach the glasses outside AI 3D and HUD ([PicturePath]). */
        val picturePath: PicturePath = PicturePath.Auto,
        /** In a session, media plays on the glasses' DisplayPort audio when they offer it ([GlassesAudio]). */
        val displayAudio: Boolean = true,
        /** Camera peek at 30 fps in room light: the camera keeps its frame rate, its gain keeps the brightness ([CameraPeek.setSmooth]). */
        val cameraSmooth: Boolean = true,
        val display: DisplayConfig.Prefs = DisplayConfig.Prefs(),
        /** 3D desktop: apps on a virtual display shown in stereo (needs the 3D SBS canvas). */
        val desktop3d: Boolean = false,
        /** The 3D desktop runs the game depth profile (DisplayMode.Game3D). */
        val desktopGame: Boolean = false,
        /** Depth strength of the 3D desktop, picked together with the films' (XrBuddyApp.setDepthStrength). */
        val desktopStrength: SbsSession.Strength = SbsSession.Strength.Default,
        /** Canvas to go back to when the 3D desktop is turned off. */
        val desktopRevertCanvas: Canvas = Canvas.Standard,
        /** HUD mode: apps on a virtual display drawn as neon outlines (Standard canvas; excludes the 3D desktop). */
        val hud: Boolean = false,
        /** HUD colour, ARGB. Mint green by default. */
        val hudColor: Int = HUD_MINT,
        /** HUD fill tint (share of the original brightness kept), 0..0.3. */
        val hudFill: Float = 0.06f,
        /** HUD glow strength, 0..1. */
        val hudGlow: Float = 0.40f,
        /** HUD wide-stroke fill opacity, 0..1 (0 = outlines only, 1 = solid). */
        val hudStroke: Float = 0.25f,
        /** Burn-in protection of the glasses' OLED panels ([ScreenProtection], #235): the main switch. */
        val protectScreen: Boolean = true,
        /** The picture goes black this many seconds after the glasses come off; 0 is never. */
        val protectOffAfterS: Int = 30,
        /** With no input and a still picture, it dims and then goes dark after these many seconds; 0 is never. */
        val protectDimAfterS: Int = 120,
        val protectDarkAfterS: Int = 300,
        /** The dark screen shows a small moving clock, else nothing. */
        val protectClock: Boolean = true,
        /** The picture moves by a pixel now and then ([PixelShift]). */
        val protectShift: Boolean = true,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs = context.getSharedPreferences("session", Context.MODE_PRIVATE)
    private val displayConfig = DisplayConfig(context, log)
    private val displayManager = context.getSystemService(DisplayManager::class.java)
    // A start refused on a display that is not there at that moment (a re-plug under way) is no
    // refusal of apps: onHomeLanded reads the display's validity when it is called.
    val launcher = AppLauncher(context, log).apply { onHomeRefused = { id, _ -> onHomeLanded(id, HomeRefusal.NOWHERE) } }
    val lock = LockController(context, shell, log)
    val calls = CallMonitor(context, shell, log)
    /** Media on the glasses' DisplayPort audio during a session. */
    val audio = GlassesAudio(context, shell, log) { !holding && sibling.mayHoldGlasses() }
    /** Pass-through camera on the glasses display (prototype). */
    val camera = CameraPeek(context, shell, log).apply { onWindows = { overlay?.bringToFront() } }
    private var callOverlay: CallOverlay? = null
    private var runningOverlay: RunningAppsOverlay? = null

    /** The other XR Buddy build (release or debug): only one drives the glasses at a time. */
    val sibling: SiblingBuild get() = siblingBuild

    /** This build holds the glasses ([holding]), for the glasses link's check (XrBuddyApp). */
    val holdsGlasses: Boolean get() = holding

    /**
     * This build holds the glasses (see [SiblingBuild]): from a session start until a requested stop
     * or an unplug, across the restarts in between. The other build is told of every change.
     */
    @Volatile private var holding = false
        set(value) {
            if (field == value) return
            field = value
            scope.launch(siblingIo) { sibling.tell(value) }
        }

    /** One call to the other build at a time, so its view of [holding] follows the order of changes. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val siblingIo = Dispatchers.IO.limitedParallelism(1)

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    private val _restarting = MutableStateFlow(false)
    /**
     * A running session is being restarted (a display mode change, a re-plug, a new picture path):
     * from the stop until it is active again, or fails, or the user stops it. The remotes and the
     * main screen say "Restarting" meanwhile, not the Restoring, Idle and Starting it goes through (#173).
     */
    val restarting: StateFlow<Boolean> = _restarting

    /** A running session is about to stop for a restart or a display mode switch (#173). */
    private fun markRestarting() {
        if (_state.value !is State.Active || _restarting.value) return
        _restarting.value = true
        log("Session: restarting")
    }

    /** The session stopped because its display went away, and starts again when it is back ([SessionReturn], #215). */
    @Volatile private var returning = false

    private val settingsStore = SettingsStore(prefs) { SbsSession.Strength.storedForFilms(context) }
    private val _settings = settingsStore.settings
    init {
        camera.setSmooth(_settings.value.cameraSmooth)
        // A restart ends when the session is active again or fails; a restart that never starts again
        // (the display did not come back) ends after a while.
        scope.launch {
            _state.collect { s ->
                if (s is State.Active || s is State.Error) _restarting.value = false
            }
        }
        scope.launch {
            _restarting.collect { on -> if (on) { delay(RESTARTING_MAX_MS); _restarting.value = false } }
        }
    }
    val settings: StateFlow<Settings> = _settings

    /** What is kept per Android build is kept for this one. */
    private val build = android.os.Build.FINGERPRINT

    /**
     * The glasses display refused Glasses Home ([HomeRefusal], #197), as recorded; it applies only on
     * the Android build it was recorded on ([homeRefusedHere]). Settings › Advanced › Glasses picture
     * shows it and forgets it ([forgetHomeRefusal]). Before [letterboxForced]: [glassesHostApps] reads it.
     */
    private val _homeRefusal = MutableStateFlow(HomeRefusal.decode(prefs.getString(KEY_HOME_REFUSAL, null)))
    val homeRefusal: StateFlow<HomeRefusal?> = _homeRefusal

    /**
     * What Android did with "Letterbox portrait-only apps" on the glasses display and on the work
     * display, for this Android build and the value asked for ([LetterboxCheck]). A session skips the
     * commands whose result is known; where Android keeps its own value (Android 17), the setting is
     * greyed out. A system update or another value checks again.
     */
    private val _letterboxPhysical = MutableStateFlow(LetterboxCheck.decode(prefs.getString(KEY_LETTERBOX_PHYSICAL, null)))
    private val _letterboxWork = MutableStateFlow(LetterboxCheck.decode(prefs.getString(KEY_LETTERBOX_WORK, null)))
    val letterboxChecks: Pair<LetterboxCheck?, LetterboxCheck?> get() = _letterboxPhysical.value to _letterboxWork.value

    /** The value Android applies whatever is set, on the display apps run on; null when the setting works there (or nothing is known yet). */
    val letterboxForced: StateFlow<Boolean?> = combine(_settings, _letterboxPhysical, _letterboxWork, _homeRefusal) { s, physical, work, _ ->
        LetterboxCheck.forcedValue(physical, work, appsOnWorkDisplay = !glassesHostApps(), build, s.display.ignoreOrientation)
    }.stateIn(scope, SharingStarted.Eagerly, null)

    /** Keeps what a session learned; an unreadable value ([outcome] null) changes nothing. */
    private fun recordLetterbox(work: Boolean, wanted: Boolean, outcome: LetterboxCheck.Outcome?) {
        outcome ?: return
        val flow = if (work) _letterboxWork else _letterboxPhysical
        val check = LetterboxCheck(build, wanted, outcome)
        if (flow.value == check) return
        flow.value = check
        prefs.edit().putString(if (work) KEY_LETTERBOX_WORK else KEY_LETTERBOX_PHYSICAL, check.encode()).apply()
        log("Letterbox setting ($wanted) on the ${if (work) "work display" else "glasses display"}: " + when (outcome) {
            LetterboxCheck.Outcome.Default -> "Android applies it by itself"
            LetterboxCheck.Outcome.Set -> "Android takes it"
            LetterboxCheck.Outcome.Forced -> "Android keeps its own value; greyed out where apps run there"
        })
    }

    /** Diag `letterbox:reset`: forget what Android did, so the next session checks again. */
    fun resetLetterboxCheck() {
        _letterboxPhysical.value = null
        _letterboxWork.value = null
        prefs.edit().remove(KEY_LETTERBOX_PHYSICAL).remove(KEY_LETTERBOX_WORK).apply()
    }

    /** The glasses display refused Glasses Home on this Android build: [PicturePath.Auto] uses the work display. */
    fun homeRefusedHere(r: HomeRefusal? = _homeRefusal.value): Boolean = r?.appliesTo(build) == true

    private fun recordHomeRefusal(landed: Int) {
        HomeRefusal(build, landed).let { _homeRefusal.value = it; prefs.edit().putString(KEY_HOME_REFUSAL, it.encode()).apply() }
        // The debug override "apps on the glasses display" would start the same refusal again.
        if (forceWorkDisplay == false) { forceWorkDisplay = null; log("Work display: the diag override 'off' is dropped: the glasses display refused apps") }
    }

    /**
     * Forgets the refusal: the next session tries the glasses display again. A running session on the
     * work display restarts there, as a new glasses picture does.
     */
    fun forgetHomeRefusal() {
        if (_homeRefusal.value == null) return
        _homeRefusal.value = null
        prefs.edit().remove(KEY_HOME_REFUSAL).apply()
        log("Glasses Home refusal forgotten; the next session tries the glasses display again")
        setPicturePath(_settings.value.picturePath)
    }

    /** Native display modes probed from Diagnostics: code -> accepted by this firmware. */
    private val _probedModes = MutableStateFlow(loadProbedModes())
    val probedModes: StateFlow<Map<Int, Boolean>> = _probedModes

    /** Pointer on the glasses display (or the 3D desktop's); non-null only while Active. */
    private var desktopPointer: PointerController? = null

    /** Where the trackpad's gestures go: XR Space's pointer while it is open, else the display's. */
    val pointer: dev.nargarnd.xrbuddy.trackpad.PointerSink? get() = space.pointer ?: desktopPointer
    private var overlay: CursorOverlay? = null

    /** An external mouse and keyboard on the glasses during a session (#123). */
    val input = dev.nargarnd.xrbuddy.input.ExternalInput(
        context, { shell.service }, { pointer },
        session = _state.map { it is State.Active }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, false),
        mouseSpeed = { _settings.value.mouseSpeed }, scrollSpeed = { _settings.value.scrollSpeed },
        wakes = { protection.input() }, scope = scope, log = log,
    )

    /** The glasses' panels rest while nobody wears them (#235). */
    val protection: ScreenProtection = ScreenProtection(
        context, scope,
        wear = glasses.state.map {
            when {
                it.phase != GlassesController.Phase.Connected -> RestRules.Wear.Unknown
                it.wearStatus == 1 -> RestRules.Wear.On
                it.wearStatus == 0 -> RestRules.Wear.Off
                else -> RestRules.Wear.Unknown
            }
        },
        config = _settings.map {
            fun ms(s: Int) = if (s > 0) s * 1000L else null
            ScreenProtection.Setup(
                RestRules.Config(it.protectScreen, ms(it.protectOffAfterS), ms(it.protectDimAfterS), ms(it.protectDarkAfterS)),
                clock = it.protectClock, shift = it.protectShift,
            )
        },
        target = combine(_state, _restarting, displays.display, glasses.state) { s, restarting, d, g ->
            when {
                s is State.Active -> ScreenProtection.Target(
                    s.displayId, session = true, keepOn = s.workDisplayId != s.displayId,
                    twoEyes = Canvas.of(g.displayMode) == Canvas.Sbs3D, layer = s.space,
                )
                // No session: HyperOS mirrors the phone on the glasses.
                (s is State.Idle || s is State.Error) && !restarting && d?.viture == true -> ScreenProtection.Target(d.displayId, session = false)
                else -> null
            }
        }.distinctUntilChanged(),
        picture = { space.picture ?: desktop.picture },
        shift = { x, y -> desktop.shift(x, y) },
        log = log,
    )

    /** Without a session the USB link stays open for the wear sensor while the glasses are plugged in (#235): the mirrored phone burns in too. */
    private fun protectsWithoutSession(s: Settings = _settings.value) =
        s.protectScreen && s.protectOffAfterS > 0 && s.linkPolicy != LinkPolicy.OnDemand &&
            displays.display.value?.viture == true && glasses.capabilities.value.wearSensor && (mayHoldIdleLink || idleLinkForTest)

    /**
     * With the release and the debug build installed, only the release keeps the link without a session: both would
     * want it, and the one that loses could not change the glasses' brightness from its main screen.
     */
    private val mayHoldIdleLink by lazy { !(sibling.takesOver && sibling.installed()) }
    /** Diag `oled:nosession:1`: the debug build keeps it all the same. */
    @Volatile var idleLinkForTest = false
        set(on) { field = on; idleLinkAsked.value++ }
    private val idleLinkAsked = MutableStateFlow(0)

    /** The 3D desktop; running only while a session is Active with [State.Active.desktop3d]. */
    val desktop = Desktop3D(context, shell, log).apply { onGone = { onDesktopGone() } }
    private val desktopFailures = ArrayDeque<Long>()

    /** Stops a session that keeps restarting itself (#193). Diag `loop`, the device report. */
    val restartGuard = RestartGuard()

    /** Display modes this phone did not show (#193): 120 Hz is greyed out with why ([refresh120Unavailable]). */
    private val unshownModesReal = UnshownModes(context.getSharedPreferences("unshown_modes", Context.MODE_PRIVATE), android.os.Build.FINGERPRINT)
    /** While diag `loop:unshown` plays a phone that lacks a mode: its own memory, so the test leaves nothing behind. */
    @Volatile private var unshownModesTest: UnshownModes? = null
    private val unshownModes get() = unshownModesTest ?: unshownModesReal

    // ---- XR Space ---------------------------------------------------------------------------

    /** The phone's screen rate held while the space is an activity on the glasses (#93). */
    private val peakRefresh = dev.nargarnd.xrbuddy.space.PeakRefresh(log)

    /** XR Space's host and head tracking; open only while a session is Active ([openSpace]). */
    val space: XrSpace = XrSpace(context, headTracking, glasses, { shell.service }, log).apply {
        onGone = { onSpaceHostGone() }
        windows.textDensityDpi = { _settings.value.display.density }
        windows.locked = { block -> sessionMutex.withLock { block() } }
        act = { what, block -> spaceWindows(what, action = block) }
        // The session goes on: the windows are kept for the next open (the plan, 3b.2).
        onTrackingLost = { why -> scope.launch { sessionMutex.withLock { closeSpaceLocked("head tracking stopped: $why", keepWindows = true) } } }
        onRendererFailed = { why -> scope.launch { sessionMutex.withLock { closeSpaceLocked(why, keepWindows = true) } } }
    }

    /**
     * XR Space was opened and not closed since: across a session restart (a mode switch's re-plug,
     * a shell service started again) it comes back when the session is active again.
     */
    private var spaceWanted = false

    /** The connection that owns the 1S space, including windows parked since an Exit. */
    private var opened1s: GlassesDisplayMonitor.Info? = null
    private var connecting1s: Job? = null

    private fun oneSDriver() = (glasses as? GlassesSelector)?.takeIf {
        it.isXreal1s || (it.isXrealControl && it.xreal.isOneS)
    }

    private fun live1s(): GlassesDisplayMonitor.Info? {
        if (oneSDriver() == null || glasses.currentCanvas != Canvas.Standard) return null
        // The monitor deliberately holds the old Info for a moment after a display is removed.
        return displays.display.value?.takeIf { displayManager.getDisplay(it.displayId)?.isValid == true }
    }

    /** Both the requested display and the one present after waiting must still own these windows. */
    private suspend fun check1sOwner(requested: GlassesDisplayMonitor.Info?): Boolean {
        val previous = opened1s ?: return true
        if (SpaceRules.same1sDisplay(previous, requested) && SpaceRules.same1sDisplay(previous, live1s())) return true
        closeSpaceLocked("the XREAL 1S display changed")
        return false
    }

    /** Until when (uptime ms) a switch back to 2D for the space is on its way (#102); 0 when none. */
    private var twoDAskedUntil = 0L

    /** What the space's status line says once it is back, after a switch it made (#102). */
    private var spaceNotice: UiText? = null

    /** Whether the space's request for 2D went out (#102): only then does a new 3D re-plug give up. */
    private var twoDSent = false

    /** Until when (uptime ms) [spaceNotice] shows again at each return of the space. */
    private var spaceNoticeUntil = 0L

    /** An open (not a resume) that waits for the switch to 2D (#102): its Restore last space; null when none. */
    private var twoDRestore: Boolean? = null

    /** What to do while the other build has the glasses; null when it has not. */
    private fun siblingHolds(): UiText? = if (!holding && sibling.holds.value) UiText(R.string.session_stop_other, sibling.name) else null

    /** Why XR Space can't open now ([SpaceRules.unavailable]); null when it can. */
    fun spaceUnavailable(): UiText? = SpaceRules.unavailable(
        active = _state.value is State.Active,
        // Also while the head tracking check holds the motion sensor's stream (#118).
        hostImu = headTracking.unavailable,
        sibling = siblingHolds(),
        hud = _settings.value.hud,
        desktop3d = _settings.value.desktop3d,
        film = dev.nargarnd.xrbuddy.media.SbsPlayerActivity.current != null,
    )

    /**
     * Only the display mode keeps XR Space closed (HUD, the 3D desktop, the Wide canvas) and the
     * glasses can show Standard: Glasses Home's row then switches to Standard and opens it (#147).
     * The Wide canvas's reason comes through the head tracking, so it is set aside only when the
     * glasses could track in Standard (a motion sensor the app reads, a control link).
     */
    private fun spaceViaStandard(): Boolean {
        val s = _state.value as? State.Active ?: return false
        if (s.space != null || displayMode() == DisplayMode.Standard || unavailableReason(DisplayMode.Standard) != null) return false
        val wide = glasses.currentCanvas == Canvas.UltraWide
        val trackingInStandard = glasses.capabilities.value.hostImu && glasses.controlUnavailable == null
        return SpaceRules.unavailable(
            active = true,
            // Only the canvas's reason is set aside: the head tracking check can hold the sensor too.
            hostImu = if (wide && trackingInStandard) headTracking.heldBy else headTracking.unavailable,
            sibling = siblingHolds(),
            hud = false, desktop3d = false,
            film = dev.nargarnd.xrbuddy.media.SbsPlayerActivity.current != null,
        ) == null
    }

    /** The wait of [openSpaceViaStandard]; another pick of the mode or a stop ends it. */
    private var viaStandard: Job? = null

    /**
     * Glasses Home's row when only the mode is in the way (#147): Standard first, then the space.
     * The switch restarts the session: the space opens on the session that comes back (a new
     * Active), and only if it can open at once there. A user who did something else meanwhile (a
     * film, another mode, a stop) does not get a space later.
     */
    private fun openSpaceViaStandard() {
        log("XR Space: switching to Standard first (Glasses Home)")
        val before = _state.value
        setDisplayMode(DisplayMode.Standard)
        viaStandard = scope.launch {
            val back = withTimeoutOrNull(VIA_STANDARD_UP_MS) { _state.first { it !== before && it is State.Active } }
            if (back == null) { log("XR Space: not opened; the session did not come back"); return@launch }
            val ready = withTimeoutOrNull(VIA_STANDARD_SETTLE_MS) {
                while (spaceUnavailable() != null || displayMode() != DisplayMode.Standard) delay(250)
                true
            }
            if (ready == null) { log("XR Space: not opened; ${spaceUnavailable() ?: "the glasses are not in Standard"}"); return@launch }
            openSpace()
        }
    }

    /** What Glasses Home's XR Space entry shows now (and diag `space:entry`). Main thread. */
    fun spaceEntry(): dev.nargarnd.xrbuddy.space.SpaceEntryState {
        val s = _state.value
        val open = (s as? State.Active)?.space != null
        val parked = space.windows.parked
        val restore = space.settings.value.restoreLastSpace
        val unavailable = if (open) null else spaceUnavailable()
        return SpaceRules.entry(
            open = open, hostShown = space.hostShown, windows = space.windows.count,
            starting = s is State.Starting || connecting1s?.isActive == true, unavailable = unavailable, restore = restore,
            kept = if (parked) space.windows.count else 0,
            refused = spaceRefused,
            viaStandard = unavailable != null && spaceViaStandard(),
            // Only read when it shows: the store and the installed apps.
            stored = if (!open && unavailable == null && restore && !parked) space.windows.storedCount() else 0,
        )
    }

    /** Glasses Home's XR Space entry: opens the space, or brings it back in front if it is open. */
    fun spaceEntryTapped() {
        // Greyed: the row can't be tapped; this keeps the diag's tap to the same rule.
        (spaceEntry() as? dev.nargarnd.xrbuddy.space.SpaceEntryState.Unavailable)?.let { log("XR Space: not opened from Glasses Home (${it.reason})"); return }
        if (spaceEntry() is dev.nargarnd.xrbuddy.space.SpaceEntryState.ViaStandard) { openSpaceViaStandard(); return }
        if ((_state.value as? State.Active)?.space == null) { log("XR Space: opened from Glasses Home"); openSpace(); return }
        if (space.bringToFront()) log("XR Space: back in front (Glasses Home)")
        else log("XR Space: Glasses Home's entry tapped while the space is open; nothing to bring in front (its host is ${space.host?.label ?: "coming back"})")
    }

    /**
     * Opens XR Space over what the session shows; the log says why when it can't. [restore]: with
     * Restore last space on, the windows it had come back (not for the smoke test's space).
     */
    fun openSpace(restore: Boolean = true) { scope.launch { sessionMutex.withLock { openSpaceLocked(fromRestart = false, restoreAsked = restore) } } }

    /**
     * Closes XR Space: the session's own picture is back at once. Its windows stay with their apps,
     * displays off, until it opens again or the session stops (the plan, 3b.2).
     */
    fun exitSpace() { scope.launch { sessionMutex.withLock { closeSpaceLocked("closed", keepWindows = true) } } }

    /**
     * The control link and sensor socket can take several seconds to open. Wait outside the
     * session lock for a fresh sample before creating the space. Its three-second check starts
     * then, using the same tracker. Stop, Exit and a different display all cancel this open.
     */
    private fun await1sLink(one: GlassesSelector, display: GlassesDisplayMonitor.Info, fromRestart: Boolean, restoreAsked: Boolean) {
        val x = one.xreal
        val epoch = sessionEpoch
        if (x.state.value.phase == GlassesController.Phase.Disconnected) x.connect()
        connecting1s = scope.launch {
            withTimeoutOrNull(x.startupTimeoutMs) {
                combine(one.active, x.usbPresent, x.state) { driver, usb, state ->
                    driver !== x || !usb || state.phase == GlassesController.Phase.Connected || state.phase == GlassesController.Phase.Error
                }.first { it }
            }
            val linked = x.state.value.phase == GlassesController.Phase.Connected
            val lease = if (linked && one.isXrealControl && x.isOneS && epoch == sessionEpoch &&
                SpaceRules.same1sDisplay(display, live1s()) && spaceUnavailable() == null
            ) headTracking.lease() else null
            try {
                val before = headTracking.tracker?.samples ?: 0L
                val received = lease != null && awaitFirst1sSample(
                    active = { lease.alive && one.isXrealControl && x.isOneS && x.imuInUse && epoch == sessionEpoch },
                    sample = { headTracking.tracker?.samples ?: 0L },
                    after = before,
                )
                sessionMutex.withLock {
                    connecting1s = null
                    if (epoch != sessionEpoch || _state.value !is State.Active) return@withLock
                    if (!SpaceRules.same1sDisplay(display, live1s())) {
                        closeSpaceLocked("the XREAL 1S display changed during startup")
                    } else if (!one.isXrealControl || !x.isOneS) {
                        closeSpaceLocked("the XREAL 1S driver changed during startup", keepWindows = true)
                    } else if (received && lease.alive && x.state.value.phase == GlassesController.Phase.Connected) {
                        openSpaceLocked(fromRestart, restoreAsked, first1sSample = true)
                    } else {
                        val reason = spaceUnavailable() ?: x.hostImuUnavailable ?: x.state.value.lastError ?: UiText(R.string.xreal_stream)
                        spaceRefused = UiText(R.string.home_space_refused, reason)
                        val stage = if (linked) "first motion sample" else "control link"
                        log("XR Space: XREAL 1S $stage unavailable ($reason)")
                        closeSpaceLocked(reason.toString(), report = false, keepWindows = true)
                    }
                }
            } finally {
                // XrSpace takes its own reference on success. A stale lease cannot stop a later tracker.
                lease?.release()
            }
        }
    }

    /**
     * With [sessionMutex] held. [fromRestart]: a session start brings back the space a restart closed,
     * or opens the one that waited for a switch to 2D ([twoDRestore]). [restoreAsked]: see [openSpace].
     */
    private suspend fun openSpaceLocked(fromRestart: Boolean, restoreAsked: Boolean = true, first1sSample: Boolean = false) {
        if (connecting1s?.isActive == true) return
        val s = _state.value as? State.Active
        if (s?.space != null) { log("XR Space: already open"); return }
        // An open that waited for the switch to 2D (#102) goes on as it was asked: not a resume.
        val waited = if (fromRestart) twoDRestore else null
        val resume = fromRestart && waited == null
        val restore = waited ?: restoreAsked
        // Back from the switch to 2D the space asked for: the glasses' mode read back catches up a
        // moment after the session starts (the Beast can still say UltraWide).
        if (fromRestart && android.os.SystemClock.uptimeMillis() < twoDAskedUntil) {
            kotlinx.coroutines.withTimeoutOrNull(MODE_CATCH_UP_MS) {
                while (spaceUnavailable() != null && glasses.currentCanvas == Canvas.UltraWide) kotlinx.coroutines.delay(100)
            }
        }
        spaceUnavailable()?.let { why ->
            if (fromRestart) closeSpaceLocked("it can't come back: $why", keepWindows = true) else log("XR Space: not opened ($why)")
            return
        }
        // 3D SBS that the app did not ask for (the glasses' display-mode button, #102; the 3D desktop
        // and a film make the space unavailable above): the space would draw one picture across both
        // eyes. The glasses go back to 2D, and the space opens with the session on that canvas.
        val now = android.os.SystemClock.uptimeMillis()
        // By the display's width: the mode read back from the glasses lags the re-plug a button makes.
        val sbs = canvasShown(Canvas.Sbs3D, displays.display.value?.width, glasses.currentCanvas, glasses.wideCanvas)
        // Given up only once a request went out: a re-plug while the request still waits asks anew.
        when (SpaceRules.on3D(sbs = sbs, askedAlready = twoDSent && now < twoDAskedUntil)) {
            SpaceRules.On3D.Open -> Unit
            SpaceRules.On3D.GiveUp -> {
                // Asked already, and the glasses are still in 3D: no loop of re-plugs.
                log("XR Space: not opened (the glasses stay in 3D SBS)")
                closeSpaceLocked("the glasses stay in 3D", report = false, keepWindows = true)
                return
            }
            SpaceRules.On3D.BackTo2D -> {
                val until = now + TWO_D_GRACE_MS
                twoDAskedUntil = until
                twoDSent = false
                if (!fromRestart) twoDRestore = restoreAsked
                spaceWanted = true
                spaceNotice = UiText(R.string.space_notice_2d)
                spaceNoticeUntil = until
                log("XR Space: the glasses are in 3D SBS; back to 2D, the space ${if (fromRestart) "comes back" else "opens"} with the session")
                scope.launch {
                    // The glasses take no mode while their own switch settles, and the app does not know
                    // when a press of their button or menu began: 2D is asked once they settled, and
                    // again when the display is still 3D SBS later (POCO F8 Ultra: a request 0.1 s
                    // after the re-plug was ignored; the same one later worked).
                    var waited = 0L
                    for (wait in TWO_D_ASK_AFTER_MS) {
                        delay(wait); waited += wait
                        val stop = sessionMutex.withLock {
                            if (twoDAskedUntil != until || !spaceWanted) return@withLock true // back already, or closed
                            // A film or the 3D desktop started meanwhile: their 3D stays, and the space does not open.
                            spaceUnavailable()?.let { why ->
                                log("XR Space: not opened ($why)")
                                closeSpaceLocked(why.toString(), report = false, keepWindows = true)
                                return@withLock true
                            }
                            if (canvasShown(Canvas.Sbs3D, displays.display.value?.width, glasses.currentCanvas, glasses.wideCanvas)) {
                                log("XR Space: asking the glasses for 2D (${waited / 1000} s after they went to 3D SBS)")
                                twoDSent = true
                                // The line outlasts the return this request starts (up to two re-plugs).
                                spaceNoticeUntil = maxOf(spaceNoticeUntil, android.os.SystemClock.uptimeMillis() + NOTICE_AFTER_2D_MS)
                                canvasTo(Canvas.Standard)
                            }
                            false
                        }
                        if (stop) return@launch
                    }
                    // A switch refused, or no re-plug: the space does not stay half open.
                    delay((TWO_D_GRACE_MS - waited).coerceAtLeast(0L))
                    sessionMutex.withLock {
                        if (twoDAskedUntil == until && spaceWanted && (_state.value as? State.Active)?.space == null) {
                            log("XR Space: not opened (the glasses did not go back to 2D)")
                            closeSpaceLocked("the glasses did not go back to 2D", report = false, keepWindows = true)
                        }
                    }
                }
                return
            }
        }
        s ?: return
        val kind = SpaceRules.host(glassesHostApps = sessionHostApps)
        val one = oneSDriver()
        val controller = one?.takeIf { it.isXrealControl }?.xreal
        val opening1s = if (one != null) live1s()?.takeIf { it.displayId == s.displayId } else null
        if (one != null && opening1s == null) {
            closeSpaceLocked("the XREAL 1S display is gone")
            return
        }
        if (one != null && controller != null && opening1s != null && !first1sSample) {
            await1sLink(one, opening1s, fromRestart, restoreAsked)
            return
        }
        val error = space.open(s.displayId, kind)
            ?: if (space.awaitHost(HOST_WAIT_MS)) null else "its ${kind.label} did not come up"
        if (error != null) {
            // Also lets go of the mirror's hold that a restart kept for the space.
            if (fromRestart) closeSpaceLocked("it can't come back: $error", keepWindows = true)
            else { log("XR Space: not opened ($error)"); closeSpaceLocked(error, report = false, keepWindows = true) }
            return
        }
        // The head tracking check (#101): a model whose motion sensor XR Buddy reads wrong would show a
        // space that turns the wrong way. A restart keeps the tracker and its earlier verdict.
        when (val v = space.awaitStartCheck(START_CHECK_MS)) {
            is dev.nargarnd.xrbuddy.space.tracking.StartCheck.Verdict.Failed -> {
                log("XR Space: not opened (head tracking check: ${v.reason} ${v.figures})")
                spaceRefused = UiText(R.string.home_space_refused, v.reason)
                closeSpaceLocked(v.reason.toString(), report = false, keepWindows = true)
                return
            }
            is dev.nargarnd.xrbuddy.space.tracking.StartCheck.Verdict.Passed -> log("XR Space: head tracking check passed (${v.figures})")
            else -> {
                // A missing One-series network must not open a space with a frozen camera.
                if (one != null) {
                    val failure = if (controller != null) controller.hostImuUnavailable ?: controller.state.value.lastError else one.xrealFailure
                    val reason = failure ?: UiText(R.string.xreal_stream)
                    spaceRefused = UiText(R.string.home_space_refused, reason)
                    log("XR Space: XREAL 1S start check timed out ($reason)")
                    closeSpaceLocked(reason.toString(), report = false, keepWindows = true)
                    return
                }
                log("XR Space: head tracking check had no verdict within ${START_CHECK_MS / 1000} s; the space opens")
                // A model whose head tracking is not verified (#116): the check is the guard against
                // wrong units or axes, and its stream can start late (a rate the glasses do not
                // keep costs 2 s). A verdict that comes after the open still closes the space.
                if (!glasses.capabilities.value.hostImuVerified) {
                    lateCheckJob?.cancel()
                    lateCheckJob = scope.launch { lateStartCheck() }
                }
            }
        }
        // A re-plug can also happen during awaitHost or the IMU check. Never attach kept windows
        // to a replacement display, even if Android assigned the old display id to it.
        if (!check1sOwner(opening1s)) return
        if (opening1s != null && !SpaceRules.same1sDisplay(opening1s, live1s())) {
            closeSpaceLocked("the XREAL 1S display changed during startup")
            return
        }
        spaceRefused = null
        spaceWanted = true
        opened1s = opening1s
        // The work display's mirror composes layers nobody sees while the space covers it. After a
        // restart the hold is still on: the work display started without the mirror.
        if (kind == XrSpace.Host.Overlay && !desktop.mirrorHeld) log("XR Space: work display mirror ${desktop.holdMirror(true)}")
        _state.value = s.copy(space = SpaceState(kind))
        // The space draws its own cursor: the display's would show over it (activity host).
        runCatching { overlay?.hide() }
        log("XR Space: ${if (resume) "back" else "open"} (${kind.label} on display ${s.displayId})")
        twoDAskedUntil = 0L
        twoDRestore = null
        // Each time the space is back while the switch to 2D settles: the Beast comes back through
        // 60 Hz, so a first return is followed by another re-plug, and the line must outlast the last.
        spaceNotice?.let { if (android.os.SystemClock.uptimeMillis() < spaceNoticeUntil) space.notice(it) else spaceNotice = null }
        // Glasses that may still move the picture themselves: the user is told what to set on them (#210).
        if (!resume && glasses.capabilities.value.ownTrackingByHand) space.notice(UiText(R.string.space_notice_follow_first))
        // The activity host is paced by the phone's screen: held at its fastest rate meanwhile (#93).
        // A restart that brought the space back on the overlay host lets it go.
        if (kind == XrSpace.Host.Activity) holdPeakRefresh() else releasePeakRefresh()
        // Back from a restart, or windows kept since the last Exit: their displays get their surfaces back.
        if (resume || space.windows.parked) space.windows.resume()
        // Settings › XR Space › Restore last space: the windows these glasses had last time.
        else if (restore && space.settings.value.restoreLastSpace && space.windows.count == 0) space.windows.resumeStored()
    }

    private var lateCheckJob: kotlinx.coroutines.Job? = null

    /** The start check's verdict came after the space opened ([LATE_CHECK_MS] at most): a failed one closes it, with the reason. */
    private suspend fun lateStartCheck() {
        val v = space.awaitStartCheck(LATE_CHECK_MS) as? dev.nargarnd.xrbuddy.space.tracking.StartCheck.Verdict.Failed ?: return
        sessionMutex.withLock {
            if ((_state.value as? State.Active)?.space == null) return
            log("XR Space: closed (head tracking check: ${v.reason} ${v.figures})")
            spaceRefused = UiText(R.string.home_space_closed, v.reason)
            closeSpaceLocked(v.reason.toString(), report = false, keepWindows = true)
        }
    }

    /**
     * Closes a space kept for a restart that will not come, and releases windows kept since an Exit:
     * a stop asked for while the session waits for its display (Idle), the other build taking the
     * glasses, an unplug.
     */
    private suspend fun closeKeptSpace(why: String) {
        if (spaceWanted || space.isOpen || space.windows.count > 0 || connecting1s?.isActive == true) sessionMutex.withLock { closeSpaceLocked(why) }
    }

    /**
     * With [sessionMutex] held. Closes the space and the head tracking it ran; [why] is for the log
     * ([report]). [keepWindows]: the session goes on, and the windows wait with their apps for the
     * next open ([SpaceWindows.park]); otherwise they are released and their apps move to the phone.
     */
    private suspend fun closeSpaceLocked(why: String, report: Boolean = true, keepWindows: Boolean = false) {
        connecting1s?.cancel()
        connecting1s = null
        val was = spaceWanted || space.isOpen
        spaceWanted = false
        twoDAskedUntil = 0L
        twoDSent = false
        twoDRestore = null
        spaceNotice = null
        space.close()
        if (keepWindows) space.windows.park() else space.windows.closeAll()
        if (space.windows.count == 0) opened1s = null
        val active = _state.value as? State.Active
        active?.takeIf { it.space != null }?.let { _state.value = it.copy(space = null) }
        if (active != null && playerDisplayId == null) runCatching { overlay?.show() }
        // In a session that stops, the work display goes anyway: only the hold is let go.
        if (desktop.mirrorHeld) desktop.holdMirror(false, apply = active != null).let { if (active != null) log("XR Space: work display mirror $it") }
        releasePeakRefresh()
        if (was && report) log("XR Space: closed ($why)")
    }

    /** Diag `space:peak`: whether the phone's screen is held at its fastest rate while the space is an activity on the glasses. */
    @Volatile var spacePeakRefresh = true

    /** Puts the phone's screen rate back, if the space held it (else when the shell service is next ready). */
    private suspend fun releasePeakRefresh() {
        if (!peakRefresh.held) return
        val service = shell.service ?: return
        withContext(Dispatchers.IO) { runCatching { peakRefresh.release(service) }.onFailure { log("XR Space: the phone's screen rate not put back ($it)") } }
    }

    /** Holds the phone's screen at its fastest rate (the activity host); with no shell service, when it is ready. */
    private suspend fun holdPeakRefresh() {
        if (!spacePeakRefresh) return
        val hz = peakScreenRate() ?: return
        val service = shell.service ?: run { log("XR Space: the phone's screen rate not held yet (no shell service; held when it is ready)"); return }
        withContext(Dispatchers.IO) { runCatching { peakRefresh.hold(service, hz) }.onFailure { log("XR Space: the phone's screen rate not set ($it)") } }
    }

    /** The phone screen's fastest refresh rate at its current size; null with one rate only. */
    private fun peakScreenRate(): Float? {
        val d = displayManager.getDisplay(android.view.Display.DEFAULT_DISPLAY) ?: return null
        val modes = d.supportedModes.map { dev.nargarnd.xrbuddy.space.FastScreen.Mode(it.modeId, it.physicalWidth, it.physicalHeight, it.refreshRate) }
        val id = dev.nargarnd.xrbuddy.space.FastScreen.fastest(modes, d.mode.modeId) ?: return null
        // A phone whose screen does not go above 60 Hz has nothing to hold.
        return modes.first { it.id == id }.hz.takeIf { it > 61f }
    }

    /** Why the last try to open the space did not (the head tracking check, #101); shown on Glasses Home's entry. */
    @Volatile private var spaceRefused: UiText? = null

    /** Opens a window showing [content] in the open space (an app, the app picker, the diag's text page). */
    fun spaceOpen(content: SpaceWindows.Content, scale: Float = 1f, arrival: SpaceWindows.Arrival = SpaceWindows.Arrival.Ask) = spaceWindows("open") { w ->
        w.open(content, scale = scale, arrival = arrival)?.let { log("XR Space: window $it open (${w.count} in all)") }
    }

    /** Closes window [id] [how]; [id] null closes them all that way. */
    fun spaceClose(id: Int?, how: SpaceWindows.Close) = spaceWindows("close") { w ->
        if (id == null) w.closeEach(how) else if (!w.close(id, how)) log("XR Space: no window $id")
    }

    /** Opens again the windows the space of these glasses had ("Resume"). */
    fun spaceResume() = spaceWindows("resume") { it.resumeStored() }

    /** Turns window [id] between landscape and portrait (its handle bar's Rotate). */
    fun spaceRotate(id: Int) = spaceWindows("rotate") { if (!it.rotate(id)) log("XR Space: window $id not turned") }

    /** The picker on [pickerDisplayId] picked [component]: it opens in the picker's place. */
    fun spacePicked(pickerDisplayId: Int, component: android.content.ComponentName) = spaceWindows("pick") { it.picked(pickerDisplayId, component) }

    /** The question in the window on [askDisplayId] was answered: its app comes in as [arrival] says. */
    fun spaceAnswered(askDisplayId: Int, arrival: SpaceWindows.Arrival) =
        spaceWindows("answer", skipped = { dev.nargarnd.xrbuddy.space.windows.SpaceAskActivity.rearm(askDisplayId) }) { it.answered(askDisplayId, arrival) }

    /** Diag: answers the question of window [id] (null: the focused one). */
    fun spaceAnswer(id: Int?, arrival: SpaceWindows.Arrival) = spaceWindows("answer") { w ->
        val target = id ?: w.focused()
        if (target == null || !w.answer(target, arrival)) log("XR Space: window ${target ?: "-"} asks nothing")
    }

    /** Runs [action] on the windows of the open space, with the session's lock held. */
    private fun spaceWindows(what: String, skipped: () -> Unit = {}, action: suspend (SpaceWindows) -> Unit) {
        scope.launch {
            sessionMutex.withLock {
                if ((_state.value as? State.Active)?.space == null) { log("XR Space: open it first (no $what)"); skipped(); return@withLock }
                action(space.windows)
            }
        }
    }

    /**
     * The host went away by itself. A mode switch's re-plug takes it down, and the session restart
     * that follows brings it back; so does a re-plug the display collector restarts the session for.
     * If neither has brought it back after a moment (and the switch, if one is in flight, is over),
     * the space closes.
     */
    private fun onSpaceHostGone() = scope.launch {
        while (switching) delay(500)
        delay(2_000)
        sessionMutex.withLock {
            val s = _state.value as? State.Active ?: return@withLock // stopped: a start brings it back, or an unplug closes it
            if (s.space == null || space.hostShown) return@withLock
            closeSpaceLocked("its host went away", keepWindows = true)
        }
    }

    /**
     * Turns the 3D desktop on or off. Either way the session restarts: a switch to or from the 3D SBS
     * canvas restarts it through the display (re-plugged or resized) or, when the display stays as
     * it is, through [restartIfLookStale]; when no canvas change is needed it is restarted here. The
     * setting persists, so every later session with the glasses in 3D SBS starts as a 3D desktop.
     */
    fun setDesktop3D(on: Boolean) {
        val s = _settings.value
        if (s.desktop3d == on) return
        val asked = canvasTarget
        val ticket = newPick()
        switchingUntil = android.os.SystemClock.uptimeMillis() + SWITCH_GRACE_MS
        markRestarting()
        scope.launch {
            if (rememberAppsForSwitch(ticket)) switchDesktop(s, on, asked)
        }
    }

    /**
     * Until this uptime a mode switch is in flight: the renderer closing is expected then (the
     * canvas re-plug takes it down a few seconds before the display itself goes), not a failure.
     * Cleared once a session starts in the new mode.
     */
    @Volatile private var switchingUntil = 0L
    private val switching get() = android.os.SystemClock.uptimeMillis() < switchingUntil

    /**
     * Apps open where apps run on the glasses (the work display, or the glasses display itself),
     * reopened there after a mode switch.
     */
    private var carryOver: List<android.content.ComponentName> = emptyList()

    /**
     * The canvas a Standard/UltraWide switch went to, for [carryOver]: the apps are reopened only in a
     * session on that canvas, not in one that starts before its re-plug and is about to go. Null
     * for the other mode switches.
     */
    private var carryOverCanvas: Canvas? = null

    /**
     * Counts the mode picks. A switch lists the open apps before it acts, and picks can come faster
     * than that (two taps, or Wide then HUD): only the newest pick acts, and the older ones drop out
     * once their list is in. See [rememberAppsForSwitch].
     */
    private var pick = 0

    /** A number for a mode pick, taken when it is made; a Standard/UltraWide pick still waiting no longer counts. */
    private fun newPick(): Int {
        canvasTarget = null
        return ++pick
    }

    /**
     * Lists the apps open on the glasses into [carryOver] for the switch picked as [ticket]. False
     * when a newer pick came in meanwhile: that one carries the switch, and this one does nothing.
     */
    private suspend fun rememberAppsForSwitch(ticket: Int): Boolean {
        val id = (_state.value as? State.Active)?.workDisplayId
        val service = shell.service
        val apps = if (id == null || service == null) emptyList() else withContext(Dispatchers.IO) {
            runCatching { TaskLister.runningOnDisplay(service, id, PhoneProfile.notRunningApps(context)) }
                .getOrDefault(emptyList()).map { it.component }
        }
        if (ticket != pick) return false
        carryOver = apps
        carryOverCanvas = null
        if (apps.isNotEmpty()) log("Mode switch: will reopen ${apps.joinToString { it.packageName }}")
        return true
    }

    private fun switchDesktop(s: Settings, on: Boolean, asked: Canvas?) {
        val now = glasses.currentCanvas ?: s.canvas
        if (on) {
            if (s.hud) log("HUD mode off (the 3D desktop replaces it)")
            val revert = asked ?: now
            updateSettings { it.copy(desktop3d = true, hud = false, desktopRevertCanvas = if (revert != Canvas.Sbs3D) revert else it.desktopRevertCanvas) }
            log("3D desktop on" + if (now != Canvas.Sbs3D) "; switching the glasses to 3D SBS" else "")
            if (now != Canvas.Sbs3D) canvasTo(Canvas.Sbs3D) else restartSession()
        } else {
            updateSettings { it.copy(desktop3d = false) }
            val back = s.desktopRevertCanvas
            log("3D desktop off" + if (now == Canvas.Sbs3D && back != Canvas.Sbs3D) "; canvas back to ${back.label}" else "")
            if (now == Canvas.Sbs3D && back != Canvas.Sbs3D) canvasTo(back) else restartSession()
        }
    }

    /**
     * Canvas picked by the user (Glasses panel). The bare 3D SBS canvas is no use for anything but
     * SBS video, which switches it by itself, so picking it means the 3D desktop; picking another
     * canvas while the desktop is on turns the desktop off and lands on that canvas.
     */
    fun selectCanvas(canvas: Canvas) {
        when {
            canvas == Canvas.Sbs3D -> setDesktop3D(true)
            _settings.value.desktop3d -> {
                updateSettings { it.copy(desktopRevertCanvas = canvas) }
                setDesktop3D(false)
            }
            canvas == Canvas.UltraWide && _settings.value.hud -> {
                // HUD lives on the Standard canvas only; the re-plug restarts the session without it.
                log("HUD mode off (UltraWide canvas)")
                updateSettings { it.copy(hud = false) }
                canvasKeepingApps(canvas)
            }
            else -> canvasKeepingApps(canvas)
        }
    }

    /**
     * A switch between Standard and UltraWide: the apps open on the glasses are remembered first
     * and reopened once the session runs again, as for the other mode switches. One UI (Galaxy Tab
     * S8, apps on the glasses display itself) removes the glasses display for the switch and adds
     * a new one, and moves the apps to the tablet's screen about 0.6 s after the command (#33);
     * the work display of Android 17 is released by the session restart. So they are listed
     * before the command goes out.
     *
     * While they are listed the canvas asked for is [canvasTarget] ([displayMode] shows it). A later
     * pick of any mode replaces it. Picked back to the canvas the glasses are in, nothing goes out
     * and nothing is reopened. Should the command go out but lead to no restart (the glasses refused
     * it), the list lapses after [SWITCH_GRACE_MS].
     */
    private fun canvasKeepingApps(canvas: Canvas) {
        val ticket = newPick()
        if (_state.value !is State.Active) {
            // Between the sessions of a switch in flight: its apps wait for a session on this canvas.
            if (switching) carryOverCanvas = canvas
            canvasTo(canvas)
            return
        }
        canvasTarget = canvas
        switchingUntil = android.os.SystemClock.uptimeMillis() + SWITCH_GRACE_MS
        markRestarting()
        scope.launch {
            if (!rememberAppsForSwitch(ticket)) return@launch
            canvasTarget = null
            if (canvas == glasses.currentCanvas) { carryOver = emptyList(); switchingUntil = 0L; _restarting.value = false; return@launch }
            carryOverCanvas = canvas
            canvasTo(canvas)
        }
    }

    /** The Standard/UltraWide pick whose apps are still being listed; null otherwise. */
    @Volatile private var canvasTarget: Canvas? = null

    /** The canvas the glasses are in, or the one asked for that is still on its way. */
    private fun canvasNow(): Canvas? = canvasTarget ?: glasses.currentCanvas

    /** What the glasses show: the one choice behind the trackpad's Mode button. */
    enum class DisplayMode(val label: String, val short: String = label) {
        Standard("Standard"), Wide("Wide"), Desktop3D("3D"), Game3D("3D Game"), Hud("HUD")
    }

    fun displayMode(s: Settings = _settings.value, canvas: Canvas? = canvasNow()): DisplayMode = when {
        s.hud -> DisplayMode.Hud
        s.desktop3d -> if (s.desktopGame) DisplayMode.Game3D else DisplayMode.Desktop3D
        canvas == Canvas.UltraWide -> DisplayMode.Wide
        else -> DisplayMode.Standard
    }

    /**
     * Why the glasses in use can't show [mode], for a greyed-out mode button; null when they can.
     * Glasses whose canvas the app can't switch (no SDK) show what their own buttons chose.
     */
    fun unavailableReason(mode: DisplayMode): UiText? {
        // Mono and stereo inside the space come later; the 120 Hz switch stays (the space survives it).
        if ((_state.value as? State.Active)?.space != null && mode != displayMode()) return SpaceRules.EXIT_FIRST
        val canvas = when (mode) {
            DisplayMode.Standard, DisplayMode.Hud -> Canvas.Standard
            DisplayMode.Wide -> Canvas.UltraWide
            DisplayMode.Desktop3D, DisplayMode.Game3D -> Canvas.Sbs3D
        }
        // The 3D modes also need a phone that runs the depth model fast enough.
        val depth = when (mode) {
            DisplayMode.Desktop3D -> dev.nargarnd.xrbuddy.media.depth.DepthPerf.tooSlow(dev.nargarnd.xrbuddy.media.depth.DepthEngine.Profile.Video)
            DisplayMode.Game3D -> dev.nargarnd.xrbuddy.media.depth.DepthPerf.tooSlow(dev.nargarnd.xrbuddy.media.depth.DepthEngine.Profile.Game)
            else -> null
        }
        if (depth != null) return depth
        return canvasUnavailable(canvas)
    }

    /**
     * Why the glasses can't go to [canvas] now; null when they can, or are there already. Glasses the
     * app switches itself need their USB control link: without it a switch would do nothing, and the
     * session would carry on in the old canvas (a "3D" desktop shown flat on a 1920-wide display).
     */
    fun canvasUnavailable(canvas: Canvas): UiText? {
        if (canvas in glasses.capabilities.value.canvases) {
            val why = glasses.controlUnavailable ?: wideNotShown(canvas) ?: return null
            return if (canvasShown(canvas, displays.display.value?.width, glasses.currentCanvas, glasses.wideCanvas)) null else why
        }
        if (glasses.currentCanvas == canvas) return null
        val name = glasses.state.value.marketName
        return when (canvas) {
            Canvas.Standard -> if (name.isEmpty()) UiText(R.string.session_buttons_2d) else UiText(R.string.session_buttons_2d_of, name)
            Canvas.UltraWide -> if (name.isEmpty()) UiText(R.string.session_buttons_wide) else UiText(R.string.session_buttons_wide_of, name)
            Canvas.Sbs3D -> if (name.isEmpty()) UiText(R.string.session_buttons_3d) else UiText(R.string.session_buttons_3d_of, name)
        }
    }

    /** Switches to [mode]; the canvas, 3D desktop and HUD follow (the session restarts as needed). */
    fun setDisplayMode(mode: DisplayMode) {
        // A pick of the mode ends a wait of Glasses Home's row to open XR Space after its own (#147).
        viaStandard?.cancel()
        if (mode == displayMode()) return
        unavailableReason(mode)?.let { log("${mode.label} not available: $it"); return }
        when (mode) {
            DisplayMode.Standard -> if (_settings.value.hud) setHud(false) else selectCanvas(Canvas.Standard)
            DisplayMode.Wide -> selectCanvas(Canvas.UltraWide)
            DisplayMode.Desktop3D -> setDesktopProfile(game = false)
            DisplayMode.Game3D -> setDesktopProfile(game = true)
            DisplayMode.Hud -> setHud(true)
        }
    }

    /**
     * 3D desktop with the video or the game depth profile. From another mode it turns the desktop on;
     * between the two profiles the session restarts so the renderer reopens with the other model.
     */
    private fun setDesktopProfile(game: Boolean) {
        val s = _settings.value
        if (!s.desktop3d) {
            updateSettings { it.copy(desktopGame = game) }
            setDesktop3D(true)
            return
        }
        if (s.desktopGame == game) return
        val ticket = newPick()
        switchingUntil = android.os.SystemClock.uptimeMillis() + SWITCH_GRACE_MS
        markRestarting()
        scope.launch {
            if (!rememberAppsForSwitch(ticket)) return@launch
            updateSettings { it.copy(desktopGame = game) }
            log(if (game) "3D desktop: game profile" else "3D desktop: video profile")
            restartSession()
        }
    }

    fun setDesktopStrength(strength: SbsSession.Strength) {
        updateSettings { it.copy(desktopStrength = strength) }
        if (desktop.displayId >= 0 && !_settings.value.hud) desktop.setLook(Desktop3D.Look.Stereo(strength, _settings.value.desktopGame))
    }

    /**
     * HUD mode on or off. It runs on the Standard canvas: turning it on from 3D SBS or UltraWide
     * switches the canvas (the re-plug restarts the session), otherwise the session is restarted
     * here. Turning it on turns the 3D desktop off; the two never run together.
     */
    fun setHud(on: Boolean) {
        val s = _settings.value
        if (s.hud == on) return
        val ticket = newPick()
        switchingUntil = android.os.SystemClock.uptimeMillis() + SWITCH_GRACE_MS
        markRestarting()
        scope.launch {
            if (!rememberAppsForSwitch(ticket)) return@launch
            val now = glasses.currentCanvas ?: s.canvas
            if (on) {
                if (s.desktop3d) log("3D desktop off (HUD mode replaces it)")
                updateSettings { it.copy(hud = true, desktop3d = false) }
                log("HUD mode on" + if (now != Canvas.Standard) "; switching the glasses to Standard" else "")
                if (now != Canvas.Standard) canvasTo(Canvas.Standard) else restartSession()
            } else {
                updateSettings { it.copy(hud = false) }
                log("HUD mode off")
                restartSession()
            }
        }
    }

    /**
     * 60 or 120 Hz on the Standard canvas. The Beast re-plugs the display for it (on the
     * POCO F8 Ultra with Android 17 the link drops 0.1 s after the command for about 1.1 s, with
     * head tracking on Anchor, Follow or Off alike), so the session restarts. The apps open on the
     * glasses are remembered first and reopened afterwards, as for a mode switch.
     */
    fun setRefresh120(on: Boolean) {
        if (on) refresh120Unavailable()?.let { log("120 Hz not available: $it"); return }
        if ((refreshTarget ?: _settings.value.refresh120) == on) return
        // A re-plug follows only where the command is sent: glasses that take it, on USB, in a
        // session on the Standard canvas (the one canvas with a 120 Hz variant). Otherwise the
        // choice is stored for later and nothing is remembered that no restart would pick up.
        val replug = _state.value is State.Active && (glasses.currentCanvas ?: _settings.value.canvas) == Canvas.Standard &&
            glasses.capabilities.value.refresh120 && glasses.usbPresent.value
        if (!replug) { refreshTarget = null; updateSettings { it.copy(refresh120 = on) }; return }
        val waiting = refreshTarget != null
        refreshTarget = on
        if (waiting) return // the job below has not sent anything yet and takes the newest choice
        val ticket = newPick()
        switchingUntil = android.os.SystemClock.uptimeMillis() + SWITCH_GRACE_MS
        markRestarting()
        scope.launch {
            // A mode picked meanwhile replaces this choice.
            if (!rememberAppsForSwitch(ticket)) { refreshTarget = null; return@launch }
            val target = refreshTarget ?: return@launch
            refreshTarget = null
            if (target == _settings.value.refresh120) { carryOver = emptyList(); switchingUntil = 0L; _restarting.value = false; return@launch }
            log("Refresh rate: ${if (target) 120 else 60} Hz; expect a display re-plug")
            updateSettings { it.copy(refresh120 = target) }
        }
    }

    /** The refresh rate asked for while [setRefresh120] is still listing the open apps; null otherwise. */
    private var refreshTarget: Boolean? = null

    /** HUD colour (ARGB), fill, glow and wide-stroke fill; each null keeps its value. Applied live while HUD mode runs. */
    fun setHudStyle(color: Int? = null, fill: Float? = null, glow: Float? = null, stroke: Float? = null) {
        updateSettings {
            it.copy(
                hudColor = color ?: it.hudColor,
                hudFill = (fill ?: it.hudFill).coerceIn(0f, 0.3f),
                hudGlow = (glow ?: it.hudGlow).coerceIn(0f, 1f),
                hudStroke = (stroke ?: it.hudStroke).coerceIn(0f, 1f),
            )
        }
        if (desktop.displayId >= 0 && _settings.value.hud) desktop.setLook(Desktop3D.Look.Hud(hudStyle()))
    }

    private fun hudStyle() = _settings.value.let { dev.nargarnd.xrbuddy.media.HudStyle(it.hudColor, it.hudFill, it.hudGlow, it.hudStroke, hudDebugPolarity) }

    /** Debug (DiagReceiver): show the HUD's polarity map instead of the HUD. Not persisted. */
    var hudDebugPolarity = false
        set(value) {
            field = value
            if (desktop.displayId >= 0 && _settings.value.hud) desktop.setLook(Desktop3D.Look.Hud(hudStyle()))
        }

    /**
     * The 3D SBS canvas a 3D desktop or 3D Game session left the glasses in when they were unplugged
     * ([stopSessionLocked]). Plugged in again with no session starting, they show the phone's mirrored
     * screen split in two: [leaveSbsWithoutSession] puts them on the 2D canvas from before the
     * desktop ([SbsLeft.Reverted]), and the next session switches them back to 3D SBS so the desktop
     * comes back ([sbsAfterUnplug]). Kept in the preferences: the app may restart in between.
     */
    enum class SbsLeft { Unplugged, Reverted }
    var sbsLeft: SbsLeft? = prefs.getString(KEY_SBS_LEFT, null)?.let { n -> SbsLeft.entries.firstOrNull { it.name == n } }
        private set
    private var leaveSbsJob: kotlinx.coroutines.Job? = null

    private fun setSbsLeft(v: SbsLeft?) {
        sbsLeft = v
        prefs.edit().apply { if (v == null) remove(KEY_SBS_LEFT) else putString(KEY_SBS_LEFT, v.name) }.apply()
    }

    /** The glasses display is back and no session starts by itself: see [sbsLeft]. */
    private fun leaveSbsWithoutSession() {
        if (sbsLeft != SbsLeft.Unplugged || leaveSbsJob?.isActive == true) return
        leaveSbsJob = scope.launch {
            // Checked again on every change until it is done (a session start that fails, glasses
            // unplugged again before their canvas was read); a session that runs cancels it.
            combine(_state, glasses.usbPresent, glasses.state) { s, usb, g -> ((s is State.Idle || s is State.Error) && usb) to Canvas.of(g.displayMode) }
                .distinctUntilChanged()
                // Known once the link has read it. With no session the link opens only on demand, and
                // asks for the USB permission if this build has none: needed to switch the canvas.
                // A refusal changes the state too: asking again on it would loop the dialog.
                .onEach { (free, canvas) -> if (free && canvas == null && !glasses.permissionDenied) glasses.connect() }
                .first { (free, canvas) -> free && canvas != null }
            if (glasses.currentCanvas != Canvas.Sbs3D) { setSbsLeft(null); return@launch } // moved by their buttons
            val back = _settings.value.desktopRevertCanvas.takeIf { it != Canvas.Sbs3D } ?: Canvas.Standard
            log("Glasses back without a session, still in the 3D desktop's 3D SBS canvas; canvas back to ${back.label} until a session starts")
            setSbsLeft(SbsLeft.Reverted)
            canvasTo(back)
        }
    }

    /** A session is active: bring back the 3D desktop [leaveSbsWithoutSession] set aside. */
    private fun sbsAfterUnplug(look: Desktop3D.Look?) {
        val left = sbsLeft ?: return
        leaveSbsJob?.cancel()
        setSbsLeft(null)
        val s = _settings.value
        if (left == SbsLeft.Reverted && s.desktop3d && look !is Desktop3D.Look.Stereo && glasses.currentCanvas != Canvas.Sbs3D) {
            log("${if (s.desktopGame) "3D Game" else "3D desktop"} back after the re-plug; switching the glasses to 3D SBS")
            canvasTo(Canvas.Sbs3D)
        }
    }

    /**
     * A mode change's canvas switch. While the other build holds the glasses ([SiblingBuild]) it is
     * not sent: the setting is kept for this build's next session.
     */
    private fun canvasTo(canvas: Canvas) {
        if (!holding && sibling.holds.value) log("Canvas ${canvas.label} kept for the next session: ${sibling.name} holds the glasses")
        else glasses.setCanvas(canvas)
    }

    /** Stops and starts the session on the same glasses display (a mode change that needs no re-plug). */
    private fun restartSession() {
        scope.launch {
            if (displays.display.value == null) return@launch
            restartNow()
        }
    }

    /**
     * Stops the session and starts it on the glasses display as it is after the stop. A display that
     * went away meanwhile (a re-plug under way) is waited for: the monitor reports a short absence
     * as no change at all, so nothing else would start the session again.
     */
    private suspend fun restartNow() {
        stopSession(keepDisplayConfig = true)
        val info = settledDisplay() ?: run { log("Session restart: the glasses display did not come back"); return }
        startSession(info)
    }

    /**
     * The glasses display once DisplayManager has it (the monitor keeps a removed one for a moment)
     * and no start or stop is under way; null when that takes longer than [RESTART_WAIT_MS].
     */
    private suspend fun settledDisplay(): GlassesDisplayMonitor.Info? = withTimeoutOrNull(RESTART_WAIT_MS) {
        fun present() = displays.display.value?.takeIf { displayManager.getDisplay(it.displayId)?.isValid == true }
        var d = present()
        while (d == null || _state.value is State.Starting || _state.value is State.Restoring) { delay(250); d = present() }
        d
    }

    /**
     * The desktop lost its renderer or surface. Restart it, but give up after repeated failures:
     * the 3D desktop or the HUD is turned off; the plain work display has nothing to fall back to,
     * so the session stops with the reason.
     */
    private fun onDesktopGone() = scope.launch {
        // The renderer also dies when the glasses display goes (re-plug, unplug); stopping the
        // session is handled by the display collector then, and restarting here would race it.
        // The monitor confirms a removal after a short delay, so look again once that has passed.
        if (switching) return@launch
        val before = _state.value as? State.Active ?: return@launch
        delay(2_000)
        val s = _state.value as? State.Active ?: return@launch
        if (s != before || displays.display.value?.displayId != s.displayId) return@launch
        val now = android.os.SystemClock.uptimeMillis()
        val what = sessionLook?.let(::lookName) ?: "glasses picture"
        desktopFailures.addLast(now)
        while (desktopFailures.isNotEmpty() && now - desktopFailures.first() > 60_000) desktopFailures.removeFirst()
        if (desktopFailures.size > 2) {
            desktopFailures.clear()
            val settings = _settings.value
            val look = sessionLook
            when {
                look is Desktop3D.Look.Stereo && settings.desktop3d -> { log("$what keeps failing; turning it off"); setDesktop3D(false) }
                look is Desktop3D.Look.Hud && settings.hud -> { log("$what keeps failing; turning it off"); setHud(false) }
                else -> {
                    // Nothing to turn off (the plain work display): setDesktop3D(false) did nothing
                    // here, and the session restarted again and again.
                    restartGuard.trip(UiText(R.string.loop_picture_lost, lookText(look), RestartGuard.TRY_AGAIN))
                    stopForLoop()
                }
            }
        } else {
            log("$what lost its renderer; restarting the session")
            if (mayRestart(RestartGuard.Cause.Renderer)) restartSession()
        }
    }

    /**
     * Counts a restart the session does by itself ([RestartGuard]). False when that trips the guard:
     * the session is then stopped with the reason, and the caller must not restart it.
     */
    private suspend fun mayRestart(cause: RestartGuard.Cause): Boolean {
        val now = android.os.SystemClock.uptimeMillis()
        val excused = restartGuard.excused(cause, now)
        if (restartGuard.allow(cause, now)) {
            if (!excused) log("Session restart counted: ${cause.label} (${restartGuard.count(now)} of ${RestartGuard.LIMIT} in ${RestartGuard.WINDOW_MS / 1000} s)")
            return true
        }
        stopForLoop()
        return false
    }

    /**
     * The guard tripped: the session stops, the display configuration is put back, and the session
     * shows why (state Error). Nothing starts it by itself until [clearRestartGuard].
     */
    private suspend fun stopForLoop() = withContext(NonCancellable) {
        val why = restartGuard.tripped ?: return@withContext
        val counted = restartGuard.counts(android.os.SystemClock.uptimeMillis())
        log("Session restart loop: ${if (counted.isEmpty()) why else RestartGuard.describe(counted)}; the session stops " +
            "and does not start by itself until the glasses are unplugged for 5 s or Start or Connect is tapped")
        stopSession()
        returning = false
        glasses.closeImu()
        closeKeptSpace("the session keeps restarting")
        _restarting.value = false
        _state.value = State.Error(why)
    }

    /**
     * True while the guard keeps the session stopped: no start by itself. An Idle session shows the
     * reason again (an unplug that came back too soon, a display event after the stop).
     */
    private fun loopStopped(): Boolean {
        val why = restartGuard.tripped ?: return false
        logOnce("Not starting by itself: the session was stopped because it kept restarting")
        if (_state.value is State.Idle) _state.value = State.Error(why)
        return true
    }

    /** The glasses were unplugged, or the user tapped Start or Connect ([why]): restarts count from zero. */
    private fun clearRestartGuard(why: String) {
        viture.forgetModeTries()
        val was = restartGuard.tripped
        restartGuard.reset()
        if (was == null) return
        log("Restart guard cleared: $why")
        if ((_state.value as? State.Error)?.message == was) _state.value = State.Idle
    }

    /** Diag `loop` and the device report: the guard, and the display modes this phone did not show. */
    fun loopDiag(): String =
        "${restartGuard.summary(android.os.SystemClock.uptimeMillis())}; mode tries: ${viture.modeTriesDiag()}; " +
            "modes not shown on this phone${if (unshownModesTest != null) " (simulated)" else ""}: ${unshownModes.summary()}" +
            (if (wideGivenUp.isEmpty()) "" else "; given up: ${wideGivenUp.joinToString { it.userLabel }}")

    /** Diag `loop:restart`: one restart counted as the session's own, then done as it does them. */
    fun diagRestart() = scope.launch {
        if (_state.value !is State.Active) { log("diag loop:restart: no session"); return@launch }
        if (mayRestart(RestartGuard.Cause.Diag)) restartNow()
    }

    /** Diag `loop:reset`, as an unplug. */
    fun diagClearLoop() = clearRestartGuard("diag loop:reset")

    /**
     * The display modes this phone did not show are tried again: a start by hand ([requestStart]),
     * Connect, diag `loop:forget`.
     */
    fun forgetUnshownModes() {
        val gaveUp = wideGivenUp.isNotEmpty()
        wideGivenUp.clear()
        if (unshownModes.forget() || gaveUp) log("Display modes not shown before are tried again")
        glasses.setPrefer120Hz(prefer120())
    }

    /** The display modes counted as not shown since the glasses were plugged in ([UnshownModes]: one per plug-in). */
    private val unshownCounted: MutableSet<Int> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** The 3840-wide canvases of which this phone showed no mode since the plug-in, or the last start by hand (#199). */
    private val wideGivenUp: MutableSet<Canvas> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Why [canvas], 3840 wide, is greyed out: this phone did not show it. Null when it may be tried. */
    fun wideNotShown(canvas: Canvas): UiText? {
        if (canvas.wideCodes.isEmpty()) return null
        val model = glasses.state.value.marketName
        val remembered = model.isNotEmpty() && canvas.wideCodes.all { unshownModes.isNotShown(model, it) }
        return if (remembered || canvas in wideGivenUp) UnshownModes.wideReason(canvas.userLabel) else null
    }

    /** The sizes and rates the glasses display offers, for the log of a mode not shown. */
    private fun offeredModes(): String = displays.display.value?.displayId?.let { displayManager.getDisplay(it) }?.supportedModes
        ?.joinToString { "${it.physicalWidth}x${it.physicalHeight}@${"%.0f".us(it.refreshRate)}" } ?: "no display"

    /** The session is not to go on in [canvas], which did not come. */
    private fun takeBack(canvas: Canvas) {
        // Before the switch to Standard restarts the session: it must not start as a 3D desktop.
        if (canvas == Canvas.Sbs3D && _settings.value.desktop3d) updateSettings { it.copy(desktop3d = false) }
        scope.launch { if (carryOverCanvas == canvas) carryOverCanvas = Canvas.Standard }
    }

    /** The glasses are asked for another mode in place of a 3840-wide one: its re-plug is part of the switch. */
    private fun wideStepAhead() {
        restartGuard.excuse(android.os.SystemClock.uptimeMillis())
        switchingUntil = android.os.SystemClock.uptimeMillis() + SWITCH_GRACE_MS
    }

    /**
     * Diag `loop:unshown:<1200|both|gone|off>` (debug builds): this phone acts as if it did not show
     * the 3840x1200 modes, or no 3840-wide mode; `gone`: 3840x1200 brings no display back at all.
     */
    fun simulateUnshown(what: String): Boolean {
        val lines1200 = listOf(Canvas.UltraWide, Canvas.Sbs3D).map { it.wideCodes.first() }
        val all = listOf(Canvas.UltraWide, Canvas.Sbs3D).flatMap { it.wideCodes }
        val other = dev.nargarnd.xrbuddy.glasses.GlassesController.Shown(1920, 60f, 1200)
        val modes = when (what) {
            "1200" -> lines1200.associateWith { other }
            "both" -> all.associateWith { other }
            "gone" -> lines1200.associateWith { null }
            "off" -> emptyMap()
            else -> return false
        }
        val prefs = context.getSharedPreferences("unshown_modes_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        unshownModesTest = if (modes.isEmpty()) null else UnshownModes(prefs, android.os.Build.FINGERPRINT)
        viture.simulatedUnshown = modes
        wideGivenUp.clear()
        unshownCounted.clear()
        viture.forgetModeTries()
        return true
    }

    /**
     * Whether the glasses display offers a mode [width] wide at about [hz] (Display.getSupportedModes):
     * then the phone can drive it, and a display at another rate is not the phone's limit.
     */
    private fun offersRate(width: Int, hz: Int): Boolean {
        if (hz <= 0) return false
        val id = displays.display.value?.displayId ?: return false
        val modes = displayManager.getDisplay(id)?.supportedModes ?: return false
        return modes.any { it.physicalWidth == width && kotlin.math.abs(it.refreshRate - hz) < 10f }
    }

    /**
     * Why 120 Hz is greyed out: this phone did not show these glasses at 120 Hz ([UnshownModes]).
     * Null when it is not, or no glasses are connected.
     */
    fun refresh120Unavailable(): UiText? {
        val model = glasses.state.value.marketName.ifEmpty { return null }
        return unshownModes.reason(model, Canvas.Standard.code(true))
    }

    /** The refresh rate the glasses are asked for: the setting, unless this phone does not show 120 Hz. */
    private fun prefer120() = _settings.value.refresh120 && refresh120Unavailable() == null

    /**
     * A USB attach of the glasses does not bring the main screen to the front ([dev.nargarnd.xrbuddy.ui.UsbAttachActivity]):
     * a session runs, starts, stops or restarts. Some phones enumerate the USB link again at each
     * display re-plug. After the guard stopped the session (state Error) the main screen opens, with why.
     */
    fun quietUsbAttach(): Boolean {
        val s = _state.value
        return s is State.Active || s is State.Starting || s is State.Restoring || (_restarting.value && s !is State.Error)
    }

    /** Any thread: the glasses worker changes settings too ([takeBack]). [transform] only computes the new ones. */
    fun updateSettings(transform: (Settings) -> Settings) {
        settingsStore.update(transform)
        applyLinkPolicy()
        viture.setSdkLogLevel(_settings.value.sdkLogLevel)
        glasses.setPrefer120Hz(prefer120())
        camera.setSmooth(_settings.value.cameraSmooth)
    }

    /** Translates [Settings.linkPolicy] plus the session state into the controller's idle release. */
    private fun applyLinkPolicy() {
        val s = _state.value
        glasses.releaseWhenIdle = when (_settings.value.linkPolicy) {
            LinkPolicy.OnDemand -> true
            LinkPolicy.Always -> false
            LinkPolicy.DuringSession -> s !is State.Active && s !is State.Starting && !protectsWithoutSession()
        }
    }

    fun start() {
        lock.onLocked = { focusGlassesDisplay() }
        viture.setSdkLogLevel(_settings.value.sdkLogLevel)
        applyLinkPolicy()
        scope.launch { _state.collect { applyLinkPolicy() } }
        // The wear sensor with no session (#235). Only once the shell can grant the USB permission: no dialog
        // comes up for it, nor for a user who refused it.
        scope.launch {
            withContext(Dispatchers.IO) { mayHoldIdleLink } // asks the package manager
            combine(_state.map { it is State.Idle || it is State.Error }.distinctUntilChanged(), combine(displays.display, glasses.capabilities, idleLinkAsked) { _, _, _ -> }, shell.state, _settings) { idle, _, sh, s ->
                idle && sh is ShellClient.State.Ready && protectsWithoutSession(s)
            }.distinctUntilChanged().collectLatest { wanted ->
                applyLinkPolicy()
                if (!wanted) return@collectLatest
                repeat(SENSOR_LINK_TRIES) {
                    delay(SENSOR_LINK_MS)
                    applyLinkPolicy()
                    val phase = glasses.state.value.phase
                    if (phase == GlassesController.Phase.Connected || glasses.permissionPending || glasses.permissionDenied) return@collectLatest
                    if (phase == GlassesController.Phase.Disconnected || phase == GlassesController.Phase.Error) glasses.connect()
                }
            }
        }
        audio.start(
            inSession = _state.map { it is State.Active || it is State.Starting }.stateIn(scope, SharingStarted.Eagerly, false),
            enabled = _settings.map { it.displayAudio }.stateIn(scope, SharingStarted.Eagerly, _settings.value.displayAudio),
            shellReady = shell.state.map { it is ShellClient.State.Ready }.stateIn(scope, SharingStarted.Eagerly, false),
        )
        glasses.setPrefer120Hz(prefer120())
        glasses.preferredDisplayMode = _settings.value.canvas.code(prefer120())
        glasses.onPreferredDisplayModeChanged = { mode -> Canvas.of(mode)?.let { c -> updateSettings { it.copy(canvas = c) } } }
        // A display mode this phone did not show (#193): after UnshownModes.PLUGS plug-ins, 120 Hz is
        // greyed out with why, and the glasses are asked for 60 Hz. Each line is in the user's log.
        viture.onModeNotShown = { model, mode, shown ->
            val name = Viture.nativeDisplayModeName(mode)
            val offered = offersRate(shown.width, Viture.nativeDisplayRefresh(mode))
            when {
                // The phone can drive it: the miss was the glasses' (a stale switch), not the phone's.
                unshownModes.wasShown(model, mode) -> log("Display mode $name not shown now (the display is $shown); this phone showed it before, so it is not remembered")
                offered -> log("Display mode $name not shown now (the display is $shown); the display offers that rate, so it is not remembered")
                mode in unshownCounted -> log("Display mode $name not shown now (the display is $shown); already counted for this plug-in")
                else -> {
                    unshownCounted.add(mode)
                    val greyed = unshownModes.notShown(model, mode, shown.hz)
                    log("Display mode $name not shown by this phone (the display is $shown)" +
                        if (greyed) "; 120 Hz is greyed out for $model on this phone" else "")
                    if (greyed) scope.launch { glasses.setPrefer120Hz(prefer120()) }
                }
            }
        }
        viture.onModeShown = { model, mode -> unshownModes.shown(model, mode) }
        // A 3840-wide mode this phone did not show (#199): 3840x1080 follows 3840x1200, then Standard.
        viture.modeKnown = { model, mode -> unshownModes.wasShown(model, mode) }
        viture.modeBlocked = { model, mode -> unshownModes.isNotShown(model, mode) }
        viture.onWideNotShown = { model, mode, shown ->
            wideStepAhead()
            val name = Viture.nativeDisplayModeName(mode)
            val remembered = !unshownModes.wasShown(model, mode) && unshownCounted.add(mode) && unshownModes.notShown(model, mode, shown?.hz ?: 0f)
            log("Display mode $name not shown by this phone (the display is ${shown ?: "gone"}; it offers ${offeredModes()})" +
                if (remembered) "; remembered for $model on this phone" else "")
        }
        viture.onWideGivenUp = { canvas ->
            wideStepAhead()
            wideGivenUp.add(canvas)
            log("${canvas.userLabel} is greyed out: ${UnshownModes.wideReason(canvas.userLabel)}")
            takeBack(canvas)
        }
        (glasses as? GlassesSelector)?.xreal?.onCanvasFailed = { canvas, notShown ->
            // A switch that did not reach the glasses says nothing about the phone: it stays open to try.
            if (notShown) viture.onWideGivenUp?.invoke(canvas) else { wideStepAhead(); takeBack(canvas) }
        }
        // The glasses' model is known once their link opens: the rate asked of them follows what this phone shows.
        scope.launch { glasses.state.map { it.marketName }.distinctUntilChanged().collect { glasses.setPrefer120Hz(prefer120()) } }
        (glasses as? GlassesSelector)?.onModeAsked = { restartGuard.excuse(android.os.SystemClock.uptimeMillis()) }
        viture.onProbeResult = { code, accepted ->
            _probedModes.value = (_probedModes.value + (code to accepted)).also(::saveProbedModes)
        }
        calls.start()
        protection.start()
        // Incoming call while a session is active: card on the glasses; volume keys answer/reject.
        scope.launch {
            calls.state.collectLatest { c ->
                if (c.phase == CallMonitor.Phase.Ringing && _state.value is State.Active) showCallCard() else hideCallCard()
            }
        }
        // Glasses taken off (wear sensor, if the firmware reports it): unlock the phone.
        scope.launch {
            var last = -1
            glasses.state.collectLatest { g ->
                if (last == 1 && g.wearStatus == 0 && lock.locked.value) lock.unlock("glasses taken off")
                last = g.wearStatus
            }
        }
        // The glasses report another canvas: tell a camera that is on whether it now draws one view
        // or two eyes. The display event that follows restarts the session; should none come
        // (UltraWide and 3D SBS have the same size), restart a session the switch left behind.
        scope.launch {
            glasses.state.map { it.displayMode }.distinctUntilChanged().collectLatest {
                camera.setStereo(stereoCanvas())
                delay(CANVAS_SETTLE_MS)
                withContext(NonCancellable) { restartIfLookStale() }
            }
        }
        // Low battery: never leave the panel off.
        context.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, 100)
                val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                if (scale > 0 && level * 100 / scale <= 10 && lock.locked.value) lock.unlock("battery low")
            }
        }, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        // Fail-safe lock: if the shell service goes away while the panel is off, drop the lock. The
        // power call will fail (it is sent again once the service is back), but the touch blocker goes
        // and the log says why.
        scope.launch {
            shell.state.collectLatest { s ->
                if (s !is ShellClient.State.Ready && lock.locked.value) lock.unlock("shell service lost")
            }
        }
        scope.launch {
            // A start or stop here is not cut short by the next display event: collectLatest waits for
            // the cancelled block, so the next event (the display back after a re-plug) sees its result.
            displays.display.collectLatest { info ->
                // Judge the session as a start or stop under way leaves it: an event that arrived in
                // the middle of one matched no case below and was lost.
                if (info != null) lastDisplayId = info.displayId
                sessionMutex.withLock { }
                val current = _state.value
                if (info == null && (current is State.Active || current is State.Starting)) {
                    log("Glasses display removed while session active; restoring")
                    stopSession()
                    // With the glasses still on USB the display is expected back, and the session with it.
                    if (glasses.usbPresent.value) mayRestart(RestartGuard.Cause.Removed)
                } else if (info == null && current is State.Error) {
                    // Nothing to recover from any more; a replug gets a clean auto-start. A start that
                    // failed late may have left Glasses Home or the service behind: take it all down.
                    stopSession()
                    loopStopped() // still says why the guard stopped it
                } else if (info != null && (current is State.Idle || current is State.Error)) {
                    if (loopStopped()) Unit
                    else if (SessionReturn.starts(_settings.value.autoStart, returning) && mayAutoStart()) withContext(NonCancellable) {
                        // A start that failed is tried again on each display event: count it.
                        if (current !is State.Error || mayRestart(RestartGuard.Cause.StartFailed)) startSession(info)
                    }
                    else leaveSbsWithoutSession()
                } else if (info != null && current is State.Active && current.displayId != info.displayId) {
                    // Samsung (One UI) replaces the display between two 3840-wide canvases (Wide -> 3D)
                    // without ever reporting it gone: the session would stay on a display that no
                    // longer exists. Same as a re-plug: start again on the new one, keeping the display
                    // configuration when it is the same glasses (DisplayConfig.apply checks).
                    log("Glasses display replaced ${current.displayId} -> ${info.displayId}; restarting the session")
                    if (!sameMode(info) || mayRestart(RestartGuard.Cause.Replaced)) {
                        stopSession(keepDisplayConfig = true) // apply() restores first if it isn't the same glasses
                        withContext(NonCancellable) { startSession(info) }
                    }
                } else if (info != null && current is State.Active && current.displayId == info.displayId && sessionPlug != info.plug) {
                    // A re-plug shorter than the monitor's confirmation: the display is back under the
                    // same id and was never gone for us, but the renderer overlay and the cursor went
                    // with the old one (HyperOS then mirrors the phone). On Android 17 every canvas
                    // or refresh change on the Beast is such a re-plug, about 1.1 s long.
                    log("Glasses display ${info.displayId} was re-plugged (${info.width}x${info.height} @${"%.0f".us(info.refreshRate)} Hz); restarting the session")
                    if (!sameMode(info) || mayRestart(RestartGuard.Cause.Replugged)) {
                        stopSession(keepDisplayConfig = true)
                        withContext(NonCancellable) { startSession(info) }
                    }
                } else if (info != null && current is State.Active && current.displayId == info.displayId &&
                    sessionSize != null && sessionSize != info.width to info.height
                ) {
                    // A canvas switch usually re-plugs the display, but sometimes it only resizes it in
                    // place. The session must still restart: Android moved Glasses Home off the display
                    // (leaving HyperOS to mirror the phone) and the 3D desktop depends on the new size.
                    log("Glasses display resized ${sessionSize?.let { "${it.first}x${it.second}" }} -> ${info.width}x${info.height}; restarting the session")
                    // Another size is another mode (the glasses' own 2D/3D button, too): not counted.
                    stopSession(keepDisplayConfig = true)
                    withContext(NonCancellable) { startSession(info) }
                }
                if (info == null && lastDisplayId >= 0 && glasses.usbPresent.value && PhoneProfile.reenablesDisplay) reenableDisplay(lastDisplayId)
            }
        }
        // The foreground service outlives the session while the glasses stay on USB: a display
        // re-plug (mode switch, DP retrain) otherwise leaves the process cached, and Android 16
        // defers display events to cached processes, so the display never "comes back" for us.
        scope.launch {
            combine(_state, displays.display, glasses.usbPresent) { s, d, usb -> Triple(s, d, usb) }.collectLatest { (s, d, usb) ->
                if (s is State.Idle && d == null && !usb) {
                    delay(2_000)
                    context.stopService(Intent(context, SessionService::class.java))
                }
            }
        }
        // Glasses unplugged: this build no longer holds them. A re-plug keeps VITURE glasses on USB;
        // display-only glasses are never "on USB", so their display must stay away for a while.
        scope.launch {
            combine(displays.display, glasses.usbPresent) { d, usb -> d == null && !usb }.collectLatest { gone ->
                if (gone) {
                    delay(UNPLUG_MS)
                    holding = false
                    returning = false
                    // A session that stopped for a re-plug kept the space for the display's return.
                    closeKeptSpace("the glasses were unplugged")
                    clearRestartGuard("the glasses were unplugged")
                    unshownCounted.clear()
                    wideGivenUp.clear()
                }
            }
        }
        sibling.onOtherHolds = ::closeLinkForSibling
        refreshSibling()
        // The volume-key filter is what unlocks a dark phone. Android marks it "crashed" whenever
        // the process dies (every update), sometimes with the master switch off; a listed but
        // unbound service is repaired through the shell when the session starts, and before a lock.
        scope.launch {
            combine(_state, shell.state, KeyAccessibilityService.connected) { s, sh, c -> Triple(s, sh, c) }.collectLatest { (s, sh, c) ->
                if (s is State.Active && sh is ShellClient.State.Ready && !c) {
                    delay(3_000) // a healthy service binds within a second of process start
                    if (!KeyAccessibilityService.connected.value) repairKeyService()
                }
            }
        }
        // Glasses plugged in before Shizuku was running (first run: the guided setup starts it): the
        // auto-start failed then; try once more each time Shizuku becomes ready.
        //
        // The shell service's process can also die under a session and be bound again (ShellClient).
        // What the session got from the old service is gone with it (the work display belongs to that
        // process), so an active session starts again on the new one. The rules: [ShellReady].
        scope.launch {
            var before = ShellReady.Before.Start
            var lastService: android.os.IBinder? = null
            shell.state.filter { it !is ShellClient.State.Binding }.collect { now ->
                val was = before
                before = when (now) {
                    is ShellClient.State.Ready -> ShellReady.Before.Ready
                    is ShellClient.State.Failed -> ShellReady.Before.Failed
                    else -> ShellReady.Before.NoShizuku
                }
                if (now !is ShellClient.State.Ready) return@collect
                val service = now.service.asBinder()
                val same = service === lastService
                lastService = service
                if (was == ShellReady.Before.Ready && same) return@collect
                // A start or stop under way may have the old service: judge the session as it leaves it.
                sessionMutex.withLock { }
                val info = displays.display.value ?: return@collect
                val session = when (_state.value) {
                    is State.Active -> ShellReady.Session.Active
                    is State.Idle -> ShellReady.Session.Idle
                    is State.Error -> ShellReady.Session.Error
                    else -> ShellReady.Session.Other
                }
                val action = ShellReady.action(was, same, sessionShell === service, session)
                log("Shell service ready: ${action.name.lowercase()} (before: ${was.name.lowercase()}, session: ${session.name.lowercase()})")
                when (action) {
                    ShellReady.Action.Restart -> {
                        log("The shell service was started again; restarting the session")
                        if (mayRestart(RestartGuard.Cause.Shell)) restartNow()
                    }
                    ShellReady.Action.AutoStart -> if (!loopStopped() && SessionReturn.starts(_settings.value.autoStart, returning) && mayAutoStart()) {
                        log(if (was == ShellReady.Before.Ready || was == ShellReady.Before.Failed) "The shell service is back; starting the session"
                            else "Shizuku ready with the glasses already plugged in; starting the session")
                        startSession(info)
                    }
                    ShellReady.Action.Nothing -> Unit
                }
            }
        }
        // Crash / reboot recovery: a leftover journal is restored as soon as shell is available.
        scope.launch {
            combine(shell.state, displays.display) { s, d -> s to d }.collectLatest { (s, d) ->
                if (s is ShellClient.State.Ready && displayConfig.journal != null &&
                    _state.value is State.Idle && d == null
                ) {
                    log("Found stale display journal; restoring")
                    withContext(Dispatchers.IO) { shell.call("Stale display journal not restored") { displayConfig.restore(it) } }
                }
            }
        }
        // XR Space's picture-in-picture journal: apps a process that died left blocked get their
        // value back when a shell service is ready and the space has no window.
        scope.launch {
            shell.state.filter { it is ShellClient.State.Ready }.collect { now ->
                val service = (now as ShellClient.State.Ready).service
                sessionMutex.withLock {
                    // The phone's screen rate: held for an activity host open now, else put back if a
                    // closed space (or a process of either build that died) left it held.
                    if ((_state.value as? State.Active)?.space?.host == XrSpace.Host.Activity) holdPeakRefresh()
                    else if (withContext(Dispatchers.IO) { runCatching { peakRefresh.check(service) }.getOrDefault(false) }) {
                        withContext(Dispatchers.IO) { runCatching { peakRefresh.release(service) }.onFailure { log("XR Space: the phone's screen rate not put back ($it)") } }
                    }
                    if (space.windows.count > 0 || space.windows.pip.journaled().isEmpty()) return@withLock
                    withContext(Dispatchers.IO) { runCatching { space.windows.pip.restoreAll(service) }.onFailure { log("XR Space: picture-in-picture journal not restored ($it)") } }
                }
            }
        }
    }

    private var lastDisplayId = -1

    /**
     * Whether apps may be launched on the glasses display itself. Android 17 lets an external display
     * host apps only on phones that support desktop mode; elsewhere it mirrors the phone (HyperOS 4
     * forces `mirror_built_in_display` on) and refuses launches there. Settings › Advanced › Glasses picture
     * ([PicturePath]) can choose the work display everywhere. Diag `workdisplay:on|off|auto`.
     */
    fun glassesHostApps(): Boolean = forceWorkDisplay?.not() ?: _settings.value.picturePath.hostsApps(
        android.os.Build.VERSION.SDK_INT,
        android.provider.Settings.Secure.getInt(context.contentResolver, "mirror_built_in_display", 0),
        refused = homeRefusedHere(),
    )

    /**
     * Settings › Advanced › Glasses picture. Between the work display and its mirror the change is live; between
     * apps on the glasses display and the work display the session restarts, its apps reopened.
     */
    fun setPicturePath(path: PicturePath) {
        updateSettings { it.copy(picturePath = path) }
        desktop.wantMirror(path.mirrors)
        if (_state.value !is State.Active) return
        scope.launch {
            // Quick taps run one after another: each compares with the session the last one left.
            pictureSwitch.withLock { applyPicturePath(path) }
        }
    }

    /** [glassesHostApps] when the running session started. */
    @Volatile private var sessionHostApps = false

    /** Serialises [setPicturePath]'s restarts. */
    private val pictureSwitch = Mutex()

    private suspend fun applyPicturePath(path: PicturePath) {
        if (_settings.value.picturePath != path) return // a later tap superseded this one
        if (_state.value !is State.Active) return
        if (glassesHostApps() != sessionHostApps) {
            log("Glasses picture: ${path.key}; restarting the session")
            switchingUntil = android.os.SystemClock.uptimeMillis() + SWITCH_GRACE_MS
            markRestarting()
            rememberAppsForSwitch(pick) // not a mode pick: one in flight keeps its place
            restartNow()
        } else {
            log("Glasses picture: ${path.key}; mirror ${desktop.setMirror(path.mirrors)}")
        }
    }

    /** For the diag log and the device report: the glasses picture as it is now. */
    fun pictureDiag(): String =
        "path=${_settings.value.picturePath.key} hostApps=${glassesHostApps()} forced=$forceWorkDisplay mirror=${desktop.mirrorState} " +
            "homeRefused=${_homeRefusal.value?.let { "${it.where}${if (homeRefusedHere(it)) "" else " (another Android build)"}" } ?: "no"} inUse=${pictureInUse()}"

    /** Debug override: true = always the virtual work display, false = never, null = automatic. */
    @Volatile var forceWorkDisplay: Boolean? = null

    /** The step of the start that opens the renderer for [look]. */
    private fun startingStep(look: Desktop3D.Look): UiText = UiText(when (look) {
        is Desktop3D.Look.Hud -> R.string.session_step_hud
        Desktop3D.Look.Plain -> R.string.session_step_work
        is Desktop3D.Look.Stereo -> if (look.game) R.string.session_step_game else R.string.session_step_3d
    })

    private fun lookName(look: Desktop3D.Look) = when (look) {
        is Desktop3D.Look.Hud -> "HUD"
        Desktop3D.Look.Plain -> "work display"
        is Desktop3D.Look.Stereo -> if (look.game) "3D Game" else "3D desktop"
    }

    /** [lookName] for the user; null is no look: the glasses' own picture. */
    private fun lookText(look: Desktop3D.Look?): UiText = when {
        look == null -> UiText(R.string.loop_look_picture)
        look is Desktop3D.Look.Plain -> UiText(R.string.loop_look_work)
        look is Desktop3D.Look.Stereo && !look.game -> UiText(R.string.loop_look_3d)
        else -> UiText.plain(lookName(look))
    }

    /**
     * How a session on [info] is drawn under the current settings; null = apps on the glasses display.
     * 3D desktop: apps go to a virtual display rendered in stereo; needs the 3D SBS canvas.
     * HUD mode: the same, in the Standard canvas through the HUD shader. The two never both run.
     * Android 17+: the glasses display can't host apps, so every session runs on a virtual display
     * of the glasses' size shown by an overlay window (Desktop3D.Look.Plain).
     */
    private fun lookFor(info: GlassesDisplayMonitor.Info, hostApps: Boolean = glassesHostApps()): Desktop3D.Look? = when {
        _settings.value.desktop3d && info.width >= 3840 -> Desktop3D.Look.Stereo(_settings.value.desktopStrength, _settings.value.desktopGame)
        _settings.value.hud && info.width < 3840 -> Desktop3D.Look.Hud(hudStyle())
        !hostApps -> Desktop3D.Look.Plain
        else -> null
    }

    /** What [lookFor] chose when the running session started (kept even if it then failed to start). */
    private var sessionLook: Desktop3D.Look? = null

    /**
     * A canvas switch restarts the session through the display: it is re-plugged, replaced or
     * resized, and the display collector acts on each. This is the fallback for a platform that
     * sends no display event at all for a switch between UltraWide and 3D SBS (both 3840x1200):
     * the session would keep the look it had. Called a moment after the glasses report another
     * canvas: when the session still runs, on the same display, with a look that is no longer the
     * one to use, it is restarted here.
     */
    private suspend fun restartIfLookStale() {
        // Judge a settled session on a display that is there: a start or stop under way decides with
        // the settings it finds, and a display that is going usually restarts the session itself.
        val info = settledDisplay() ?: return
        val s = _state.value as? State.Active ?: return
        if (info.displayId != s.displayId) return
        val wanted = lookFor(info)
        if (wanted?.let(::lookName) == sessionLook?.let(::lookName)) return
        log("Glasses canvas changed without a display event; restarting the session for the ${wanted?.let(::lookName) ?: "glasses display"}")
        if (mayRestart(RestartGuard.Cause.CanvasChanged)) restartNow()
    }

    /**
     * Where the SBS player opens. The work display when the glasses display can't host apps (Android
     * 17: in every mode, the HUD's and the 3D desktop's virtual display included); otherwise the
     * glasses display, where the player sits above the renderer of the 3D desktop or the HUD.
     */
    fun appsDisplayId(s: State.Active): Int = if (s.plainWork || !glassesHostApps()) s.workDisplayId else s.displayId
    /** Set by the app: relaunches the SBS player on a display so it is in front of Glasses Home again. */
    var bringPlayerToFront: ((displayId: Int) -> Unit)? = null

    /** Size of the glasses display when the current session started; null when no session runs. */
    private var sessionSize: Pair<Int, Int>? = null
    /** Refresh rate of the glasses display when the current session started. */
    private var sessionHz = 0f

    /**
     * Whether [info] shows the mode the session started in (size and refresh rate): a re-plug into
     * the same mode is what a loop does (#193). A re-plug into another mode is a mode change, by the
     * app or the glasses' own buttons, and is not counted ([RestartGuard]).
     */
    private fun sameMode(info: GlassesDisplayMonitor.Info): Boolean =
        sessionSize == info.width to info.height && kotlin.math.abs(sessionHz - info.refreshRate) < 5f

    /** [GlassesDisplayMonitor.Info.plug] of the glasses display the current session started on. */
    private var sessionPlug = 0
    private val powerManager = context.getSystemService(android.os.PowerManager::class.java)
    private var keyServiceRepairs = 0

    /** Re-enables the accessibility key filter when it is enabled but not bound, or was dropped by a force-stop. */
    private suspend fun repairKeyService() {
        if (!KeyAccessibilityService.needsRepair(context)) return
        if (keyServiceRepairs >= 3) return
        val service = shell.service ?: return
        keyServiceRepairs++
        val why = if (KeyAccessibilityService.isListed(context)) "enabled but not running" else "removed by a force-stop"
        log("Volume-key service $why; re-enabling it through the shell (try $keyServiceRepairs)")
        withContext(Dispatchers.IO) {
            KeyAccessibilityService.repairCommands(context).forEach { cmd -> runCatching { service.exec(cmd) } }
        }
    }

    /** Lock mode without the key filter means a dark phone that only three fingers can wake. */
    /**
     * Camera peek, on the physical glasses display (over the 3D desktop / HUD too): the next step
     * of off, small window, full view.
     */
    fun stepCamera() {
        val id = (_state.value as? State.Active)?.displayId ?: run { log("Camera: no session"); return }
        camera.advance(id, stereoCanvas())
    }

    /** Camera peek in [size], turning it on if it is off. */
    fun showCamera(size: PeekLayout.Size) {
        val id = (_state.value as? State.Active)?.displayId ?: run { log("Camera: no session"); return }
        camera.start(id, stereoCanvas(), size)
    }

    /** The glasses show two eyes side by side: overlays on the physical display draw once per eye. */
    private fun stereoCanvas() = (glasses.currentCanvas ?: _settings.value.canvas) == Canvas.Sbs3D

    /** Whether the unlock was explained once ([dev.nargarnd.xrbuddy.tour.TourStore]). */
    var lockExplained: () -> Boolean = { true }
    private val _lockExplain = MutableStateFlow(false)
    /** The trackpad explains the unlock before the first lock (#122): its dialog shows while this is set. */
    val lockExplain: StateFlow<Boolean> = _lockExplain

    /**
     * Lock the phone. The first time, the trackpad explains the unlock first and locks when that is
     * closed ([lockExplainDone]): it opens for that unless the request came from it ([onTrackpad]).
     */
    fun lockRequested(onTrackpad: Boolean = false) {
        if (_state.value !is State.Active) return
        if (!lockExplained()) {
            log("Lock: the unlock is explained first")
            _lockExplain.value = true
            if (!onTrackpad) openTrackpad()
            return
        }
        if (KeyAccessibilityService.needsRepair(context)) {
            scope.launch { repairKeyService(); delay(1_500); lock.lock() }
        } else {
            lock.lock()
        }
    }

    /** The unlock explanation was closed with "Got it": the phone locks. */
    fun lockExplainDone() {
        _lockExplain.value = false
        lockRequested(onTrackpad = true)
    }

    /** The trackpad left the front with the explanation open: no lock. */
    fun lockExplainCancel() {
        if (_lockExplain.value) log("Lock: the explanation was left; not locked")
        _lockExplain.value = false
    }

    /**
     * After a DisplayPort retrain (mode switch) HyperOS re-adds the glasses display *disabled*,
     * waiting for a mirroring confirmation nobody is looking at; a disabled display is invisible to
     * apps. The shell can enable it directly. Runs inside collectLatest, so a reappearing display
     * cancels it. Skipped while the phone sleeps: a dark phone is why the display is off then.
     */
    private suspend fun reenableDisplay(displayId: Int) {
        // What the display dump said before each command goes into [recovery]: whether this code
        // still does anything is an open question. A cancellation is the display coming
        // back; the blocking shell calls finish first, so the try that brought it back still counts.
        var seen = DisplayRecovery.Presence.Unknown
        var tries = 0
        var cameBack = true
        try {
            repeat(4) { attempt ->
                delay(2_500)
                if (!powerManager.isInteractive) return@repeat
                val service = shell.service ?: return@repeat
                withContext(Dispatchers.IO) {
                    val presence = runCatching { DisplayRecovery.presence(service.exec("dumpsys display"), displayId) }
                        .getOrDefault(DisplayRecovery.Presence.Unknown)
                    val out = runCatching { service.exec("cmd display enable-display $displayId") }.getOrElse { "$it" }
                    tries = attempt + 1
                    if (presence > seen) seen = presence
                    log("Glasses display $displayId vanished with the glasses on USB (${presence.label}); enable-display (try ${attempt + 1}) -> ${out.ifBlank { "ok" }}")
                }
            }
            cameBack = false
        } finally {
            if (tries > 0) log("Display recovery: ${recovery.record(displayId, seen, tries, cameBack)}")
        }
    }

    /** How often [reenableDisplay] ran and what it found (diag `recovery`, device report). */
    val recovery = DisplayRecovery(context.getSharedPreferences("display_recovery", Context.MODE_PRIVATE))

    /**
     * Starts a session by hand. [onRefused] gets the reason when no session comes of it before it
     * starts: no glasses display, the other build keeps the glasses, Stop pressed while waiting for it
     * (the video page's one-tap start says it, #146). A session that starts and then fails goes to Error.
     */
    fun requestStart(onRefused: (UiText) -> Unit = {}) {
        clearRestartGuard("Start was tapped")
        forgetUnshownModes()
        val info = displays.display.value
        if (info == null) {
            val why = UiText(R.string.session_no_display)
            _state.value = State.Error(why)
            onRefused(why)
            return
        }
        scope.launch {
            takeGlasses(info)?.let { onRefused(it); return@launch }
            startSession(displays.display.value ?: info)
        }
    }

    fun requestStop() {
        _restarting.value = false
        viaStandard?.cancel()
        holding = false
        scope.launch {
            stopSession(userRequested = true)
            // A session already stopped for a re-plug (Idle) kept the space for its return.
            closeKeptSpace("the session stopped")
        }
    }

    /**
     * Settles with the other build ([SiblingBuild], [SiblingBuild.Rules.startByHand]) before a
     * requested start; null when this one may start, else why not. The release doesn't start while the debug
     * build holds the glasses; the debug build asks the release to stop its session and waits for it.
     * The hold is claimed before asking, so the other build sees it while the two settle.
     */
    private suspend fun takeGlasses(info: GlassesDisplayMonitor.Info): UiText? {
        val had = holding
        holding = true
        val other = withContext(siblingIo) { sibling.state() }
        when (SiblingBuild.Rules.startByHand(sibling.takesOver, other)) {
            SiblingBuild.Start.Go -> return null
            SiblingBuild.Start.Refuse -> {
                holding = had
                log("Not starting: the glasses are in use by ${sibling.name}; stop its session there first")
                return UiText(R.string.session_other_has_glasses, sibling.name)
            }
            SiblingBuild.Start.TakeOver -> Unit
        }
        val waiting = State.Starting(info.displayId, UiText(R.string.session_step_other, sibling.name))
        _state.value = waiting
        log("Taking the glasses from ${sibling.name}")
        val stopped = withContext(siblingIo) {
            if (!sibling.requestYield()) return@withContext false
            withTimeoutOrNull(SIBLING_STOP_MS) {
                while (sibling.state()?.let { it.holding || it.busy } == true) delay(300)
                true
            } ?: false
        }
        if (_state.value == waiting) _state.value = State.Idle
        // Stop pressed while waiting: it dropped the hold.
        if (!holding) { log("Start cancelled"); return UiText(R.string.session_cancelled) }
        if (!stopped) log("${sibling.name} didn't stop its session; starting anyway")
        return null
    }

    /**
     * Auto-start (glasses plugged in, Shizuku ready, a display back after a re-plug), by
     * [SiblingBuild.Rules.autoStart]. The release claims the hold before asking and drops it if the
     * debug build has the glasses, so the two can't both go ahead.
     */
    private suspend fun mayAutoStart(): Boolean {
        if (!withContext(Dispatchers.IO) { sibling.installed() }) return true
        if (sibling.takesOver) return holding.also { if (!it) logOnce("Not starting by itself: ${sibling.name} is installed; start this build by hand") }
        val had = holding
        holding = true
        var ok = false
        try {
            val other = withContext(siblingIo) { sibling.state() }
            ok = SiblingBuild.Rules.autoStart(installed = true, takesOver = false, holding = had, other = other)
            if (!ok) logOnce("Not starting: the glasses are in use by ${sibling.name}")
        } finally {
            // Refused, or cancelled by the next display event: no session, no hold.
            if (!ok) holding = had
        }
        return ok
    }

    /** The last line [logOnce] wrote: the same refusal comes on every display event. */
    private var lastOnce: String? = null
    private fun logOnce(line: String) { if (line != lastOnce) { lastOnce = line; log(line) } }

    /**
     * The other build holds the glasses ([SiblingBuild.onOtherHolds]). A USB link this build opened
     * while it was allowed (the main screen reads glasses values) stays open until it idles out
     * after 15 s, and until then the other build's link can't connect: close it now.
     * When to do it is [SiblingBuild.Rules.closeLink]; whether, the link's own check decides on its
     * worker ([GlassesController.closeIfRefusedAndWait]), so a link this build claimed meanwhile stays.
     *
     * Blocks until the link is closed (at most [LINK_CLOSE_MS]), on the thread that learned of the
     * hold: a binder thread when the other build tells us. In the debug build's start by hand
     * ([takeGlasses]) and the release's auto-start ([mayAutoStart]) the other build claims the hold,
     * then asks us; the question runs after the telling ([siblingIo]), and it starts its session
     * only after our answer, so its link finds ours closed.
     */
    private fun closeLinkForSibling() {
        if (!SiblingBuild.Rules.closeLink(holding, idle = _state.value.let { it is State.Idle || it is State.Error })) return
        val t0 = android.os.SystemClock.uptimeMillis()
        (glasses as? GlassesSelector)?.xreal?.closeIfRefused(LINK_CLOSE_MS)
        if (viture.state.value.phase == GlassesController.Phase.Disconnected) return
        val closed = viture.closeIfRefusedAndWait((LINK_CLOSE_MS - (android.os.SystemClock.uptimeMillis() - t0)).coerceAtLeast(0))
        val ms = android.os.SystemClock.uptimeMillis() - t0
        when (closed) {
            true -> log("${sibling.name} holds the glasses; closed this build's USB link in $ms ms")
            null -> log("${sibling.name} holds the glasses; this build's USB link is still closing after $ms ms")
            false -> Unit
        }
    }

    /** Asks the other build whether it holds the glasses, for the Start button (no-op if not installed). */
    fun refreshSibling() { scope.launch(Dispatchers.IO) { sibling.state() } }

    /** The other build calls ([SiblingProvider], binder thread). */
    internal fun onSiblingCall(method: String, extras: Bundle?): Bundle? = when (method) {
        SiblingBuild.METHOD_STATE -> Bundle().apply {
            putBoolean(SiblingBuild.KEY_HOLDING, holding)
            putBoolean(SiblingBuild.KEY_BUSY, _state.value !is State.Idle)
        }
        SiblingBuild.METHOD_CHANGED -> {
            sibling.received(extras?.getBoolean(SiblingBuild.KEY_HOLDING) == true)
            null
        }
        SiblingBuild.METHOD_YIELD -> Bundle().apply {
            // Only the release gives the glasses up.
            val ok = !sibling.takesOver
            // Here on the binder thread, not in the coroutine below: learning of the hold may close
            // the link and wait for it ([closeLinkForSibling]), which the main thread mustn't.
            if (ok) sibling.received(true)
            if (ok) scope.launch {
                holding = false
                if (_state.value !is State.Idle) {
                    log("${sibling.name} takes the glasses; stopping the session")
                    stopSession(userRequested = true)
                }
                // Also for a session already stopped (Idle) that waits for its display.
                returning = false
                closeKeptSpace("${sibling.name} takes the glasses")
                // Let go of the USB control link too, so the debug build can open it at once.
                viture.disconnect()
            }
            putBoolean(SiblingBuild.KEY_OK, ok)
        }
        else -> null
    }

    /** Diag `sibling`. Blocking IPC: call off the main thread. */
    fun siblingReport(): String {
        if (!sibling.installed()) return "other build ${sibling.id}: not installed; this build holding=$holding"
        // One shell check, inside state(): its answer and time are read back after.
        val s = sibling.state()
        val running = sibling.lastRunning
        val answer = s?.let { "holding=${it.holding} busy=${it.busy}" } ?: if (running == false) "not asked" else "no answer"
        return "other build ${sibling.name} (${sibling.id}): running=${running ?: "unknown"} (${sibling.lastCheckMs} ms) $answer; this build holding=$holding takesOver=${sibling.takesOver}"
    }

    /** Brings Glasses Home to the front on the glasses. */
    fun goHome() {
        val id = (_state.value as? State.Active)?.workDisplayId ?: displays.display.value?.displayId ?: return
        launcher.launchHome(id)
    }

    /**
     * Running apps: an overlay on the glasses (always above freeform windows). Tapping the button
     * again hides it. Xiaomi Recents remains an opt-in experiment.
     */
    fun showRecents() {
        val id = (_state.value as? State.Active)?.workDisplayId ?: return
        if (_settings.value.useXiaomiRecents && PhoneProfile.hasXiaomiRecents) {
            scope.launch(Dispatchers.IO) { shell.call("Xiaomi Recents not opened") { launcher.launchXiaomiRecents(it, id) } }
            return
        }
        if (runningOverlay?.isShown == true) { hideRunningOverlay(); return }
        val display = displayManager.getDisplay(id) ?: return
        if (!android.provider.Settings.canDrawOverlays(context)) { launcher.launchHome(id, showRunning = true); return }
        scope.launch {
            val service = shell.service ?: return@launch
            val cards = withContext(Dispatchers.IO) {
                val tasks = runCatching { TaskLister.runningOnDisplay(service, id, PhoneProfile.notRunningApps(context)) }.getOrDefault(emptyList())
                RunningAppsOverlay.cards(context.packageManager, tasks)
            }
            val overlay = runningOverlay ?: RunningAppsOverlay(
                context, display,
                onOpen = { t -> hideRunningOverlay(); scope.launch(Dispatchers.IO) { shell.service?.let { launcher.launch(it, t.component, id) } } },
                onClose = { t -> scope.launch(Dispatchers.IO) { shell.call("Could not close ${t.packageName}") { it.exec("am force-stop ${t.packageName}") }?.let { log("Closed ${t.packageName}") }; TaskLister.changed() }; scope.launch { delay(500); showRecentsRefresh() } },
                onHome = { hideRunningOverlay(); goHome() },
                onDismiss = { hideRunningOverlay() },
            ).also { runningOverlay = it }
            runCatching { overlay.show(cards, wide = canvasNow() == Canvas.UltraWide, hud = _settings.value.hud) }.onFailure { log("Running overlay failed: $it") }
            this@SessionManager.overlay?.bringToFront()
        }
    }

    private fun showRecentsRefresh() {
        if (runningOverlay?.isShown == true) { hideRunningOverlay(); showRecents() }
    }

    private fun hideRunningOverlay() {
        runningOverlay?.hide()
    }

    /**
     * Non-pointer input (gamepads, keyboards) goes to the focused display. Locking from the trackpad
     * makes the phone the focused display, so move focus to the top task on the glasses.
     */
    fun focusGlassesDisplay() {
        val id = (_state.value as? State.Active)?.workDisplayId ?: return
        scope.launch(Dispatchers.IO) {
            val service = shell.service ?: return@launch
            val top = runCatching { TaskLister.runningOnDisplay(service, id, PhoneProfile.notRunningApps(context)) }
                .getOrDefault(emptyList()).firstOrNull()
            if (top == null) { log("focus glasses: only Glasses Home on display $id; nothing to focus"); return@launch }
            // No `am task focus` on HyperOS 3: re-starting the top activity on its display resumes the
            // existing task in place and makes the glasses the top-focused display.
            shell.call("focus glasses") {
                val out = it.exec("am start -W --display $id -n ${AppLauncher.shellQuote(top.component.flattenToShortString())}")
                val focused = it.exec("dumpsys window displays | grep mTopFocusedDisplayId").trim()
                log("focus glasses: ${top.packageName} -> ${out.lines().firstOrNull { l -> l.startsWith("Status") || l.startsWith("Warning") || l.startsWith("Error") } ?: out.take(60)}; $focused")
            }
        }
    }

    private fun isGamepadKey(event: KeyEvent): Boolean {
        val src = event.source
        val gamepadSource = (src and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (src and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK ||
            (src and InputDevice.SOURCE_DPAD) == InputDevice.SOURCE_DPAD
        return gamepadSource || KeyEvent.isGamepadButton(event.keyCode) ||
            event.keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_CENTER
    }

    // ---- global keys (accessibility service or trackpad activity) ----

    /** One key at a time: a button's release must not overtake its press. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val gamepadIo = Dispatchers.IO.limitedParallelism(1)
    private val keyHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val holdRunnables = HashMap<Int, Runnable>()

    private fun onVolumeHold(code: Int) {
        val ringing = calls.state.value.phase == CallMonitor.Phase.Ringing && _state.value is State.Active
        val locked = lock.locked.value
        log("volume hold: ${KeyEvent.keyCodeToString(code)} (ringing=$ringing locked=$locked)")
        when {
            ringing && code == KeyEvent.KEYCODE_VOLUME_UP -> calls.answer()
            ringing && code == KeyEvent.KEYCODE_VOLUME_DOWN -> calls.hangUp()
            locked && code == KeyEvent.KEYCODE_VOLUME_DOWN -> lock.unlock("long-press Volume Down")
        }
    }

    /**
     * Volume-key policy. Returns true when the event is consumed.
     *  - ringing: hold Volume Up = answer, hold Volume Down = reject
     *  - locked:  hold Volume Down = unlock; other volume presses swallowed
     *  - otherwise: not ours
     */
    fun handleGlobalKey(event: KeyEvent): Boolean {
        val ringing = calls.state.value.phase == CallMonitor.Phase.Ringing && _state.value is State.Active
        val locked = lock.locked.value
        if (!ringing && !locked) return false
        val code = event.keyCode
        // Gamepad buttons while locked: send them to the glasses display (the game), not the phone.
        if (locked && isGamepadKey(event) && (event.flags and KeyEvent.FLAG_FROM_SYSTEM) != 0) {
            val id = (_state.value as? State.Active)?.workDisplayId ?: return false
            if (shell.service == null) return false
            scope.launch(gamepadIo) { shell.call("Gamepad key not sent") { it.injectKeyAction(id, event.action, code, event.metaState, event.source, event.repeatCount) } }
            return true
        }
        if (code != KeyEvent.KEYCODE_VOLUME_DOWN && code != KeyEvent.KEYCODE_VOLUME_UP) return false
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0 && code !in holdRunnables) {
                    // Timer, not repeatCount: when the accessibility filter consumes the DOWN the
                    // dispatcher never produces key repeats.
                    val r = Runnable { holdRunnables.remove(code); onVolumeHold(code) }
                    holdRunnables[code] = r
                    keyHandler.postDelayed(r, HOLD_MS)
                }
            }
            KeyEvent.ACTION_UP -> {
                holdRunnables.remove(code)?.let { keyHandler.removeCallbacks(it) }
            }
        }
        return true
    }

    private fun showCallCard() {
        val id = (_state.value as? State.Active)?.workDisplayId ?: return
        protection.wake() // the card must be seen (#235)
        if (callOverlay != null || !android.provider.Settings.canDrawOverlays(context)) return
        val display = displayManager.getDisplay(id) ?: return
        callOverlay = runCatching {
            CallOverlay(context, display).also { it.show(context.getString(R.string.overlay_call), onAnswer = { calls.answer() }, onReject = { calls.hangUp() }) }
        }.onFailure { log("Call card failed: $it") }.getOrNull()
        overlay?.bringToFront()
    }

    private fun hideCallCard() {
        callOverlay?.hide()
        callOverlay = null
    }

    /**
     * Opens the trackpad at the session start, but not over the glasses' USB permission dialog, which
     * the start may just have asked for: the trackpad would hide it, and the glasses' controls would
     * never connect. It opens once the dialog is answered, however long that takes: opened earlier,
     * it would hide the dialog again. Stopping the session ends the wait.
     */
    private fun openTrackpadAfterPermissionDialog() {
        trackpadJob?.cancel()
        trackpadJob = scope.launch {
            if (glasses.permissionPending) {
                log("Trackpad opens once the glasses' USB permission dialog is answered")
                awaitPermissionDialog()
            }
            if (_state.value is State.Active) runCatching { openTrackpad() }
        }
    }
    private var trackpadJob: kotlinx.coroutines.Job? = null

    fun openTrackpad() {
        // Pin to the phone display: a plain NEW_TASK launch follows the focused display (the glasses).
        val options = android.app.ActivityOptions.makeBasic().setLaunchDisplayId(android.view.Display.DEFAULT_DISPLAY)
        context.startActivity(
            Intent(context, TrackpadActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            options.toBundle(),
        )
    }

    /** Called by GlassesHomeActivity.onDestroy: without a task on the glasses HyperOS mirrors the phone. */
    fun onHomeDestroyed(displayId: Int) {
        val s = _state.value
        if (s is State.Active && s.workDisplayId == displayId) {
            scope.launch {
                delay(400)
                val stillThere = displayId == desktop.displayId || displays.display.value?.displayId == displayId
                if (_state.value is State.Active && stillThere) {
                    log("Glasses Home was closed; relaunching")
                    launcher.launchHome(displayId)
                }
            }
        }
    }

    // ---- Glasses Home that does not open on its display (#197) ---------------------------------

    /** A report of [onHomeLanded] is being judged: the next ones are dropped meanwhile ([checkHome] sees what is left). */
    private var homeLanding = false

    /** Counts session starts and stops: a report of [onHomeLanded] is about the session it came in. */
    private var sessionEpoch = 0

    /** [checkHome] of the running session. */
    private var homeCheck: Job? = null

    /** Diag `home:simulate-refused`: the next Glasses Home acts as if Android opened it on the phone's display. */
    @Volatile private var homeRefusalSimulated = false

    /** Debug builds: arms [homeRefusalSimulated]. */
    fun simulateHomeRefusal() { homeRefusalSimulated = true; log("Glasses Home: the next one acts as if it opened on the phone's display") }

    /** For GlassesHomeActivity: true once after [simulateHomeRefusal]. */
    fun takeSimulatedHomeRefusal(): Boolean = homeRefusalSimulated.also { homeRefusalSimulated = false }

    /**
     * Glasses Home, started on [asked], opened on [landed] ([HomeRefusal.NOWHERE]: not at all, or
     * Android refused the start). Called by GlassesHomeActivity, by the launcher and by [checkHome].
     * What the report is about is read when it comes: whether display [asked] is there, and which
     * session start ([sessionEpoch]) and glasses plug it belongs to. It is judged [HOME_SETTLE_MS]
     * later, once the start or stop under way is done (the session start launches Glasses Home before
     * it is Active), and only for the same session on the same plug: a HyperOS re-plug brings the
     * display back under the same id, and Glasses Home passes through the phone's display meanwhile.
     * [HomeRefusal.verdict] says what to do.
     */
    fun onHomeLanded(asked: Int, landed: Int) {
        val askedValid = displayManager.getDisplay(asked)?.isValid == true
        // A display that is not there (an unplug, a re-plug under way) refuses nothing.
        if (!askedValid || homeLanding) return
        homeLanding = true
        val epoch = sessionEpoch
        val plug = displays.display.value?.plug
        scope.launch {
            val verdict = try {
                delay(HOME_SETTLE_MS)
                sessionMutex.withLock { }
                val s = _state.value as? State.Active
                val glasses = displays.display.value
                val same = epoch == sessionEpoch && glasses != null && glasses.displayId == s?.displayId &&
                    glasses.plug == plug && glasses.plug == sessionPlug
                HomeRefusal.verdict(asked, landed, s?.displayId, s?.workDisplayId, askedValid, same, sessionHostApps)
            } finally {
                // The restarted session's Glasses Home reports in its turn.
                homeLanding = false
            }
            if (verdict == HomeRefusal.Verdict.Ignore) log("Glasses Home on ${HomeRefusal.where(landed)}, asked for display $asked: not the running session's; nothing to do")
            when (verdict) {
                HomeRefusal.Verdict.Fine, HomeRefusal.Verdict.Ignore -> Unit
                HomeRefusal.Verdict.FallBack -> {
                    // Also drops the debug override that would put apps there again: the next session is on the work display.
                    recordHomeRefusal(landed)
                    log("Glasses display $asked refuses apps: Glasses Home opened on ${HomeRefusal.where(landed)}; recorded for this Android build; restarting the session on the work display")
                    markRestarting()
                    restartNow()
                }
                HomeRefusal.Verdict.GiveUp -> {
                    log("Glasses Home can't stay on display $asked: it opened on ${HomeRefusal.where(landed)}; stopping the session")
                    // As Stop does: the glasses are let go (the other build may take them), XR Space
                    // closes and the glasses get their own head tracking back.
                    holding = false
                    stopSession(userRequested = true)
                    _state.value = State.Error(UiText(R.string.session_home_refused))
                }
            }
        }
    }

    /**
     * A moment after the session start launched Glasses Home on [asked]: it must be there, as an
     * activity or as a task. Android does not create an activity that is covered (a film or XR Space
     * opened over it) or while the phone sleeps, so a task of Glasses Home on [asked] counts, and the
     * check waits while the screen is off or the phone is locked. Where it is not there, it is
     * launched once more; still not there, it counts as opened elsewhere ([onHomeLanded]). When the
     * shell can't list the tasks, nothing is judged.
     */
    private suspend fun checkHome(asked: Int) {
        val keyguard = context.getSystemService(android.app.KeyguardManager::class.java)
        var attempt = 0
        while (attempt < 2) {
            delay(HOME_CHECK_MS)
            if ((_state.value as? State.Active)?.workDisplayId != asked || homeLanding) return
            if (!powerManager.isInteractive || keyguard?.isKeyguardLocked == true) continue
            val on = dev.nargarnd.xrbuddy.home.GlassesHomeActivity.current?.takeUnless { it.isFinishing }?.display?.displayId
            if (on == asked) return
            if (on != null) { onHomeLanded(asked, on); return }
            val service = shell.service ?: return
            val tasks = withContext(Dispatchers.IO) {
                try {
                    TaskLister.displaysOfActivity(service, context.packageName, dev.nargarnd.xrbuddy.home.GlassesHomeActivity::class.java.name)
                } catch (e: android.os.RemoteException) {
                    log("Glasses Home check: the tasks could not be listed ($e); not judged")
                    null
                }
            } ?: return
            if (asked in tasks) return
            if ((_state.value as? State.Active)?.workDisplayId != asked || homeLanding) return
            if (attempt == 0) {
                log("Glasses Home is not on display $asked ${HOME_CHECK_MS} ms after its launch (its tasks: displays ${tasks.sorted()}); launching it again")
                launcher.launchHome(asked)
            } else {
                log("Glasses Home is still not on display $asked (its tasks: displays ${tasks.sorted()})")
                onHomeLanded(asked, HomeRefusal.NOWHERE)
            }
            attempt++
        }
    }

    /** Diag `home`: where Glasses Home is, the recorded refusal and the glasses picture in use. [tasks]: Android's own list (`am stack list`). */
    fun homeDiag(tasks: Set<Int>?): String {
        val s = _state.value as? State.Active
        val on = dev.nargarnd.xrbuddy.home.GlassesHomeActivity.current?.display?.displayId
        val refusal = _homeRefusal.value?.let { r -> "Home opened on ${r.where}" + if (homeRefusedHere(r)) " (this Android build)" else " (another Android build; not used)" } ?: "none"
        return "home: session display ${s?.displayId ?: "none"}, Home asked on ${s?.workDisplayId ?: "none"}; Home on display ${on ?: "none"}; " +
            "Home tasks on displays ${tasks?.sorted() ?: "unknown"}; refusal: $refusal; simulated refusal armed: $homeRefusalSimulated; picture in use: ${pictureInUse()}"
    }

    /** The picture path of the running session, for the diag and the device report. */
    fun pictureInUse(): String {
        val s = _state.value as? State.Active ?: return "no session"
        return when {
            s.workDisplayId == s.displayId -> "apps on the glasses display"
            s.plainWork -> "work display (mirror ${desktop.mirrorState})"
            else -> sessionLook?.let(::lookName) ?: "work display"
        }
    }

    /**
     * One start or stop at a time. They are asked for from several places (the display collector,
     * a mode change, the canvas check, the UI); interleaved, a stop that ran inside a start left
     * the session Active on a display that was gone.
     */
    private val sessionMutex = Mutex()

    /** The shell service (its binder) the running session started with; a session on a dead one is restarted. */
    @Volatile private var sessionShell: android.os.IBinder? = null

    private suspend fun startSession(info: GlassesDisplayMonitor.Info) = sessionMutex.withLock { startSessionLocked(info) }

    private suspend fun startSessionLocked(info: GlassesDisplayMonitor.Info) {
        if (_state.value is State.Active || _state.value is State.Starting) return
        sessionEpoch++
        // Every start goes through here, a mode change's restart too: without the hold, this build
        // may only start when the other one doesn't hold the glasses ([SiblingBuild]).
        if (!holding) {
            if (!SiblingBuild.Rules.startWithoutHold(withContext(siblingIo) { sibling.state() })) {
                logOnce("Not starting: the glasses are in use by ${sibling.name}")
                return
            }
            holding = true
        }
        _state.value = State.Starting(info.displayId, UiText(R.string.session_step_shizuku))
        val service = try {
            shell.refresh()
            shell.await(10_000)
        } catch (t: Throwable) {
            if (opened1s != null) closeSpaceLocked("the shell was not ready for the restart")
            _state.value = State.Error(UiText(R.string.session_no_shizuku, shell.state.value::class.simpleName.orEmpty()))
            log("Session start aborted: shell not ready")
            return
        }
        sessionShell = service.asBinder()
        try {
            _state.value = State.Starting(info.displayId, UiText(R.string.session_step_display))
            val hostApps = glassesHostApps()
            sessionHostApps = hostApps
            val displayPrefs = _settings.value.display
            val wanted = displayPrefs.ignoreOrientation
            withContext(Dispatchers.IO) {
                if (hostApps) {
                    val known = LetterboxCheck.cached(_letterboxPhysical.value, build, wanted)
                    // Android's own density for the display (no shell command): a configuration kept
                    // across a restart is kept only if WindowManager really still has it.
                    val densityNow = displayManager.getDisplay(info.displayId)?.let { d ->
                        android.util.DisplayMetrics().also { @Suppress("DEPRECATION") d.getRealMetrics(it) }.densityDpi
                    }
                    val outcome = displayConfig.apply(service, info.displayId, info.uniqueId, displayPrefs, known, densityNow)
                    withContext(Dispatchers.Main) { recordLetterbox(work = false, wanted, outcome) }
                } else {
                    // Apps can't run on the glasses display (Android 17 mirroring): its density and
                    // letterbox setting reach nothing there, as the overlay, camera and cursor windows
                    // are sized in pixels. They go to the work display instead. A journal left by a
                    // session that did configure it is still put back (nothing to do otherwise).
                    displayConfig.restore(service)
                    log("Display ${info.displayId} hosts no apps; its density and letterbox setting are left as they are")
                }
            }
            if (_settings.value.applyGlassesMode) {
                _state.value = State.Starting(info.displayId, UiText(R.string.session_step_glasses))
                glasses.autoConnect = true
                connectGlassesWithRetry()
            } else if ((_settings.value.protectScreen || oneSDriver()?.isXrealControl == true) && _settings.value.linkPolicy != LinkPolicy.OnDemand) {
                // The wear sensor or the 1S control link: connect without changing the display mode.
                connectGlassesWithRetry(applyMode = false)
            }
            var work = info.displayId
            val overlayOnly = !hostApps
            val look = lookFor(info, hostApps)
            sessionLook = look
            if (look != null) {
                val what = lookName(look)
                _state.value = State.Starting(info.displayId, startingStep(look))
                // On a failure apps fall back to the glasses display. Where it can't host them, leaving it
                // unconfigured is right; with `workdisplay:on` (debug) on a phone where it can, it stays
                // unconfigured for that session.
                desktop.wantMirror(_settings.value.picturePath.mirrors)
                desktop.start(info.displayId, look, displayPrefs.density, useOverlay = overlayOnly, plainSize = android.util.Size(info.width, info.height))?.let { work = it }
                    ?: log("$what unavailable; starting a normal session")
            }
            if (work != info.displayId) {
                // Apps run on the work display: the letterbox setting goes there too (its density was
                // set when it was created). No command when Android's answer is known for this build.
                val known = LetterboxCheck.cached(_letterboxWork.value, build, wanted)
                val outcome = withContext(Dispatchers.IO) { displayConfig.applyOrientationTo(service, work, wanted, known) }
                recordLetterbox(work = true, wanted, outcome)
            }
            _state.value = State.Starting(info.displayId, UiText(R.string.session_step_home))
            launcher.launchHome(work)
            context.startForegroundService(Intent(context, SessionService::class.java))
            State.Active(info.displayId, work, plainWork = look == Desktop3D.Look.Plain && work != info.displayId).let { setupPointer(pointerTarget(it)); returning = false; _state.value = it }
            homeCheck = scope.launch { checkHome(work) }
            sbsAfterUnplug(look)
            sessionSize = info.width to info.height
            sessionHz = info.refreshRate
            sessionPlug = info.plug
            log("Session active on display ${info.displayId}" + if (work != info.displayId) " (${look?.let(::lookName)} on display $work)" else "")
            // A canvas switch for SBS video can restart the session under the player; Home was just
            // launched on top of it, so put the player back in front.
            val plain = look == Desktop3D.Look.Plain && work != info.displayId
            if ((work == info.displayId || plain) && dev.nargarnd.xrbuddy.media.SbsPlayerActivity.current != null) {
                bringPlayerToFront?.invoke(work)
            }
            _settings.value.launchOnConnect?.let { flat ->
                android.content.ComponentName.unflattenFromString(flat)?.let { c ->
                    scope.launch(Dispatchers.IO) { delay(800); launcher.launch(service, c, work) }
                }
            }
            // After a mode switch, bring the apps that were open back onto the new display where apps
            // run (oldest first, so the one in front stays in front). Only once the session runs in the
            // mode that was asked for: a session that starts mid-switch is about to be torn down. For a
            // Standard/UltraWide switch that includes the canvas: 3840 wide for UltraWide, 1920 for Standard.
            val onAskedCanvas = carryOverCanvas?.let { (info.width >= 3840) == (it != Canvas.Standard) } ?: true
            val inTargetMode = onAskedCanvas &&
                (look is Desktop3D.Look.Stereo || look is Desktop3D.Look.Hud) == (_settings.value.desktop3d || _settings.value.hud)
            val reopen = when {
                // The switch they were remembered for never restarted the session: old news by now.
                !switching -> emptyList<android.content.ComponentName>().also { carryOver = emptyList(); carryOverCanvas = null }
                !inTargetMode -> emptyList()
                else -> carryOver.also { carryOver = emptyList(); carryOverCanvas = null; switchingUntil = 0L }
            }
            if (reopen.isNotEmpty()) {
                scope.launch {
                    delay(1_200)
                    if ((_state.value as? State.Active)?.workDisplayId != work) {
                        // This session is already gone (another re-plug): the next one reopens them.
                        if (carryOver.isEmpty()) { carryOver = reopen; switchingUntil = android.os.SystemClock.uptimeMillis() + SWITCH_GRACE_MS }
                        return@launch
                    }
                    withContext(Dispatchers.IO) { reopen.asReversed().forEach { c -> runCatching { launcher.launch(service, c, work) } } }
                    log("Mode switch: reopened ${reopen.size} app(s) on display $work")
                    // On the glasses display itself they open over XR Space's activity.
                    if (work == info.displayId) space.bringToFront()
                }
            }
            // Check parked windows too, even though an Exit means the space will not reopen yet.
            check1sOwner(info)
            // XR Space was open before a restart: back over the new session.
            if (spaceWanted) openSpaceLocked(fromRestart = true)
            if (_settings.value.openTrackpadOnStart && android.os.SystemClock.uptimeMillis() > trackpadHeldUntil) openTrackpadAfterPermissionDialog()
        } catch (t: Throwable) {
            log("Session start failed: $t")
            if (opened1s != null) closeSpaceLocked("the session did not restart")
            desktop.stop()
            _state.value = State.Error(UiText(R.string.session_failed, t.message ?: t.toString()))
            withContext(Dispatchers.IO) { runCatching { displayConfig.restore(service) } }
        }
    }

    /**
     * The DP display often appears before the USB HID interface finishes enumerating, so a single
     * connect attempt can miss the glasses. Retry for a while, then apply the standard mode.
     */
    private var glassesJob: kotlinx.coroutines.Job? = null
    private fun connectGlassesWithRetry(applyMode: Boolean = true) {
        glassesJob?.cancel()
        // Refused by the user: a session start (a display re-plug restarts it) doesn't ask again;
        // Connect does, and unplugging the glasses forgets the refusal.
        if (glasses.permissionDenied) { log("Glasses: USB access was refused; not asking again until Connect"); return }
        glassesJob = scope.launch {
            repeat(15) { attempt ->
                if (_state.value !is State.Active && _state.value !is State.Starting) return@launch
                if (glasses.permissionPending) {
                    // Waiting on the user, not on USB: the attempts are for the device to enumerate.
                    // Once the dialog is answered the link opens, and the next attempt applies the
                    // standard mode, however late the answer came.
                    awaitPermissionDialog()
                    // Refused: asking again on the next attempt would put the dialog straight back.
                    // Connect (Glasses panel) asks again when the user wants to.
                    if (glasses.permissionDenied) { log("Glasses: USB access refused; Connect in the Glasses panel asks again"); return@launch }
                    return@repeat
                }
                val phase = glasses.state.value.phase
                if (phase == GlassesController.Phase.Connected) {
                    if (applyMode) glasses.applyStandardMode()
                    return@launch
                }
                if (applyMode && glasses.findGlasses() != null && attempt > 0 && phase == GlassesController.Phase.Disconnected) {
                    // Device present: connect, then apply the standard mode. Not queued for the link: a
                    // command that waits too long is dropped, and nobody would send it again.
                    glasses.connect()
                    withTimeoutOrNull(1_500) { glasses.state.first { it.phase == GlassesController.Phase.Connected } } ?: return@repeat
                    glasses.applyStandardMode()
                    return@launch
                }
                if (phase == GlassesController.Phase.Disconnected || phase == GlassesController.Phase.Error) {
                    if (attempt > 0) log("Glasses connect retry ${attempt}")
                    glasses.connect()
                }
                delay(1_500)
            }
            log("Glasses SDK still not connected after retries; use Connect in the Glasses panel")
        }
    }

    /**
     * Manual connect from the UI: same retry logic. With a USB permission request still open its
     * dialog was not answered (hidden, or gone): ask again first, so a new dialog shows on top.
     */
    fun connectGlasses() {
        clearRestartGuard("Connect was tapped")
        forgetUnshownModes()
        // A new request clears the refusal, so the retries below go on.
        if (glasses.permissionPending) glasses.askPermissionAgain() else if (glasses.permissionDenied) glasses.connect()
        // The retries run only with a session; without one, one attempt asks for the permission.
        if (_state.value !is State.Active && _state.value !is State.Starting) {
            if (!glasses.permissionPending) glasses.connect()
            return
        }
        connectGlassesWithRetry()
    }

    /**
     * Waits while the glasses' USB permission dialog is open, with no limit: it stays on top until
     * it is answered (dismissing it answers no). A session stop cancels the waiting jobs.
     */
    private suspend fun awaitPermissionDialog() {
        while (glasses.permissionPending) delay(250)
    }

    /** Display the SBS player is showing on, or null. Set by SbsPlayerActivity. */
    private var playerDisplayId: Int? = null
    private var pointerDisplayId = -1

    /**
     * The SBS player opened ([displayId]) or closed (null). With the 3D desktop or HUD on, the player
     * sits on the physical display above the renderer while the pointer lives on the virtual one, so
     * taps would miss it: move the pointer to the player while it is open, and back afterwards.
     */
    fun onPlayerShown(displayId: Int?) {
        playerDisplayId = displayId
        val s = _state.value as? State.Active ?: return
        val target = pointerTarget(s)
        if (target != pointerDisplayId) setupPointer(target)
        // The film remote drives the player: no cursor over the film (#36).
        // The glasses display can be going away as the player closes: adding the window then throws.
        runCatching { if (displayId != null) overlay?.hide() else overlay?.show() }.onFailure { log("Cursor overlay: $it") }
    }

    /** Until this uptime a session start doesn't open the trackpad: a film just stopped, and the phone goes back to the SBS screen. */
    private var trackpadHeldUntil = 0L

    /** A film stopped: the session restart its canvas revert causes leaves the phone on the SBS screen. */
    fun holdTrackpadAfterFilm() { trackpadHeldUntil = android.os.SystemClock.uptimeMillis() + TRACKPAD_HOLD_MS }

    private fun pointerTarget(s: State.Active) = playerDisplayId?.takeIf { it == s.displayId } ?: s.workDisplayId

    /** Pointer and cursor on [displayId]: the glasses, or the 3D desktop's virtual display. */
    private fun setupPointer(displayId: Int) {
        teardownPointer()
        pointerDisplayId = displayId
        val display = displayManager.getDisplay(displayId) ?: return
        val (w, h) = CursorOverlay.logicalSize(context, display)
        overlay = if (android.provider.Settings.canDrawOverlays(context) && _settings.value.drawCursor) {
            // No cursor while the SBS player is on the glasses (onPlayerShown shows it again after).
            runCatching { CursorOverlay(context, display).also { if (playerDisplayId == null && !spaceWanted) it.show() } }
                .onFailure { log("Cursor overlay failed: $it") }.getOrNull()
        } else {
            log("No 'display over other apps' permission: cursor will not be drawn on the glasses")
            null
        }
        desktopPointer = PointerController({ shell.service }, displayId, w, h, overlay, log)
        if (playerDisplayId == displayId && displayId != (_state.value as? State.Active)?.workDisplayId) log("Pointer follows the SBS player")
        log("Pointer ready on display $displayId (${w}x${h})")
    }

    private fun teardownPointer() {
        pointerDisplayId = -1
        desktopPointer?.release()
        desktopPointer = null
        overlay?.hide()
        overlay = null
    }

    /**
     * Always runs to the end (NonCancellable): cancelled half-way it would leave the state at
     * Restoring, which nothing recovers from. On HyperOS a canvas re-plug brings the display back
     * with the same id while the stop is still restoring the display configuration.
     *
     * [keepDisplayConfig]: a restart on the same glasses, where the next start keeps the display
     * configuration as it is ([DisplayConfig.apply]); the journal stays to restore it on a real stop,
     * an unplug or after a crash.
     */
    private suspend fun stopSession(userRequested: Boolean = false, keepDisplayConfig: Boolean = false) = withContext(NonCancellable) {
        // Keeping the display's configuration is a restart: a start follows.
        if (keepDisplayConfig && !userRequested) markRestarting()
        sessionMutex.withLock { stopSessionLocked(userRequested, keepDisplayConfig) }
    }

    private suspend fun stopSessionLocked(userRequested: Boolean, keepDisplayConfig: Boolean = false) {
        connecting1s?.cancel()
        connecting1s = null
        returning = SessionReturn.waits(
            was = returning, running = _state.value is State.Active || _state.value is State.Starting,
            userRequested = userRequested,
            // The guard's excuse also covers the switches that don't go through a mode pick (a film's).
            glassesThere = glasses.usbPresent.value || switching ||
                restartGuard.excused(RestartGuard.Cause.Removed, android.os.SystemClock.uptimeMillis()),
        )
        if (_state.value is State.Idle || _state.value is State.Restoring) return
        sessionEpoch++
        _state.value = State.Restoring
        sessionSize = null
        glasses.autoConnect = false
        glassesJob?.cancel()
        trackpadJob?.cancel()
        homeCheck?.cancel()
        lock.unlock("session stopping")
        hideCallCard()
        hideRunningOverlay()
        runningOverlay = null
        camera.stop()
        teardownPointer()
        // Why the space did not open was about this session's glasses: the next may be others.
        spaceRefused = null
        val restart1s = if (keepDisplayConfig && opened1s != null) live1s() else null
        if (spaceWanted || space.isOpen || space.windows.count > 0) {
            if (SpaceRules.closesOnStop(userRequested, glasses.usbPresent.value, opened1s, restart1s)) closeSpaceLocked("the session stopped")
            // Kept since an Exit: they wait on, displays already off, through the restart.
            else if (!spaceWanted && !space.isOpen) log("XR Space: ${space.windows.count} kept window(s) wait through the restart")
            else {
                space.hideHost()
                space.windows.suspend()
                // Not held while nothing shows: the restart may not come, or come on the overlay host.
                releasePeakRefresh()
                log("XR Space: host closed for the restart; the space comes back with the session")
            }
        }
        // Close the home before it migrates to the phone display.
        dev.nargarnd.xrbuddy.home.GlassesHomeActivity.current?.let { runCatching { it.finishAndRemoveTask() } }
        desktop.stop()
        val service = shell.service
        if (keepDisplayConfig && displayConfig.journal != null) {
            log("Display configuration kept for the restart")
        } else if (service != null) {
            withContext(Dispatchers.IO) { runCatching { displayConfig.restore(service) }.onFailure { log("restore failed: $it") } }
        } else {
            log("Shell not available; display configuration will be restored on next start")
        }
        _state.value = State.Idle
        if (!userRequested && !glasses.usbPresent.value && sessionLook is Desktop3D.Look.Stereo) {
            setSbsLeft(SbsLeft.Unplugged)
        }
        if (userRequested || (!glasses.usbPresent.value && opened1s == null)) {
            // The session is over (not a restart, and not a display on its way back): the app's own
            // head tracking ends with it, and the glasses get theirs back.
            glasses.closeImu()
            context.stopService(Intent(context, SessionService::class.java))
            log("Session stopped")
        } else {
            // Keep the process foreground; the display is expected back (see the collector in start()).
            runCatching { context.startForegroundService(Intent(context, SessionService::class.java)) }
                .onFailure { log("standby service failed: $it") }
            log(if (opened1s != null) "Session restarting on the same XREAL 1S display"
                else "Session stopped; glasses still on USB, waiting for the display")
        }
    }

    val hasPendingRestore: Boolean get() = displayConfig.journal != null

    companion object {
        /** A restart that has not become active again by then is no longer called one. */
        const val RESTARTING_MAX_MS = 20_000L
        /**
         * Whether a screen on [displayId] is drawn through the HUD shader: the HUD is on and the
         * screen is on the virtual display the 3D desktop shows. Its controls then take their HUD
         * forms (`LocalHudLook`, #149).
         */
        fun hudLook(settings: Settings, state: State, displayId: Int?): Boolean =
            settings.hud && (state as? State.Active)?.let { it.desktop3d && it.workDisplayId == displayId } == true

        /**
         * Whether the glasses display shows [canvas], for glasses the app can't ask: the width
         * settles 2D against 3840 wide (the controller's last canvas can be stale without the link),
         * and a 3840-wide output is what the controller last read, else what [wide] says it means.
         */
        internal fun canvasShown(canvas: Canvas, width: Int?, current: Canvas?, wide: Canvas): Boolean = when {
            width == null -> current == canvas
            width < 3840 -> canvas == Canvas.Standard
            else -> canvas == (current?.takeIf { it != Canvas.Standard } ?: wide)
        }

        private const val KEY_SBS_LEFT = "sbsLeftByUnplug"
        private const val KEY_LETTERBOX_PHYSICAL = "letterboxPhysical"
        private const val KEY_LETTERBOX_WORK = "letterboxWork"
        private const val KEY_HOME_REFUSAL = "homeRefusal"
        /** How long after its launch Glasses Home must be on its display ([checkHome]). */
        private const val HOME_CHECK_MS = 2_000L
        /** How long a report of [onHomeLanded] waits before it is judged: a re-plug shows by then (HyperOS: about 1.1 s). */
        private const val HOME_SETTLE_MS = 2_000L
        /** After a session or a plug-in, before the link is opened for the wear sensor alone: a restart gets there first. */
        private const val SENSOR_LINK_MS = 5_000L
        private const val SENSOR_LINK_TRIES = 3
        const val HOLD_MS = 700L
        /** How long after a film stops a session start leaves the trackpad closed (the canvas revert re-plugs within seconds). */
        const val TRACKPAD_HOLD_MS = 20_000L
        /** Longest the debug build waits for the release to stop its session ([takeGlasses]). */
        const val SIBLING_STOP_MS = 30_000L
        /** Glasses Home's row via Standard (#147): how long the session is given to come back, then the space to be possible on it. */
        const val VIA_STANDARD_UP_MS = 45_000L
        const val VIA_STANDARD_SETTLE_MS = 3_000L
        /** Longest a build waits for its USB link to close when the other build takes the glasses ([closeLinkForSibling]). */
        const val LINK_CLOSE_MS = 3_000L
        /** Glasses gone (no display, not on USB) this long: unplugged, the hold goes. */
        const val UNPLUG_MS = 5_000L
        /** Longest a mode switch (canvas re-plug plus session restart) is expected to take. */
        const val SWITCH_GRACE_MS = 45_000L
        /**
         * After the glasses report a new canvas, how long a display event gets to restart the session
         * before it is restarted without one. The resize follows the command by ~1.4 s (POCO F8 Ultra,
         * Android 17); a removal is confirmed 1.2 s after it happens.
         */
        const val CANVAS_SETTLE_MS = 4_000L
        /** How long a restart waits for a session that is starting or stopping, and for a display that is re-plugging. */
        const val RESTART_WAIT_MS = 20_000L
        /** How long XR Space waits for its host to be on the glasses. */
        const val HOST_WAIT_MS = 3_000L
        /** (ref) How long the space waits for the head tracking check's verdict (it needs about 1 s of samples). */
        const val START_CHECK_MS = 3_000L
        /** On a model that is not verified: how long a verdict that comes after the open is still acted on. */
        const val LATE_CHECK_MS = 20_000L
        /** How long a switch back to 2D for XR Space may take before the space gives up (#102). */
        const val TWO_D_GRACE_MS = 20_000L
        /** When XR Space asks the glasses for 2D after they went to 3D SBS (#102): the waits before each request. */
        val TWO_D_ASK_AFTER_MS = longArrayOf(3_000L, 6_000L)
        /** How long a space back from its switch to 2D waits for the glasses' mode to read right (#102). */
        const val MODE_CATCH_UP_MS = 3_000L
        /** How long after each request for 2D the space shows why at each return (#102): up to two re-plugs and the space's own start. */
        const val NOTICE_AFTER_2D_MS = 10_000L
        /** A window's display (the plan, 4.2): 5/6 of the Beast's view wide at scale 1. */

        /** HUD colours offered in the UI, ARGB; mint first (the default, as in the agreed mock-up). */
        const val HUD_MINT = 0xFF5CF2B0.toInt()
        val HUD_COLORS = listOf(
            "Mint" to HUD_MINT,
            "Cyan" to 0xFF4FD8FF.toInt(),
            "Amber" to 0xFFFFC14D.toInt(),
            "Magenta" to 0xFFFF5CE1.toInt(),
            "White" to 0xFFF2F5F7.toInt(),
        )
    }

    private fun loadProbedModes(): Map<Int, Boolean> =
        prefs.getString("probedModes", "").orEmpty().split(',').filter { it.contains(':') }.associate { e ->
            val (code, ok) = e.split(':')
            code.toInt(16) to (ok == "1")
        }

    private fun saveProbedModes(m: Map<Int, Boolean>) {
        prefs.edit().putString("probedModes", m.entries.joinToString(",") { "${it.key.toString(16)}:${if (it.value) 1 else 0}" }).apply()
    }
}
