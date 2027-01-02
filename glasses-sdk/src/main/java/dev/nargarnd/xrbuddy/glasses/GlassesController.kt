package dev.nargarnd.xrbuddy.glasses

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import dev.nargarnd.xrbuddy.text.UiText
import dev.nargarnd.xrbuddy.text.us
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicInteger

/**
 * Owns the USB permission flow and the single libglasses provider handle.
 *
 * Lessons from the VITURE demo on this phone: the permission broadcast can fire twice for one
 * grant, and a second create() on the same device breaks the first session. This class keeps
 * exactly one connection and ignores duplicate grants.
 *
 * All SDK calls run on a dedicated worker thread ([worker]); they are synchronous USB round trips.
 */
class GlassesController(
    private val context: Context,
    private val log: (String) -> Unit,
) : XrGlasses {
    data class State(
        val phase: Phase = Phase.Disconnected,
        val device: UsbDevice? = null,
        val marketName: String = "",
        val firmware: String = "",
        val sdkVersion: String = "",
        val deviceType: Int = -1,
        /** SHA-256 of the board serial (hex), "" if the firmware refused it. */
        val snHash: String = "",
        val supportsNativeDof: Boolean = false,
        val nativeMode: Int = -1,
        val dof: Int = -1,
        val brightness: Int = -1,
        val volume: Int = -1,
        val film: Int = -1,
        val displaySize: Int = -1,
        val displayDistance: Int = -1,
        val sideMode: Int = -1,
        val wearStatus: Int = -1,
        val displayMode: Int = -1,
        val lastError: UiText? = null,
        /** Present only on a 1S with a USB controller. [brightness] remains the common preset step. */
        val oneSBrightness: OneSBrightness? = null,
        val oneSSpatial: OneSSpatial = OneSSpatial(),
        val oneSDisplay: OneSDisplay = OneSDisplay(),
    )

    enum class Phase { Disconnected, WaitingPermission, Connecting, Connected, Error }

    private val _state = MutableStateFlow(State())
    override val state: StateFlow<State> = _state

    /** VITURE glasses: everything the app uses today (narrowed per model later). */
    /** What the connected model allows ([VitureModel]); the Beast's set until a model is known. */
    private val _capabilities = MutableStateFlow(GlassesCapabilities.VITURE_BEAST)
    override val capabilities: StateFlow<GlassesCapabilities> = _capabilities

    /** True while a VITURE control device is on USB, whether or not the link is open. */
    private val _usbPresent = MutableStateFlow(false)
    override val usbPresent: StateFlow<Boolean> = _usbPresent

    private val usb = context.getSystemService(Context.USB_SERVICE) as UsbManager
    private val thread = HandlerThread("glasses-sdk").apply { start() }
    private val worker = Handler(thread.looper)

    private var connection: UsbDeviceConnection? = null

    /**
     * Which link drives the glasses: "auto" uses VITURE's libglasses when the app was built with it
     * and XR Buddy's own protocol ([HidLink]) otherwise; "hid" and "sdk" force one (diagnostics).
     * Takes effect at the next connect.
     */
    @Volatile var linkPreference: String = "auto"

    /** The link of the current (or last) connection. */
    @Volatile var link: VitureLink = if (GlassesBridge.available) SdkLink() else HidLink(log)
        private set

    private fun chooseLink(pid: Int): VitureLink {
        val hidOk = HidLink.supports(pid)
        val useHid = when (linkPreference) {
            "hid" -> hidOk
            "sdk" -> !GlassesBridge.available
            else -> !GlassesBridge.available
        }
        if (useHid && !hidOk) throw IllegalStateException("glasses 0x${pid.toString(16)} need VITURE's SDK, which this build doesn't include")
        return if (useHid) HidLink(log) else SdkLink()
    }

    /** VITURE products this build can drive: everything the SDK knows, or the Gen2 ids of [HidLink]. */
    private fun isKnownProduct(pid: Int) =
        if (GlassesBridge.available) GlassesBridge.isProductIdValid(pid) else HidLink.supports(pid)
    @Volatile private var pendingPermissionFor: String? = null
    private var receiverRegistered = false

    /** When true, a VITURE device appearing on USB is opened immediately (set by the session). */
    @Volatile override var autoConnect: Boolean = false

    /**
     * False while another app drives the glasses (XR Buddy's other build, installed next to this
     * one): no link is opened then, and commands asked for meanwhile are dropped. Set by the app.
     */
    @Volatile var linkAllowed: () -> Boolean = { true }
    private var refusedLogged = false

    /**
     * Grants this app the USB permission for a device without the system dialog (the shell
     * service holds MANAGE_USB); returns what happened, "ok" when granted. Null or a failure: the
     * dialog is shown as before. Set by the app.
     */
    @Volatile var grantPermission: ((UsbDevice) -> String?)? = null

    /**
     * True while the shell service is not ready but is expected soon (Shizuku allowed and the service
     * binding, or the app just started): the system dialog then waits up to [SHELL_WAIT_MS] for
     * [grantPermission]. Without the wait a cold start with the glasses plugged in always showed the
     * dialog, as the service is bound about 400 ms after the app starts. Set by the app.
     */
    @Volatile var shellComing: () -> Boolean = { false }

    /** Bumped by each [grantOrAsk]; an older wait for the shell stops. Worker thread only. */
    private var permissionTry = 0

    /**
     * When true, the USB control link is closed after [IDLE_RELEASE_MS] without commands and
     * reopened on demand. While released no state callbacks (buttons, wear sensor) arrive.
     * Flipping it re-arms or cancels the pending release immediately.
     */
    @Volatile override var releaseWhenIdle: Boolean = true
        set(value) {
            val changed = field != value
            field = value
            if (changed) worker.post { if (value) scheduleIdleRelease() else worker.removeCallbacks(idleRelease) }
        }

    /** Native display mode applied by [applyStandardMode]; persisted by the session. */
    @Volatile override var preferredDisplayMode: Int = Viture.NATIVE_DISPLAY_1920_1200_60
    override var onPreferredDisplayModeChanged: ((Int) -> Unit)? = null

    /**
     * Prefer 1920x1200 @120 Hz (0x36) over @60 (0x34) for the standard canvas. Verified on the Beast:
     * Android renders at 120 Hz. The switch is a DisplayPort re-plug (the glasses offer one mode at
     * a time): about 1.1 s on Android 17, whatever the head tracking is set to; see
     * docs/SDK-VERIFICATION.md. UltraWide stays at 60.
     */
    @Volatile var prefer120Hz: Boolean = false
        private set

    override val canvasPending: Boolean get() = asked?.let { SystemClock.uptimeMillis() < it.until } == true

    /** The standard (non-wide) canvas code for the current refresh preference. */
    fun standardDisplayMode(): Int = Canvas.Standard.code(prefer120Hz)

    /**
     * The canvas the glasses are in, or the one they were last asked for while that switch is still
     * on its way: the mode read back from the glasses lags a switch, and a caller that decides from
     * it (what to go back to after a film, whether a switch is needed) must see what was asked.
     */
    override val currentCanvas: Canvas?
        get() = asked?.takeIf { SystemClock.uptimeMillis() < it.until }?.canvas ?: Canvas.of(_state.value.displayMode)

    /**
     * The canvas of the newest [setCanvas] call and until when (uptime ms) it is trusted at most.
     * [sent]: its command went out, and the read once that has settled ends it ([readState]).
     */
    private class Asked(val canvas: Canvas, val until: Long, val sent: Boolean = false)
    /** Counts the [setCanvas] calls (under [askedLock]): only the newest one is sent. */
    @Volatile private var canvasTurn = 0
    @Volatile private var asked: Asked? = null
    private val canvasAsked: Canvas? get() = asked?.canvas

    /** Size and refresh rate of the display the glasses show up as on the phone; [height] 0 when not known. */
    data class Shown(val width: Int, val hz: Float, val height: Int = 0) {
        override fun toString() = (if (height > 0) "${width}x$height" else "$width wide") + " @${"%.0f".us(hz)} Hz"
    }

    /**
     * The display the glasses show up as on the phone, or null when unknown. The cross-check for the
     * mode read back: seen on the Beast (fw 20.0.01.025), the read-back stuck at 1920x1200 @120 Hz while
     * the display was 3840 wide, or 1920 wide at 60 Hz. Trusting it re-sent the mode at every session
     * start, each re-plug started the session again, and the queue of commands held the worker for
     * up to a minute; or it left the glasses at 60 Hz for good.
     */
    @Volatile var displayShown: () -> Shown? = { null }

    /**
     * Whether the read-back is checked against [displayShown]: only on the model where the stale
     * read-back was seen (the Beast). It offers one display mode at a time, so the phone always shows
     * the mode the glasses are in; a model that offers several (60 Hz for a 120 Hz code) would fail
     * the check with a true read-back, and every link opened would re-plug the display twice.
     */
    @Volatile private var checkReadBack = false

    /** [displayShown] where the read-back is checked ([checkReadBack]), else null: no check. */
    private fun shownForCheck(): Shown? = if (checkReadBack) shownNow() else null

    /**
     * Debug builds (diag `loop:unshown`): display modes that count as not shown by the phone, with what
     * it shows in their place (null: no display). The glasses and the display do switch.
     */
    @Volatile var simulatedUnshown: Map<Int, Shown?> = emptyMap()

    /** [displayShown], or what [simulatedUnshown] puts in its place for the mode last sent. */
    private fun shownNow(): Shown? {
        val simulated = simulatedUnshown
        return if (preferredDisplayMode in simulated) simulated[preferredDisplayMode] else displayShown()
    }

    /**
     * The display mode, from the glasses but checked against the phone's display ([trustedMode]).
     * Worker thread only.
     */
    private fun readDisplayMode(read: Int = link.nativeGetDisplayMode(), shown: Shown? = shownForCheck()): Int {
        if (trustedMode(read, preferredDisplayMode, shown) == read) return read
        if (read != lastImplausibleRead) {
            log("glasses report ${Viture.nativeDisplayModeName(read)} on a display $shown; " +
                "taking ${Viture.nativeDisplayModeName(preferredDisplayMode)}")
        }
        lastImplausibleRead = read
        return preferredDisplayMode
    }
    private var lastImplausibleRead = 0

    /**
     * Sends [mode]; when [stale] (the glasses report [mode] while the display shows something else),
     * sends another code of the same canvas first: the Beast ignores a mode it believes it is in
     * (seen: 0x36 sent on a display 3840 wide changed nothing for 40 s; 0x34 re-plugged in 1.3 s).
     * Once per mode until [forgetModeTries] ([ModeTries]): seen on the Beast, after such a stall even
     * the detour left them at 60 Hz until they were plugged in again, and every try re-plugs the
     * display (and restarts the session). Worker thread only.
     */
    private fun sendDisplayModeAcross(mode: Int, stale: Boolean): Int {
        val other = Canvas.of(mode)?.sibling(mode)
        if (stale && other != null && modeTries.takeDetour(mode)) {
            log("glasses report ${Viture.nativeDisplayModeName(mode)} already but the display is ${shownNow()}; " +
                "sending ${Viture.nativeDisplayModeName(other)} first")
            sendDisplayMode(other)
        }
        return sendDisplayMode(mode)
    }

    /** What session starts already sent. Changed on the worker only. */
    private val modeTries = ModeTries()

    /**
     * [applyStandardMode] sent a mode and, after the settle time, the phone's display shows its
     * width at another refresh rate: (glasses model, mode, display). Once until [forgetModeTries], on
     * the worker; the session counts it once per plug-in.
     */
    @Volatile var onModeNotShown: ((model: String, mode: Int, shown: Shown) -> Unit)? = null

    /** The phone's display shows the mode the glasses are in: (glasses model, mode). On the worker. */
    @Volatile var onModeShown: ((model: String, mode: Int) -> Unit)? = null

    /**
     * The glasses were unplugged, or the user tapped Start or Connect: a mode that was not shown,
     * or that got its detour, is tried again once.
     */
    fun forgetModeTries() = worker.post { modeTries.forget(); wideTries.forget() }

    /** For diag `loop`: what the mode tries hold now. */
    fun modeTriesDiag(): String = "${modeTries.describe()}; wide modes not shown since the plug-in: ${wideTries.describe()}"

    // ---- A 3840-wide mode the phone does not show (#199) ------------------------------------------

    /** Changed on the worker only. */
    private val wideTries = WideTries()

    /** This phone showed (glasses model, mode) before: a miss is the glasses' (a stalled switch), not the phone's. */
    @Volatile var modeKnown: (model: String, mode: Int) -> Boolean = { _, _ -> false }

    /** This phone is remembered not to show (glasses model, mode). */
    @Volatile var modeBlocked: (model: String, mode: Int) -> Boolean = { _, _ -> false }

    /** A 3840-wide mode was sent and the phone did not show it; [shown] null: no display came back. On the worker. */
    @Volatile var onWideNotShown: ((model: String, mode: Int, shown: Shown?) -> Unit)? = null

    /** The phone shows no mode of [Canvas]: the glasses go to Standard next. On the worker. */
    @Volatile var onWideGivenUp: ((Canvas) -> Unit)? = null

    private class WideWatch(val canvas: Canvas, val mode: Int, val turn: Int, var sentAt: Long, var absentSince: Long = 0L)
    /** The 3840-wide mode whose picture is waited for. Worker thread only. */
    private var wideWatch: WideWatch? = null
    private val wideCheck = Runnable { checkWide() }

    private fun pickWide(canvas: Canvas): Int? {
        val model = _state.value.marketName
        return wideTries.pick(canvas) { modeBlocked(model, it) }
    }

    /** The glasses are in [current], a mode of [canvas], and a better one is left to try. */
    private fun betterWide(canvas: Canvas, current: Int): Boolean {
        val model = _state.value.marketName
        return checkReadBack && wideTries.better(canvas, current) { modeBlocked(model, it) }
    }

    /** [mode] of [canvas] was sent at [sentAt]: looks from the settle time on whether the phone shows it. Worker thread only. */
    private fun watchWide(canvas: Canvas, mode: Int, sentAt: Long = SystemClock.uptimeMillis()) {
        worker.removeCallbacks(wideCheck)
        wideWatch = null
        if (!checkReadBack || mode !in canvas.wideCodes) return
        wideWatch = WideWatch(canvas, mode, canvasTurn, sentAt)
        worker.postDelayed(wideCheck, MODE_SETTLE_MS)
    }

    private fun checkWide() {
        val w = wideWatch ?: return
        // Another canvas, or this one again, was asked for since; or a probe holds a mode.
        if (w.turn != canvasTurn || preferredDisplayMode != w.mode || probing) { wideWatch = null; return }
        val now = SystemClock.uptimeMillis()
        if (findGlasses() == null) {
            // Unplugged, or enumerated again for the switch: says nothing about the phone. Back within
            // [ABSENT_MS] the display gets its whole time again; later a session start looks anew.
            if (w.absentSince == 0L) w.absentSince = now
            if (now - w.absentSince >= ABSENT_MS) { wideWatch = null; return }
            worker.postDelayed(wideCheck, WIDE_CHECK_MS)
            return
        }
        if (w.absentSince != 0L) { w.absentSince = 0L; w.sentAt = now }
        val shown = shownNow()
        val since = now - w.sentAt
        when (WideTries.verdict(w.mode, shown, since)) {
            WideTries.Verdict.Wait -> worker.postDelayed(wideCheck, WIDE_CHECK_MS)
            WideTries.Verdict.Shown -> {
                wideWatch = null
                log("Glasses canvas ${w.canvas.label}: the phone shows $shown")
                onModeShown?.invoke(_state.value.marketName, w.mode)
            }
            WideTries.Verdict.NotShown -> {
                wideWatch = null
                log("Glasses canvas ${w.canvas.label}: ${Viture.nativeDisplayModeName(w.mode)} not shown ${since / 1000} s after it was sent; the display is ${shown ?: "gone"}")
                wideNotShown(w.canvas, w.mode, shown)
            }
        }
    }

    /**
     * The phone does not show [mode]: the next mode of [canvas] is sent, or Standard when none is
     * left. A mode this phone showed before is sent once more first, by way of another code (the
     * glasses ignore a mode they believe they are in). Worker thread only.
     */
    private fun wideNotShown(canvas: Canvas, mode: Int, shown: Shown?) {
        val model = _state.value.marketName
        if (modeKnown(model, mode) && modeTries.detourLeft(mode)) { sendInstead(canvas, canvasTurn, again = mode); return }
        wideTries.failed(mode)
        onWideNotShown?.invoke(model, mode, shown)
        sendInstead(canvas, canvasTurn)
    }

    /**
     * Sends [again], else the next mode of [canvas], else Standard. A wide mode the glasses refuse is
     * passed over; Standard is tried [STANDARD_TRIES] times. Any newer [setCanvas] ([turn]) ends it.
     */
    private fun sendInstead(canvas: Canvas, turn: Int, again: Int? = null, tries: Int = STANDARD_TRIES): Unit = runWhenConnected {
        if (turn != canvasTurn) return@runWhenConnected
        val next = again ?: pickWide(canvas)
        val to = next ?: standardDisplayMode()
        val r = if (again != null) sendDisplayModeAcross(to, stale = true) else sendDisplayMode(to)
        report("native_set_display_mode(${Viture.nativeDisplayModeName(to)})", r)
        if (r != Viture.SUCCESS) {
            if (next != null) { wideTries.failed(next); sendInstead(canvas, turn) }
            else if (tries > 1) worker.postDelayed({ sendInstead(canvas, turn, tries = tries - 1) }, 1_500L)
            return@runWhenConnected
        }
        // Before the re-plug restarts the session: what it starts as follows from this.
        if (next == null) onWideGivenUp?.invoke(canvas)
        modeTries.askedByHand()
        preferredDisplayMode = to
        onPreferredDisplayModeChanged?.invoke(to)
        val on = Canvas.of(to) ?: canvas
        synchronized(askedLock) { if (turn == canvasTurn) asked = Asked(on, SystemClock.uptimeMillis() + CANVAS_SENT_MS, sent = true) }
        refreshAll() // once it has settled
        log("Glasses canvas -> ${on.label} (${Viture.nativeDisplayModeName(to)}) instead; expect a display re-plug")
        if (next != null) watchWide(canvas, to)
    }

    /**
     * For a session start: the mode of the 3840-wide canvas to keep. The one the glasses are in when
     * the phone shows it and no better one is left to try, else the next to try; with none left,
     * Standard. Worker thread only.
     */
    private fun settleWidePreference(current: Int, shown: Shown?) {
        val canvas = Canvas.of(preferredDisplayMode) ?: return
        if (!checkReadBack || preferredDisplayMode !in canvas.wideCodes || wideWatch != null || probing) return
        if (current in canvas.wideCodes && fitsDisplay(current, shown) && !betterWide(canvas, current)) { preferredDisplayMode = current; return }
        val next = pickWide(canvas)
        if (next == null) onWideGivenUp?.invoke(canvas)
        val to = next ?: standardDisplayMode()
        if (to == preferredDisplayMode) return
        log("standard mode: ${Viture.nativeDisplayModeName(to)} instead of ${Viture.nativeDisplayModeName(preferredDisplayMode)}")
        preferredDisplayMode = to
        if (next == null) onPreferredDisplayModeChanged?.invoke(to)
    }

    /** Uptime of the last display-mode command, 0 for none or a refused one. Written on the worker thread only. */
    @Volatile private var modeSentAt = 0L
    /** A display mode was sent and not read back since. Worker thread only. */
    private var modeUnread = false

    /**
     * Sends a display-mode command once the one before it has settled. The glasses re-plug the
     * display for every mode change and lose or misread a command that arrives while they do
     * (seen on the Beast: a command 2.0 s after another was dropped, one 2.4 s after was taken;
     * overlapping canvas commands left it in a canvas nobody asked for). Blocks the
     * worker for up to [MODE_SETTLE_MS]. Worker thread only.
     */
    private fun sendDisplayMode(mode: Int): Int {
        awaitModeSettled()
        val r = link.nativeSetDisplayMode(mode)
        modeSentAt = if (r == Viture.SUCCESS) SystemClock.uptimeMillis() else 0L // refused: nothing is switching
        if (r == Viture.SUCCESS) modeUnread = true
        return r
    }

    /** Waits out the switch a display-mode command started; after it the mode read back is true again. Worker thread only. */
    private fun awaitModeSettled() {
        val wait = modeSentAt + MODE_SETTLE_MS - SystemClock.uptimeMillis()
        if (wait > 0) {
            log("display mode: waiting $wait ms for the previous switch to settle")
            Thread.sleep(wait)
        }
    }

    /**
     * Changes the refresh preference and, when the standard canvas is in use, applies it live.
     * The display re-plugs within 1.5 s; the display-mode callback confirms the mode 2.5–3 s after
     * the command.
     */
    override fun setPrefer120Hz(on: Boolean) {
        prefer120Hz = on
        if (Canvas.of(preferredDisplayMode) != Canvas.Standard) return
        val target = standardDisplayMode()
        if (preferredDisplayMode == target) return
        preferredDisplayMode = target
        // No glasses on USB: the preference is applied by the next session start instead.
        if (findGlasses() == null) return
        runWhenConnected {
            if (link.nativeGetMode() != Viture.MODE_NATIVE) return@runWhenConnected
            awaitModeSettled()
            // The preference was flipped back while this waited: nothing to send.
            if (preferredDisplayMode != target) return@runWhenConnected
            val r = sendDisplayMode(target)
            modeTries.askedByHand()
            report("native_set_display_mode(${Viture.nativeDisplayModeName(target)})", r)
            log("refresh: ${Viture.nativeDisplayModeName(target)}: ${Viture.describe(r)}")
            refreshAll()
        }
    }

    /** Result of a Diagnostics display-mode probe: (code, accepted by the firmware). */
    var onProbeResult: ((Int, Boolean) -> Unit)? = null

    /** True while a probed display mode is held; [applyStandardMode] leaves the display mode alone. */
    @Volatile var probing: Boolean = false
        private set

    private val waiting = WaitingCommands(COMMAND_WAIT_MS) { SystemClock.elapsedRealtime() } // counts the phone's sleep too
    /** IMU stream currently open on the worker (-1 none), so teardown can close it first. */
    private var imuOpenMode = -1

    /** Head tracking by the app ([openImu]): what was asked for, from [openImu] to [closeImu]. */
    private class HostImu(val hz: Int, val sink: ImuSink, val onStopped: ((UiText) -> Unit)?)
    private val hostImuRef = java.util.concurrent.atomic.AtomicReference<HostImu?>()
    private val hostImu: HostImu? get() = hostImuRef.get()
    /** Worker thread only: the request whose stream is open now; null when none is, or a diag's is. */
    private var hostImuOpen: HostImu? = null
    /** The DoF that [openImu] turned off, kept on disk until it is put back ([restoreDofLocked]). */
    private val hostImuPrefs by lazy { context.getSharedPreferences("glasses_host_imu", Context.MODE_PRIVATE) }

    private val idleRelease = Runnable {
        if (releaseWhenIdle && _state.value.phase == Phase.Connected && !probing && imuOpenMode < 0) {
            log("Glasses link idle; releasing USB")
            teardownLocked()
            _state.update { it.copy(phase = Phase.Disconnected, lastError = null, nativeMode = -1) }
        }
    }

    /**
     * Runs [action] on the worker with an open link, connecting first if needed. [dropped] is called
     * instead when it will not run: the link did not open in time ([waitMs], or [COMMAND_WAIT_MS]),
     * the glasses were unplugged or let go, or the user refused the USB permission ([WaitingCommands]).
     */
    fun runWhenConnected(dropped: () -> Unit = {}, waitMs: Long? = null, action: () -> Unit) {
        worker.removeCallbacks(idleRelease)
        when (_state.value.phase) {
            Phase.Connected -> worker.post { action(); scheduleIdleRelease() }
            else -> {
                waiting.add(dropped, waitMs, action)
                // The link may have opened, and run what waited, just before this one was added.
                if (_state.value.phase == Phase.Connected) worker.post { drainPending() } else connect()
            }
        }
    }

    private fun scheduleIdleRelease() {
        worker.removeCallbacks(idleRelease)
        if (releaseWhenIdle) worker.postDelayed(idleRelease, IDLE_RELEASE_MS)
    }

    /**
     * Drops the queued actions (the link will not open for them) and the canvas asked for: its
     * command was among them, and [currentCanvas] must not give it until [CANVAS_ASKED_MS] runs out.
     */
    private fun dropPending() {
        waiting.clear()
        asked = null
        hostImuLinkFailed()
    }

    /**
     * The link did not open: a head tracking request that waited for it ([openImu]) goes with the
     * other queued actions, and its owner is told. Otherwise it would stay armed and turn the DoF off
     * at some later connect, for a caller that had long given up. Any thread.
     */
    private fun hostImuLinkFailed() {
        val want = hostImuRef.getAndSet(null) ?: return
        log("Host IMU: not started (the glasses' control link did not open)")
        runCatching { want.onStopped?.invoke(UiText(R.string.link_not_open)) }
    }

    private fun logDropped(n: Int, why: String) { if (n > 0) log("connect: $n waiting command(s) for the glasses dropped: $why") }

    private fun drainPending() {
        waiting.take().forEach { it() }
        scheduleIdleRelease()
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    val device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java) ?: return
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    // De-duplicate: only act on the grant we are waiting for, once.
                    if (pendingPermissionFor != device.deviceName) return
                    // Before the request is closed: a waiter that sees it closed must also see the answer.
                    permissionDenied = !granted
                    pendingPermissionFor = null
                    if (granted) open(device) else {
                        // The user may allow it much later: a session sends its mode again then, and a
                        // canvas waits as long as it is trusted (a film waits for it).
                        logDropped(waiting.refused(), "the USB permission was refused")
                        hostImuLinkFailed()
                        log("USB permission denied for ${device.productName}")
                        _state.update { it.copy(phase = Phase.Disconnected, lastError = UiText(R.string.link_denied)) }
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    val device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java) ?: return
                    log("USB attached: ${device.productName} ${device.vendorId.toString(16)}:${device.productId.toString(16)} (${device.deviceName})")
                    if (device.vendorId == Viture.VENDOR_ID && isKnownProduct(device.productId)) {
                        log("VITURE USB device attached (pid 0x${device.productId.toString(16)})")
                        _usbPresent.value = true
                        if (autoConnect) connect(device)
                    }
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    val device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java) ?: return
                    log("USB detached: ${device.productName} ${device.vendorId.toString(16)}:${device.productId.toString(16)} (${device.deviceName})")
                    if (device.deviceName == _state.value.device?.deviceName) {
                        log("Glasses USB detached")
                        disconnect()
                    }
                    if (device.vendorId == Viture.VENDOR_ID) {
                        _usbPresent.value = findGlasses() != null
                        // A refusal was for that plug: the next one asks anew.
                        if (!_usbPresent.value) permissionDenied = false
                    }
                }
            }
        }
    }

    fun attach() {
        if (receiverRegistered) return
        // Our own permission result is app-private; the attach/detach broadcasts come from the system.
        context.registerReceiver(receiver, IntentFilter(ACTION_USB_PERMISSION), Context.RECEIVER_NOT_EXPORTED)
        val system = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        context.registerReceiver(systemReceiver, system, Context.RECEIVER_EXPORTED)
        receiverRegistered = true
        _usbPresent.value = findGlasses() != null
        if (GlassesBridge.available) {
            // libglasses' own log lines (firmware rejections such as "Report message not supported").
            GlassesBridge.logListener = { level, tag, message -> log("sdk/$tag${if (level == Viture.LOG_ERROR) " ERROR" else ""}: $message") }
            GlassesBridge.installLogHook()
        }
    }

    /** 0 off, 1 errors, 2 info, 3 debug. Debug is noisy; meant for a verification session. */
    fun setSdkLogLevel(level: Int) { if (GlassesBridge.available) GlassesBridge.setLogLevel(level.coerceIn(Viture.LOG_NONE, Viture.LOG_DEBUG)) }

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) = receiver.onReceive(ctx, intent)
    }

    fun detach() {
        if (receiverRegistered) {
            context.unregisterReceiver(receiver)
            context.unregisterReceiver(systemReceiver)
            receiverRegistered = false
        }
        link.stateListener = null
        if (GlassesBridge.available) GlassesBridge.logListener = null
    }

    /** Any attached VITURE control device (VID 0x35CA) known to the SDK. */
    override fun findGlasses(): UsbDevice? = usb.deviceList.values.firstOrNull {
        it.vendorId == Viture.VENDOR_ID && isKnownProduct(it.productId)
    }

    /** Starts the permission flow (or opens directly if already permitted). Idempotent. */
    override fun connect() = connect(findGlasses())

    fun connect(device: UsbDevice?) {
        if (device == null) {
            log("connect: no VITURE control device on USB yet")
            _state.update { it.copy(phase = Phase.Disconnected, lastError = UiText(R.string.link_no_glasses)) }
            return
        }
        val cur = _state.value
        if (cur.phase == Phase.Connected && cur.device?.deviceName == device.deviceName) return
        if (!linkAllowed()) {
            if (!refusedLogged) log("connect: the glasses are in use by another XR Buddy build; not opening the link")
            refusedLogged = true
            dropPending()
            return
        }
        refusedLogged = false
        if (cur.phase == Phase.Connecting) return
        if (pendingPermissionFor == device.deviceName) { log("connect: still waiting for USB permission"); return }
        // Left from a try that failed, or from when no glasses were on USB. Not later than here: the
        // user may take their time for the permission, and what they asked for still counts then.
        logDropped(waiting.dropOld(), "asked for too long ago")

        if (usb.hasPermission(device)) {
            open(device)
        } else {
            pendingPermissionFor = device.deviceName
            permissionDenied = false
            _state.update { it.copy(phase = Phase.WaitingPermission, device = device) }
            worker.post { grantOrAsk(device, again = false) }
        }
    }

    override val permissionPending: Boolean get() = pendingPermissionFor != null

    /** The last USB permission request was refused; a new request (Connect) clears it. */
    @Volatile override var permissionDenied = false
        private set

    override val controlUnavailable: UiText? get() = when {
        _state.value.phase == Phase.Connected -> null
        !_usbPresent.value -> UiText(R.string.link_replug)
        !linkAllowed() -> UiText(R.string.link_other_build)
        pendingPermissionFor != null -> UiText(R.string.link_allow_on_phone)
        permissionDenied -> UiText(R.string.link_allow)
        else -> null
    }

    override fun askPermissionAgain() {
        val device = findGlasses() ?: run { log("connect: no VITURE glasses on USB to ask permission for"); return }
        if (pendingPermissionFor == null) { connect(device); return }
        if (pendingPermissionFor != device.deviceName) {
            // The open request is for a device name that is gone (a re-plug renamed it): start anew.
            log("connect: the USB permission request was for ${pendingPermissionFor}; asking for ${device.deviceName}")
            pendingPermissionFor = null
            connect(device)
            return
        }
        // Granted meanwhile (the old dialog answered, its broadcast missed, or the shell now ready):
        // open the link. A new request shows a new dialog on top. An old one left behind does no harm:
        // once this one is answered no request is open, and the receiver ignores a later answer to it.
        worker.post { grantOrAsk(device, again = true) }
    }

    /**
     * For the open permission request: grants through the shell, else shows the system dialog. While
     * the shell is coming ([shellComing]) the dialog waits for it, up to [SHELL_WAIT_MS]; the app asks
     * again ([askPermissionAgain]) as soon as the shell is ready, which ends the wait. On the worker:
     * the grant is a binder call into the shell's process. Worker thread only.
     */
    private fun grantOrAsk(device: UsbDevice, again: Boolean) = tryGrant(device, ++permissionTry, 0L, again)

    private fun tryGrant(device: UsbDevice, token: Int, waitedMs: Long, again: Boolean) {
        if (token != permissionTry || pendingPermissionFor != device.deviceName) return
        val granted = grantThroughShell(device)
        if (usb.hasPermission(device)) {
            pendingPermissionFor = null
            open(device)
            return
        }
        if (granted == null && waitedMs < SHELL_WAIT_MS && shellComing()) {
            if (waitedMs == 0L) log("connect: the shell service is starting; the USB permission dialog waits for it")
            worker.postDelayed({ tryGrant(device, token, waitedMs + SHELL_POLL_MS, again) }, SHELL_POLL_MS)
            return
        }
        if (granted == null && grantPermission != null) log("connect: USB permission through the shell: shell not ready")
        if (again) log("connect: asking again for USB permission (the last dialog was not answered)")
        usb.requestPermission(device, permissionIntent())
    }

    /**
     * Asks [grantPermission] for the USB permission when it is not held; logs what happened. Returns
     * the shell's answer, null when the shell is not ready (logged by the caller) or no grant is set.
     */
    private fun grantThroughShell(device: UsbDevice): String? {
        if (usb.hasPermission(device)) return "ok"
        val grant = grantPermission ?: return null
        val r = runCatching { grant(device) }.getOrElse { "failed: $it" } ?: return null
        log("connect: USB permission through the shell: $r")
        return r
    }

    private fun permissionIntent(): PendingIntent = PendingIntent.getBroadcast(
        context, 0,
        Intent(ACTION_USB_PERMISSION).setPackage(context.packageName),
        PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun open(device: UsbDevice) {
        // Only reached with the permission held (granted here, or by the system's prompt on plug-in).
        permissionDenied = false
        _state.update { it.copy(phase = Phase.Connecting, device = device, lastError = null) }
        worker.post {
            // Checked again here: the other XR Buddy build may have taken the glasses since connect()
            // asked, and its hand-over (closeIfRefusedAndWait) runs on this thread too.
            if (!linkAllowed()) {
                log("connect: the glasses are in use by another XR Buddy build; not opening the link")
                dropPending()
                _state.update { it.copy(phase = Phase.Disconnected) }
                return@post
            }
            try {
                // Still open to the device before this one: its reader must end too.
                if (connection != null) teardownLocked()
                val conn = usb.openDevice(device) ?: throw IllegalStateException("openDevice returned null")
                connection = conn
                val pid = device.productId
                checkReadBack = VitureModel.of(pid)?.name == "Beast"
                link = chooseLink(pid)
                link.stateListener = ::onDeviceState
                link.open(device, conn)
                plan.opened(pid)
                _capabilities.value = VitureModel.of(pid)?.let { m ->
                    // The SDK bridge has no bypass display-mode setter: models without native mode can't switch canvas through it.
                    m.capabilities(camera = m.native, imuStream = Viture.imuRateCode(HOST_IMU_MAX_HZ) { link.supportsImuFrequency(pid, Viture.IMU_MODE_RAW, it) } >= 0).let { if (link is SdkLink && !m.native) it.copy(canvases = emptySet()) else it }
                } ?: GlassesCapabilities.VITURE_BEAST.copy(hostImu = false) // a model not in the table: its sensor's axes are unknown

                val supportsNative = link.supportsNativeDof(pid)
                val name = link.marketName(pid)
                val fw = link.glassesVersion()
                val type = link.deviceType()
                val sn = link.snHash()
                log("Glasses connected (${link.kind}): $name pid=0x${pid.toString(16)} fw=$fw sdk=${link.sdkVersion} type=$type nativeDof=$supportsNative sn=${if (sn.isEmpty()) "n/a" else "read"}")
                _state.update {
                    it.copy(
                        // The device again: a disconnect that ran between connect() and here has cleared it,
                        // and an unplug is told by it.
                        phase = Phase.Connected, device = device, marketName = name, firmware = fw,
                        sdkVersion = link.sdkVersion, deviceType = type, snHash = sn,
                        supportsNativeDof = supportsNative, wearStatus = -1,
                    )
                }
                // The app's head tracking comes back with the link; a DoF that a dead process left
                // off is put back.
                if (hostImu != null) openHostImuLocked() else restoreDofLocked()
                // At once, before the commands that waited: one of them may switch the display mode, and
                // the next read then comes only when that has settled. It is the one the head tracking asked for.
                worker.removeCallbacks(refresh)
                readState()
                drainPending()
            } catch (t: Throwable) {
                log("Glasses connect failed: ${t.message}")
                hostImuLinkFailed()
                teardownLocked()
                _state.update { it.copy(phase = Phase.Error, lastError = UiText(R.string.link_failed, t.message ?: t.toString())) }
            }
        }
    }

    fun disconnect() {
        pendingPermissionFor = null
        logDropped(waiting.clear(), "the glasses are gone")
        asked = null
        worker.post {
            teardownLocked()
            _state.value = State()
        }
    }

    /**
     * For a hand-over to another process, which opens the glasses once this returns: on the worker,
     * closes the link if [linkAllowed] now refuses it, and waits for that, at most [timeoutMs].
     * Decided on the worker, so a link opened or claimed for a session meanwhile is judged as it
     * stands. True when a link was closed, false when there was none to close or it is allowed,
     * null when the worker didn't get to it in time. Not on the worker thread.
     */
    fun closeIfRefusedAndWait(timeoutMs: Long): Boolean? {
        check(android.os.Looper.myLooper() != thread.looper) { "closeIfRefusedAndWait on the worker" }
        val done = java.util.concurrent.CountDownLatch(1)
        var closed = false
        worker.post {
            try {
                if (_state.value.phase != Phase.Disconnected && !linkAllowed()) {
                    pendingPermissionFor = null
                    dropPending()
                    teardownLocked()
                    _state.value = State()
                    closed = true
                }
            } finally {
                done.countDown()
            }
        }
        return if (done.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)) closed else null
    }

    /** Closes the link and opens it again (picking the link anew), in order on the worker. */
    fun reconnect() {
        pendingPermissionFor = null
        asked = null
        worker.post {
            teardownLocked()
            _state.value = State()
            android.os.Handler(android.os.Looper.getMainLooper()).post { connect() }
        }
    }

    /** Worker thread only. Closes any IMU stream first: the SDK wants close_imu before stop(). */
    private fun teardownLocked() {
        closeImuLocked("the link to the glasses closed: unplugged, or let go")
        runCatching { link.close() }
        connection?.close()
        connection = null
    }

    /**
     * Diag: opens the raw stream and leaves it open, so that other commands can run beside it.
     * [imuStreamStop] closes it and logs what arrived. Unlike [imuTest] it does not hold the worker.
     */
    fun imuStreamStart(freq: Int) = runWhenConnected {
        if (imuOpenMode >= 0) closeImuLocked("a diag took the stream")
        val stats = ImuStats(Viture.imuHz(freq))
        link.rawListener = RawImuListener { d, ts, _ -> stats.add(d, ts) }
        val open = link.openRawStream(freq)
        if (open == Viture.SUCCESS) {
            imuOpenMode = Viture.IMU_MODE_RAW
            streamStats = stats
            streamSince = SystemClock.uptimeMillis()
        } else link.rawListener = null
        log("IMU stream @${Viture.imuHz(freq)} Hz on ${link.kind}: open=${Viture.describe(open)}")
    }

    /** Diag: logs the HID link's next [reports] reports byte for byte ([HidLink.tapLeft]). */
    fun hidTap(reports: Int) = runWhenConnected {
        (link as? HidLink)?.let { it.tapLeft = reports } ?: log("HID tap: needs the HID link (diag glasses:link:hid)")
    }

    fun imuStreamStop() = runWhenConnected {
        val stats = streamStats ?: run { log("IMU stream: none open"); return@runWhenConnected }
        val ms = SystemClock.uptimeMillis() - streamSince
        val close = closeImuLocked()
        log("IMU stream on ${link.kind}: close=${Viture.describe(close)} samples=${stats.count} in $ms ms")
        stats.summary().forEach(log)
        if (hostImu != null) openHostImuLocked() // the diag took the stream from the app's head tracking
    }

    private var streamStats: ImuStats? = null
    private var streamSince = 0L

    /** The newest raw sample of [imuTestLocked], kept as it came so that no text is built per sample. */
    @Volatile private var lastRaw: FloatArray? = null
    @Volatile private var lastRawTs = 0L
    @Volatile private var lastRawVsync = 0L

    /** [why]: what ended the app's head tracking stream, if it is the one open, for its log and report (#117). */
    private fun closeImuLocked(why: String = "asked to stop"): Int {
        val mode = imuOpenMode
        streamStats = null // whoever closes the stream ends the diag's run with it
        hostImuOpen = null
        streamAxes = null
        val watch = hostImuWatch
        hostImuWatch = null
        if (mode < 0) return Viture.SUCCESS
        imuOpenMode = -1
        link.poseListener = null
        link.rawListener = null
        return runCatching {
            if (mode == Viture.IMU_MODE_POSE) link.closePoseStream() else link.closeRawStream()
        }.getOrDefault(Viture.ERROR_UNKNOWN).also {
            // After the listener is gone and the stream is closed: the totals have every sample.
            watch?.let { w ->
                w.end(why)
                // The start's replies and first reports were logged 2 s after it: not again.
                runCatching { link.streamDiag() }.getOrDefault(emptyList()).filterNot { it.startsWith("  start:") || it.startsWith("  report:") }.forEach(log)
                keepHostImuReport(w, why)
            }
        }
    }

    private fun check(code: Int, what: String) {
        if (code != Viture.SUCCESS) throw IllegalStateException("$what failed: ${Viture.describe(code)}")
    }

    /** Values the glasses reported since the read in progress began ([GlassesReading.into]). */
    private val reported: MutableSet<Int> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private val plan = ReadPlan(MODE_SETTLE_MS)

    /** When the display mode sent last has settled; 0 for none. */
    private val modeSettledAt: Long get() = modeSentAt.let { if (it == 0L) 0L else it + MODE_SETTLE_MS }

    private val refresh: Runnable = object : Runnable {
        override fun run() {
            if (_state.value.phase != Phase.Connected) return
            // A display mode sent since this was asked for: wait for that one too.
            val due = plan.due(0L, modeSettledAt)
            if (due > SystemClock.uptimeMillis()) { worker.removeCallbacks(this); worker.postAtTime(this, due) } else readState()
        }
    }

    /**
     * Re-reads every value we display, soon: not before a display mode sent last has settled, as the
     * glasses lose commands while they switch, nor before the second read of a try with no reply
     * ([ReadPlan]). Any number of calls until then give one read (#253). Any thread.
     */
    fun refreshAll() {
        worker.removeCallbacks(refresh)
        worker.postAtTime(refresh, plan.due(SystemClock.uptimeMillis(), modeSettledAt))
    }

    /** Reads of every value since the app started, and the time the last one took ([logInfo]). Worker thread only. */
    private var reads = 0
    private var lastReadMs = 0L

    /** Worker thread only: reads every value now, into the state. A second read follows when the glasses did not reply. */
    private fun readState(): GlassesReading {
        val t = SystemClock.uptimeMillis()
        val second = plan.isSecond(t)
        reported.clear()
        val read = GlassesReading.of(link, _state.value.supportsNativeDof, stopAtSilence = !second, last = plan.last) { readDisplayMode() }
        val now = SystemClock.uptimeMillis()
        reads++; lastReadMs = now - t
        // The mode from before a switch must not pass for the one the glasses are in.
        var modeLost = false
        if (t >= modeSettledAt) {
            if ((read[GlassesValue.DisplayMode] ?: -1) >= 0) {
                modeUnread = false
                // Before the state, whose collectors look at [currentCanvas].
                synchronized(askedLock) { if (asked?.sent == true) asked = null }
            } else modeLost = modeUnread
        }
        _state.update { read.into(it, reported).let { s -> if (modeLost) s.copy(displayMode = -1) else s } }
        // A read during a switch (a link that opened again in the middle of it) may still have the old mode.
        if (plan.done(now, second, read.silent, read.answered) || t < modeSettledAt) refreshAll()
        return read
    }

    /**
     * Switches the canvas (Standard 1920x1200, UltraWide or 3D SBS 3840x1200). This is a
     * DisplayPort renegotiation, so the display disappears and comes back (the session restarts).
     * Falls back to the 1080-line variant if the firmware refuses the 1200-line code.
     */
    override fun setCanvas(canvas: Canvas) {
        // From now on this is the canvas to count on; the command may wait for a switch in flight.
        val request = Asked(canvas, SystemClock.uptimeMillis() + CANVAS_ASKED_MS)
        val turn = synchronized(askedLock) { asked = request; ++canvasTurn }
        runWhenConnected(dropped = { canvasDropped(canvas, turn) }, waitMs = CANVAS_ASKED_MS) {
            if (_state.value.phase != Phase.Connected) { forgetAsked(canvas); return@runWhenConnected }
            awaitModeSettled()
            // Several calls can queue up behind a switch (a film opened and closed again at once):
            // only the newest counts, and none is needed when the glasses are already there.
            if (canvasAsked != canvas) { log("Glasses canvas -> ${canvas.label} skipped: ${canvasAsked?.label} was asked for since"); return@runWhenConnected }
            // An older call for this same canvas is not sent either: during the re-plug of the
            // first one the glasses don't report the canvas yet, so each one re-plugged them again (#90).
            if (turn != canvasTurn) { log("Glasses canvas -> ${canvas.label} skipped: asked for again since"); return@runWhenConnected }
            // The raw read-back: the plausibility check in [readDisplayMode] leans on the mode last sent,
            // and that is not where a new canvas stands; a code that does not fit the display is sent.
            val now = link.nativeGetDisplayMode()
            if (Canvas.of(now) == canvas && fitsDisplay(now, shownForCheck()) && !betterWide(canvas, now)) {
                log("Glasses canvas -> ${canvas.label}: already there")
                // They may have got there on their own (their buttons, a command taken late): this is
                // now the mode to keep, as if it had been sent, or the next session start reverts it.
                if (now != preferredDisplayMode) {
                    preferredDisplayMode = now
                    onPreferredDisplayModeChanged?.invoke(now)
                }
                _state.update { it.copy(displayMode = now) }
                forgetAsked(canvas)
                // The display may be away for the switch an earlier call sent: still to be seen.
                if (shownForCheck() == null) watchWide(canvas, now)
                refreshAll()
                return@runWhenConnected
            }
            // The glasses pan UltraWide with head tracking: it only works in Anchor.
            if (canvas == Canvas.UltraWide && link.nativeGetDof() != Viture.DOF_3) {
                log("UltraWide needs Anchor; switching head tracking to Anchor first")
                if (report("native_set_dof", link.nativeSetDof(Viture.DOF_3))) _state.update { it.copy(dof = Viture.DOF_3) }
            }
            val picked = if (checkReadBack && canvas.wideCodes.isNotEmpty()) pickWide(canvas) else canvas.code(prefer120Hz)
            if (picked == null) {
                log("Glasses canvas -> ${canvas.label} not sent: this phone did not show it")
                onWideGivenUp?.invoke(canvas)
                forgetAsked(canvas)
                return@runWhenConnected
            }
            var mode: Int = picked
            // The glasses are in this wide mode and ignore it sent again. The display may still be on its
            // way (this canvas picked, left and picked again at once): it gets the rest of its time.
            if (now == mode && checkReadBack && mode in canvas.wideCodes) {
                log("Glasses canvas -> ${canvas.label}: the glasses are there, the display is ${shownForCheck()}; waiting for it")
                preferredDisplayMode = mode
                onPreferredDisplayModeChanged?.invoke(mode)
                watchWide(canvas, mode, sentAt = modeSentAt)
                return@runWhenConnected
            }
            var r = sendDisplayModeAcross(mode, stale = now == mode)
            modeTries.askedByHand()
            val fallback = canvas.fallback
            if (r != Viture.SUCCESS && fallback != null) {
                mode = fallback
                r = sendDisplayMode(mode)
            }
            report("native_set_display_mode(${canvas.label})", r)
            if (r == Viture.SUCCESS) {
                preferredDisplayMode = mode
                onPreferredDisplayModeChanged?.invoke(mode)
                // The read-back catches up within the settle time; until the read after it (asked for
                // below) the asked canvas stands.
                synchronized(askedLock) { if (asked === request) asked = Asked(canvas, SystemClock.uptimeMillis() + CANVAS_SENT_MS, sent = true) }
                log("Glasses canvas -> ${canvas.label} (${Viture.nativeDisplayModeName(mode)}); expect a display re-plug")
                watchWide(canvas, mode)
            } else {
                forgetAsked(canvas)
            }
            refreshAll()
        }
    }

    /**
     * The command of [setCanvas] call [turn] will not run. If it is still the newest one and was to
     * leave 3D SBS (a film that ended), its canvas stays what the glasses should be in: the next session
     * start applies it. Without that the glasses would be kept in the 3D SBS of a film long over.
     */
    private fun canvasDropped(canvas: Canvas, turn: Int) {
        synchronized(askedLock) {
            if (turn != canvasTurn) return
            if (asked?.canvas == canvas) asked = null
        }
        if (canvas == Canvas.Sbs3D || Canvas.of(preferredDisplayMode) == canvas) return
        preferredDisplayMode = canvas.code(prefer120Hz)
        onPreferredDisplayModeChanged?.invoke(preferredDisplayMode)
        log("Glasses canvas -> ${canvas.label} not sent; the next session start does it")
    }

    /** [canvas] was not sent or not taken: the glasses' own report counts again. */
    private fun forgetAsked(canvas: Canvas) {
        synchronized(askedLock) { if (asked?.canvas == canvas) asked = null }
    }

    /** Orders the worker's updates of [asked] against a newer [setCanvas] (which only replaces it). */
    private val askedLock = Any()

    /**
     * Puts a native-DoF device into the mode XR Buddy expects: native mode, 1920x1200@60,
     * on-glasses 3DoF (Anchor), recentered. Safe to call when already in that mode.
     */
    override fun applyStandardMode(dof: Int) = runWhenConnected { applyStandardModeLocked(dof) }

    /** Worker thread only. */
    private fun applyStandardModeLocked(dof: Int) {
        if (_state.value.phase != Phase.Connected || !_state.value.supportsNativeDof) return
        // Only change what differs: re-entering native mode resets the display mode on the glasses.
        if (link.nativeGetMode() != Viture.MODE_NATIVE) {
            report("native_set_mode", link.nativeSetMode(Viture.MODE_NATIVE))
        }
        // A session start often follows a mode change (the re-plug restarts it): the mode read back
        // is only true once that switch has settled, and sending the mode again before would be lost.
        awaitModeSettled()
        val read = link.nativeGetDisplayMode()
        val shown = shownForCheck()
        val currentMode = readDisplayMode(read, shown)
        settleWidePreference(currentMode, shown)
        val stale = isStale(currentMode, preferredDisplayMode, shown)
        val target = preferredDisplayMode
        val wide = Canvas.of(target)?.takeIf { checkReadBack && target in it.wideCodes }
        val next = modeTries.next(target, currentMode, stale)
        if (next == ModeTries.Next.Keep && shown != null) onModeShown?.invoke(_state.value.marketName, target)
        if (probing) {
            log("standard mode: display-mode probe in progress, leaving ${Viture.nativeDisplayModeName(currentMode)} alone")
        } else if (wide != null && stale) {
            // Not sent again from here: [checkWide] decides, once the display had its time.
            log("standard mode: ${Viture.nativeDisplayModeName(target)} is on the glasses and the display is $shown; waiting for it")
            if (wideWatch == null) watchWide(wide, target)
        } else if (next == ModeTries.Next.NotShown) {
            // Sent at an earlier start since the plug-in, and the settle time has passed: this phone
            // does not show it. Sending it again only re-plugs the display and restarts the session.
            log("standard mode: ${Viture.nativeDisplayModeName(target)} was sent and the display is still " +
                "${shown ?: Viture.nativeDisplayModeName(currentMode)}; not sending it again until the glasses are unplugged for 5 s, or Start or Connect is tapped")
            if (shown != null && rateDiffers(target, shown) && modeTries.firstReport()) {
                onModeNotShown?.invoke(_state.value.marketName, target, shown)
            }
        } else if (next == ModeTries.Next.Send) {
            var r = sendDisplayModeAcross(target, stale)
            if (r != Viture.SUCCESS) { Thread.sleep(1500); r = sendDisplayMode(target) }
            if (r == Viture.SUCCESS) { modeTries.sent(target); if (wide != null) watchWide(wide, target) }
            report("native_set_display_mode(0x${target.toString(16)}) from 0x${currentMode.toString(16)}", r)
            log("standard mode: display mode 0x${currentMode.toString(16)} -> 0x${target.toString(16)}: ${Viture.describe(r)}")
        } else if (next == ModeTries.Next.Stuck) {
            log("standard mode: the glasses stay at ${shownNow()} instead of ${Viture.nativeDisplayModeName(preferredDisplayMode)}; plugging them in again may help")
        }
        // While the app's head tracking stream is open, the glasses' own tracking stays off across
        // session starts. (Decided from the open stream, not from the request: a request not opened
        // yet has not recorded the DoF it replaces.) Not in UltraWide, which is Anchor-only: there
        // the glasses keep theirs until the canvas is another one again.
        val wanted = if (hostImuOpen != null && Canvas.of(preferredDisplayMode) != Canvas.UltraWide) Viture.DOF_OFF else dof
        if (link.nativeGetDof() != wanted && report("native_set_dof", link.nativeSetDof(wanted))) _state.update { it.copy(dof = wanted) }
        if (hostImu == null) forgetDofRecord() // the session start's DoF replaces whatever was to be put back
        report("native_recenter", link.nativeRecenter())
        refreshAll()
    }

    /**
     * Head tracking, with the two rules the glasses enforce silently otherwise: UltraWide is
     * Anchor-only (refused, the canvas is the user's explicit choice), and Anchor turns side mode off.
     */
    override fun setDof(dof: Int) {
        if (hostImu != null && dof != Viture.DOF_OFF) { log("Head tracking stays off on the glasses while the app tracks the head"); return }
        runWhenConnected {
            setDofLocked(dof)
            if (hostImu == null) forgetDofRecord() // the user's choice replaces whatever was to be put back
            refreshAll()
        }
    }

    /** Worker thread only. Returns false when the request was refused. */
    private fun setDofLocked(dof: Int): Boolean {
        // The checked mode: after leaving 3D SBS the Beast reads back UltraWide for a while on a display
        // 1920 wide (#102), and the raw value would refuse DoF off there.
        if (dof != Viture.DOF_3 && Canvas.of(readDisplayMode()) == Canvas.UltraWide) {
            log("UltraWide is Anchor-only; switch to the Standard canvas to use Follow or Off")
            _state.update { it.copy(lastError = UiText(R.string.link_wide_anchor)) }
            return false
        }
        if (dof == Viture.DOF_3 && link.nativeGetSideMode() == 1) {
            log("Anchor has no side mode; turning side mode off")
            if (report("native_set_side_mode", link.nativeSetSideMode(0))) _state.update { it.copy(sideMode = 0) }
            Thread.sleep(PACE_MS)
        }
        if (report("native_set_dof", link.nativeSetDof(dof))) _state.update { it.copy(dof = dof) }
        return true
    }

    /** Worker thread only. */
    private fun setSideModeLocked(on: Boolean) {
        if (on && link.nativeGetDof() == Viture.DOF_3) {
            log("Side mode needs Follow or Off; switching head tracking to Follow")
            if (report("native_set_dof", link.nativeSetDof(Viture.DOF_SMOOTH_FOLLOW))) _state.update { it.copy(dof = Viture.DOF_SMOOTH_FOLLOW) }
            Thread.sleep(PACE_MS)
        }
        val side = if (on) 1 else 0
        if (report("native_set_side_mode", link.nativeSetSideMode(side))) _state.update { it.copy(sideMode = side) }
    }

    /** Several values applied in one go (presets). -1 leaves a value alone. */
    data class Batch(
        val dof: Int = -1, val sideMode: Int = -1, val brightness: Int = -1, val film: Int = -1,
        val size: Int = -1, val distance: Int = -1, val volume: Int = -1,
        val brightness1s: Int = -1,
    )

    /**
     * Applies a [Batch]: head tracking first (side mode depends on it), a short settle, then the
     * remaining values with a pause between commands, then one verify-and-retry pass. Single
     * commands were verified reliable on the Beast (docs/SDK-VERIFICATION.md); the pacing and the
     * read-back are insurance against the firmware swallowing part of a burst.
     */
    override fun applyBatch(b: Batch) = runWhenConnected {
        // What could not be read counts as different, so it is sent.
        fun read() = readState().into(_state.value, reported, unread = Viture.ERROR_NO_DATA)
        var s = read()
        // A preset's head tracking is not applied while the app tracks the head itself.
        if (b.dof >= 0 && b.dof != s.dof && (hostImu == null || b.dof == Viture.DOF_OFF)) {
            if (setDofLocked(b.dof)) {
                if (hostImu == null) forgetDofRecord() // the preset's DoF replaces whatever was to be put back
                Thread.sleep(DOF_SETTLE_MS)
                s = read()
            }
        }
        if (b.sideMode >= 0 && b.sideMode != s.sideMode) {
            setSideModeLocked(b.sideMode == 1)
            Thread.sleep(PACE_MS)
            s = read()
        }
        for (pass in 0 until 2) {
            var sent = 0
            fun pace() { if (sent > 0) Thread.sleep(PACE_MS); sent++ }
            if (b.brightness >= 0 && b.brightness != s.brightness) { pace(); report("set_brightness", link.setBrightness(b.brightness)) }
            if (b.film >= 0 && b.film != s.film) { pace(); report("set_film", link.setFilm(b.film.coerceIn(0, Viture.BEAST_FILM_STEPS) / Viture.BEAST_FILM_STEPS.toFloat())) }
            if (b.size >= 0 && b.size != s.displaySize) { pace(); report("native_set_display_size", link.nativeSetDisplaySize(b.size)) }
            if (b.distance >= 1 && b.distance != s.displayDistance) { pace(); report("native_set_display_distance", link.nativeSetDisplayDistance(b.distance)) }
            if (b.volume >= 0 && b.volume != s.volume) { pace(); report("set_volume", link.setVolume(b.volume)) }
            if (sent == 0) break
            Thread.sleep(VERIFY_MS)
            s = read()
            if (pass == 1) log("preset: values still differed after the retry pass (brightness=${s.brightness} size=${s.displaySize} distance=${s.displayDistance})")
        }
    }
    override fun recenter() = runWhenConnected { report("native_recenter", link.nativeRecenter()) }
    override fun setBrightness(level: Int) = setValue("set_brightness", { link.setBrightness(level) }) { it.copy(brightness = level) }
    override fun setVolume(level: Int) = setValue("set_volume", { link.setVolume(level) }) { it.copy(volume = level) }
    override fun setFilmSteps(steps: Int) {
        val n = steps.coerceIn(0, Viture.BEAST_FILM_STEPS)
        setValue("set_film", { link.setFilm(n / Viture.BEAST_FILM_STEPS.toFloat()) }) { it.copy(film = n) }
    }
    override fun setDisplaySize(size: Int) = setValue("native_set_display_size", { link.nativeSetDisplaySize(size) }) { it.copy(displaySize = size) }
    override fun setDisplayDistance(d: Int) = setValue("native_set_display_distance", { link.nativeSetDisplayDistance(d) }) { it.copy(displayDistance = d) }

    /** Sends one value. Unless the glasses refuse it, it is in the state at once: the read that checks it may have to wait ([refreshAll]). */
    private fun setValue(what: String, send: () -> Int, taken: (State) -> State) = runWhenConnected {
        if (report(what, send())) _state.update(taken)
        refreshAll()
    }

    /** Side mode needs Follow or Off; turning it on in Anchor switches to Follow first. */
    override fun setSideMode(on: Boolean) = runWhenConnected { setSideModeLocked(on); refreshAll() }

    /** Pixel on-time percentage (0..100). Device support unverified on the Beast; result goes to the log. */
    fun setDutyCycle(duty: Int) = runWhenConnected {
        val r = link.setDutyCycle(duty.coerceIn(0, 100))
        log("set_duty_cycle($duty): ${Viture.describe(r)}; read back ${describeDuty(link.getDutyCycle())}")
        report("set_duty_cycle", r)
    }

    private fun describeDuty(v: Int) = if (v >= 0) "$v%" else Viture.describe(v)

    // ---- head tracking by the app ----------------------------------------------

    override val hostImuUnavailable: UiText?
        get() = when {
            // The Luma Ultra: VITURE's library takes its poses from a second library (docs/VITURE-PROTOCOL.md).
            !_capabilities.value.hostImu && _state.value.device?.productId in VitureModel.CARINA_PIDS -> UiText(R.string.tracking_carina)
            !_capabilities.value.hostImu -> XrGlasses.NO_HOST_IMU
            // The glasses refuse DoF off in UltraWide, and their own tracking would move the picture too.
            currentCanvas == Canvas.UltraWide -> UiText(R.string.tracking_wide)
            else -> controlUnavailable
        }

    override fun openImu(hz: Int, sink: ImuSink, onStopped: ((reason: UiText) -> Unit)?): Boolean {
        hostImuUnavailable?.let { log("Host IMU not available: $it"); return false }
        hostImuRef.set(HostImu(hz.coerceIn(Viture.imuHz(Viture.IMU_60HZ), HOST_IMU_MAX_HZ), sink, onStopped))
        runWhenConnected { openHostImuLocked() }
        return true
    }

    override fun closeImu() {
        if (hostImuRef.getAndSet(null) == null) return
        // With no link open there is nothing to send: the DoF comes back at the next connect.
        if (_state.value.phase == Phase.Connected) worker.post { closeHostImuLocked(); scheduleIdleRelease() }
        else log("Host IMU: off (the glasses' head tracking comes back when they connect)")
    }

    /**
     * Worker thread only. Brings the stream in line with what [hostImu] asks for now: opens it with
     * the glasses' own head tracking off, or replaces the one that an earlier request opened.
     */
    private fun openHostImuLocked() {
        val want = hostImu ?: return
        if (hostImuOpen === want) return
        val pid = _state.value.device?.productId ?: -1
        val imu = VitureModel.of(pid)?.imu
        val codes = Viture.imuRateCodes(want.hz) { link.supportsImuFrequency(pid, Viture.IMU_MODE_RAW, it) }
        if (imu == null || codes.isEmpty()) return giveUpHostImuLocked(want, XrGlasses.NO_HOST_IMU)
        if (imuOpenMode >= 0) closeImuLocked("a new request took its place") // a diag's stream, or an earlier request's
        // Glasses with no head tracking of their own (every model but the Beast) have no DoF to turn
        // off or to put back, and do not answer the question (#114): the stream starts at once.
        // Asked of the link now, not of the UI state, which is reset when the glasses go.
        val steps = dofSteps(link.supportsNativeDof(pid))
        if (DofStep.Read !in steps) {
            log("Host IMU: ${_state.value.marketName.ifEmpty { "these glasses" }} have no head tracking of their own; no DoF step")
            return startHostImuStreamLocked(want, imu, codes, emptyList(), null)
        }
        // The DoF to put back afterwards. Without it there is nothing to restore, so no start. Kept
        // from the first open: a reopen after a reconnect finds the DoF already off.
        var before = link.nativeGetDof()
        if (before < 0) { Thread.sleep(PACE_MS); before = link.nativeGetDof() }
        if (before < 0) return giveUpHostImuLocked(want, UiText(R.string.tracking_not_said))
        if (DofStep.Record in steps && dofJournal() < 0) hostImuPrefs.edit().putInt(KEY_DOF_BEFORE, before).putInt(KEY_DOF_PID, pid).apply()
        if (DofStep.TurnOff in steps && before != Viture.DOF_OFF) {
            if (!setDofLocked(Viture.DOF_OFF)) return giveUpHostImuLocked(want, UiText(R.string.tracking_kept))
            // Confirmed, or the picture would be corrected for head motion twice.
            if (!dofReached(Viture.DOF_OFF)) return giveUpHostImuLocked(want, UiText(R.string.tracking_not_off))
        }
        startHostImuStreamLocked(want, imu, codes, emptyList(), dofLabel(dofJournal().takeIf { it >= 0 } ?: before))
    }

    /**
     * Worker thread only. Starts the raw stream for [want] at the first of [codes] (fastest first)
     * the glasses keep (#105). VITURE's SDK lists rates a model's firmware refuses (the Beast's
     * 1000 Hz): a refused start, or a stream that brings less than half its samples in its first
     * [RATE_CHECK_MS], moves down to the next code. [failed] says what each code before did.
     * [dofWas]: the glasses' own head tracking before it was turned off; null on glasses with none.
     */
    private fun startHostImuStreamLocked(want: HostImu, imu: ImuStream, codes: List<Int>, failed: List<String>, dofWas: String?) {
        val code = codes.firstOrNull()
            ?: return giveUpHostImuLocked(want, UiText(R.string.tracking_no_stream, failed.joinToString("; ")))
        val hz = Viture.imuHz(code)
        val next = codes.getOrNull(1)?.let { "trying ${Viture.imuHz(it)} Hz" } ?: "no slower rate left"
        // The axes the owner stored for these glasses (#195), else the model's.
        val axes = axesNow(imu.axes)
        // Debug: the stream read with a wrong unit or wrong axes, to see the warnings (#117).
        val read = imu.copy(accelScale = imu.accelScale * (imuFault?.accelScale ?: 1f), axes = axes.read)
        val deviceClock = imu.format == ImuFormat.Gen2
        var watching: ImuWatch? = null
        val watch = ImuWatch(
            hostImuHeader(imu, hz, code, failed, dofWas, axes), hz, deviceClock,
            // Gravity not up is a finding only where nobody checked the axes (stored ones, or the diag turned them).
            checkAxes = !imu.verified || axes.stored != null || imuFault?.turnAxes == true, log = log,
            // New figures: kept for a report after an app restart.
            onFigures = { worker.post { watching?.let { w -> if (hostImuWatch === w) keepHostImuReport(w, null) } } },
        )
        watching = watch
        var watchFailed = false
        // The watch sees each sample as the caller gets it: the app's frame and units. It is only
        // a witness: its failure (a log that throws) must not end the head tracking.
        val sink = ImuSink { tNs, gx, gy, gz, ax, ay, az, tempC, vsyncNs, arrivedNs ->
            if (!watchFailed) try {
                watch.onSample(tNs, gx, gy, gz, ax, ay, az, tempC, arrivedNs)
            } catch (e: RuntimeException) {
                watchFailed = true
                runCatching { log("Host IMU: the figures stopped ($e); the stream goes on") }
            }
            want.sink.onSample(tNs, gx, gy, gz, ax, ay, az, tempC, vsyncNs, arrivedNs)
        }
        var sinkFailed = false
        val samples = java.util.concurrent.atomic.AtomicLong()
        val silent = imuFault?.let { it.silent && hz > it.aboveHz } == true
        // This stream's own listener: a check of an earlier stream of the same request (a reconnect,
        // a diag's stream in between) finds another one on the link and does nothing.
        val listener = RawImuListener { d, ts, vs ->
            if (silent) return@RawImuListener
            samples.incrementAndGet()
            // The sink is the caller's code on the link's thread: its exception must not end that thread.
            try {
                val arrived = SystemClock.elapsedRealtimeNanos()
                // Only the Gen2 report's time is known to be the glasses' clock in nanoseconds; on the
                // other formats (also through VITURE's SDK) the phone's arrival time stands in.
                if (d[6] != 0f || d[7] != 0f || d[8] != 0f) watch.sawMagnetometer()
                if (deviceClock) read.deliver(d, ts, vs, arrived, sink) else read.deliver(d, arrived, arrived, arrived, sink)
            } catch (e: RuntimeException) {
                if (!sinkFailed) {
                    sinkFailed = true
                    log("Host IMU: the sink threw ($e); stopping")
                    worker.post { if (hostImuOpen === want) { closeImuLocked("the receiver of the samples failed"); giveUpHostImuLocked(want, UiText(R.string.tracking_receiver)) } }
                }
            }
        }
        link.rawListener = listener
        val open = if (imuFault?.let { !it.silent && hz > it.aboveHz } == true) Viture.ERROR_NOT_SUPPORTED else link.openRawStream(code)
        if (open != Viture.SUCCESS) {
            link.rawListener = null
            val why = "$hz Hz refused (${Viture.describe(open)})"
            log("Host IMU: $why; $next")
            return startHostImuStreamLocked(want, imu, codes.drop(1), failed + why, dofWas)
        }
        imuOpenMode = Viture.IMU_MODE_RAW
        hostImuOpen = want
        hostImuWatch = watch
        streamAxes = axes.read
        log(
            "Host IMU: on at $hz Hz (${link.kind}); " +
                (dofWas?.let { "the glasses' head tracking is off (it was $it)" } ?: "the glasses have no head tracking of their own") +
                if (imu.verified) "" else "; not verified on this model",
        )
        watch.report().take(HEADER_LINES).forEach(log)
        refreshAll()
        worker.postDelayed({
            // Closed, replaced, asked again or reopened meanwhile: not this stream's check any more.
            if (hostImuOpen !== want || hostImuRef.get() !== want || link.rawListener !== listener) return@postDelayed
            // What the link saw of the start (the replies, the first reports), and a start with no sample at all.
            runCatching { link.streamDiag() }.getOrDefault(emptyList()).forEach(log)
            watch.afterStart()
            keepHostImuReport(watch, null)
            val got = samples.get()
            if (Viture.imuRateOk(got, hz, RATE_CHECK_MS)) { log("Host IMU: rate kept at $hz Hz ($got samples in the first ${RATE_CHECK_MS / 1000} s)"); return@postDelayed }
            val why = "$hz Hz brought $got samples in ${RATE_CHECK_MS / 1000} s"
            log("Host IMU: $why; $next")
            closeImuLocked("the glasses did not keep the rate")
            startHostImuStreamLocked(want, imu, codes.drop(1), failed + why, dofWas)
        }, RATE_CHECK_MS)
    }

    /**
     * Diag `imu_fault`: rates above [aboveHz] are refused, or ([silent]) start and send nothing;
     * the accelerometer is read [accelScale] times too large (9.81: as if a model sent m/s²); the
     * axes are read a quarter turn about z off ([turnAxes]), so that gravity is not up.
     * Only `DiagReceiver` sets [imuFault], and it runs in debug builds only.
     */
    class ImuFault(val aboveHz: Int = Int.MAX_VALUE, val silent: Boolean = false, val accelScale: Float = 1f, val turnAxes: Boolean = false)

    /** Worker thread only: the watch of the app's head tracking stream that is open (#117). */
    @Volatile private var hostImuWatch: ImuWatch? = null

    /** The start of a stream, for its log and the device report: what was asked of which glasses, with no identifier. */
    private fun hostImuHeader(imu: ImuStream, hz: Int, code: Int, failed: List<String>, dofWas: String?, axes: HostImuAxes): List<String> {
        val s = _state.value
        val pid = s.device?.productId ?: -1
        val model = VitureModel.of(pid)
        val packet = when (model?.family) { VitureFamily.Gen1 -> "Gen1, V1 packet"; VitureFamily.Gen2 -> "Gen2, V2 packet"; null -> "not in the model table" }
        return listOf(
            "Host IMU stream: ${s.marketName.ifEmpty { "VITURE" }} pid 0x${pid.toString(16)} ($packet), firmware ${s.firmware.ifEmpty { "not read" }}, link ${link.kind}, " +
                "report format ${imu.format}, ${if (imu.verified) "verified" else "NOT verified"} on this model",
            "  native DoF ${dofWas?.let { "yes: turned off for the stream (it was $it)" } ?: "no: no DoF step"}; raw stream asked at $hz Hz (code $code)" +
                (if (failed.isEmpty()) "" else "; before it: ${failed.joinToString("; ")}") + "; axes ${axes.describe()}",
        )
    }

    // ---- IMU axes of each pair (#195) ---------------------------------------------

    private val axesStore by lazy { ImuAxesStore(context) }

    /** The axes the open stream of the app's head tracking reads with; null while none is open. */
    @Volatile private var streamAxes: ImuAxes? = null

    /**
     * The product id and serial hash of the glasses in use, or null: none is plugged in, or the link
     * has not opened yet (no serial read). An idle link that let go of USB keeps them.
     */
    private fun axesOwner(): Pair<Int, String>? {
        val s = _state.value
        val pid = s.device?.productId ?: return null
        return if (s.phase == Phase.Connected || s.marketName.isNotEmpty()) pid to s.snHash else null
    }

    /** The axes of the next stream on [model]'s glasses: stored, else the model's; turned by the diag `imu_fault:axes`. */
    private fun axesNow(model: ImuAxes): HostImuAxes {
        val stored = axesOwner()?.let { (pid, sn) -> axesStore.load(pid, sn) }
        val use = stored ?: model
        val read = if (imuFault?.turnAxes == true) ImuAxes(use.y, -use.x, use.z) else use
        return HostImuAxes(model, stored, read)
    }

    override val hostImuAxes: HostImuAxes?
        get() {
            val (pid, _) = axesOwner() ?: return null
            val model = VitureModel.of(pid)?.imu?.axes ?: return null
            val now = axesNow(model)
            return streamAxes?.let { now.copy(read = it) } ?: now
        }

    override fun setHostImuAxes(axes: ImuAxes?): UiText? {
        val (pid, sn) = axesOwner() ?: return UiText(R.string.tracking_connect_first)
        val model = VitureModel.of(pid)?.imu?.axes ?: return XrGlasses.NO_HOST_IMU
        val keep = axes?.takeIf { it != model }
        axesStore.save(pid, sn, keep)
        log(
            "Host IMU axes: " + (keep?.let { "${it.text} stored for these glasses (the model's: ${model.text})" } ?: "the model's ${model.text}, none stored") +
                (if (sn.isEmpty()) "; no serial read: for every pair of this model" else "") +
                (if (streamAxes != null) "; the open stream keeps its axes until it starts again" else ""),
        )
        return null
    }

    /** Worker thread only. Keeps [watch]'s report across an app restart, with what ended it ([ended]; null while it runs). */
    private fun keepHostImuReport(watch: ImuWatch, ended: String?) {
        val e = hostImuPrefs.edit()
            .putString(KEY_STREAM, (watch.report() + runCatching { link.streamDiag() }.getOrDefault(emptyList())).joinToString("\n"))
            .putLong(KEY_STREAM_AT, System.currentTimeMillis())
        if (ended != null) e.putString(KEY_STOP, "${modelName()}: $ended").putLong(KEY_STOP_AT, System.currentTimeMillis())
        e.apply()
    }

    /**
     * The "Head tracking" lines of the device report (#117): the last stream (the running one, or
     * the one kept from before an app restart), what ended it, and the last start that failed. No
     * identifiers.
     */
    fun hostImuReport(): List<String> {
        val now = System.currentTimeMillis()
        fun ago(at: Long) = if (at <= 0) "" else " (${agoText(now - at)} ago)"
        val live = hostImuWatch
        val stream = live?.report()?.let { it + runCatching { link.streamDiag() }.getOrDefault(emptyList()) }
            ?: hostImuPrefs.getString(KEY_STREAM, null)?.split("\n")
        val out = ArrayList<String>()
        if (stream == null) out += "last stream: none yet"
        else { out += "last stream${if (live != null) " (running now)" else ago(hostImuPrefs.getLong(KEY_STREAM_AT, 0))}:"; stream.forEach { out += "  $it" } }
        out += "last stop: " + (hostImuPrefs.getString(KEY_STOP, null)?.let { it + ago(hostImuPrefs.getLong(KEY_STOP_AT, 0)) } ?: "none yet")
        out += "last failure: " + (hostImuPrefs.getString(KEY_FAILURE, null)?.let { it + ago(hostImuPrefs.getLong(KEY_FAILURE_AT, 0)) } ?: "none")
        return out
    }

    /** The model the kept lines are about: the report may be read with other glasses plugged in. */
    private fun modelName() = _state.value.marketName.ifEmpty { "VITURE" }

    private fun agoText(ms: Long): String = when {
        ms < 90_000 -> "${ms / 1000} s"
        ms < 90 * 60_000L -> "${ms / 60_000} min"
        ms < 48 * 3_600_000L -> "${ms / 3_600_000} h"
        else -> "${ms / 86_400_000} days"
    }

    @Volatile var imuFault: ImuFault? = null

    /** Worker thread only. The request [want] can't be met: head tracking back as it was, and its owner told why. */
    private fun giveUpHostImuLocked(want: HostImu, reason: UiText) {
        log("Host IMU: not started ($reason)")
        hostImuPrefs.edit().putString(KEY_FAILURE, "${modelName()}: $reason").putLong(KEY_FAILURE_AT, System.currentTimeMillis()).apply()
        hostImuRef.compareAndSet(want, null) // a newer request stays
        restoreDofLocked()
        // The caller's code on this thread: its exception is not a failure of the link.
        runCatching { want.onStopped?.invoke(reason) }.onFailure { log("Host IMU: onStopped threw ($it)") }
    }

    /** Worker thread only. */
    private fun closeHostImuLocked() {
        // Asked for again meanwhile, perhaps with another sink: that request gets the stream.
        if (hostImu != null) { openHostImuLocked(); return }
        if (hostImuOpen != null) closeImuLocked()
        restoreDofLocked()
        log("Host IMU: off")
        refreshAll()
    }

    /** The DoF on record for these glasses' model, or -1. A record of another model is dropped. */
    private fun dofJournal(): Int {
        val before = hostImuPrefs.getInt(KEY_DOF_BEFORE, -1)
        if (before < 0) return -1
        val pid = _state.value.device?.productId ?: return before
        if (hostImuPrefs.getInt(KEY_DOF_PID, pid) == pid) return before
        hostImuPrefs.edit().remove(KEY_DOF_BEFORE).remove(KEY_DOF_PID).apply()
        return -1
    }

    /**
     * Worker thread only. Puts back the DoF that [openHostImuLocked] turned off, if one is on record.
     * The record goes when the glasses confirm the value, or refuse it by their own rule (Follow and
     * Off in UltraWide); a command that got lost keeps it for the next connect.
     */
    private fun restoreDofLocked() {
        val before = dofJournal()
        if (before < 0) return
        if (DofStep.Restore !in dofSteps(_state.value.supportsNativeDof)) return // can't be set on these glasses; kept
        if (link.nativeGetDof() != before) {
            val allowed = setDofLocked(before)
            if (allowed && !dofReached(before)) {
                log("Head tracking on the glasses: ${dofLabel(before)} not confirmed; it is tried again at the next connect")
                return
            }
            log("Head tracking on the glasses back to ${dofLabel(before)}${if (allowed) "" else " (refused in this canvas)"}")
        }
        forgetDofRecord()
    }

    /** No DoF is to be put back any more: it was put back, or set on purpose since. */
    private fun forgetDofRecord() {
        if (hostImuPrefs.contains(KEY_DOF_BEFORE)) hostImuPrefs.edit().remove(KEY_DOF_BEFORE).remove(KEY_DOF_PID).apply()
    }

    /**
     * Worker thread only. True once the glasses report [dof]. They answer the old value for a moment
     * after a switch, so it is read until [DOF_SETTLE_MS] has passed.
     */
    private fun dofReached(dof: Int): Boolean {
        val deadline = SystemClock.uptimeMillis() + DOF_SETTLE_MS
        while (link.nativeGetDof() != dof) {
            if (SystemClock.uptimeMillis() >= deadline) return false
            Thread.sleep(PACE_MS)
        }
        return true
    }

    private fun dofLabel(dof: Int) = when (dof) { Viture.DOF_3 -> "Anchor"; Viture.DOF_SMOOTH_FOLLOW -> "Follow"; Viture.DOF_OFF -> "Off"; else -> "unknown" }

    // ---- diagnostics -----------------------------------------------------------

    /** One log line with everything the firmware will tell us. */
    fun logInfo() = runWhenConnected {
        readState()
        val s = _state.value
        val pid = s.device?.productId ?: -1
        val wear = link.getWearStatus()
        val duty = link.getDutyCycle()
        val imu = (Viture.IMU_60HZ..Viture.IMU_1000HZ).joinToString("/") { f ->
            val raw = link.supportsImuFrequency(pid, Viture.IMU_MODE_RAW, f)
            val pose = link.supportsImuFrequency(pid, Viture.IMU_MODE_POSE, f)
            "${Viture.imuHz(f)}:${if (raw) "r" else "-"}${if (pose) "p" else "-"}"
        }
        log(
            "Glasses info: ${s.marketName} pid=0x${pid.toString(16)} fw=${s.firmware} sdk=${s.sdkVersion} type=${Viture.deviceTypeName(s.deviceType)} " +
                "sn=${if (s.snHash.isEmpty()) "n/a" else "read"} nativeMode=${s.nativeMode} display=${Viture.nativeDisplayModeName(s.displayMode)} " +
                "dof=${s.dof} size=${s.displaySize} distance=${s.displayDistance} side=${s.sideMode} brightness=${s.brightness} volume=${s.volume} " +
                "film=${s.film} wear=${if (wear >= 0) wear else Viture.describe(wear)} duty=${describeDuty(duty)} imuSupport[Hz:raw/pose]=$imu " +
                "hostImu=${_capabilities.value.hostImu} reads=$reads (last $lastReadMs ms)"
        )
    }

    /**
     * Tries one native display mode and logs whether the firmware took it. An accepted mode
     * re-plugs the display (the session restarts); it is reverted after [holdMs] unless
     * [keepProbedMode] is called. A rejected mode returns immediately with no re-plug.
     */
    fun tryDisplayMode(code: Int, holdMs: Long = 10_000) = runWhenConnected {
        if (link.nativeGetMode() != Viture.MODE_NATIVE) { log("probe: glasses not in native mode"); return@runWhenConnected }
        worker.removeCallbacks(probeRevert)
        probing = true
        awaitModeSettled()
        val before = link.nativeGetDisplayMode()
        val rc = sendDisplayMode(code)
        // The firmware applies the mode asynchronously (DisplayPort retrain): poll the read-back.
        var back = before
        var waitedMs = 0L
        if (rc == Viture.SUCCESS) {
            while (waitedMs < PROBE_READBACK_MS) {
                Thread.sleep(500); waitedMs += 500
                back = link.nativeGetDisplayMode()
                if (back == code) break
            }
        }
        val accepted = rc == Viture.SUCCESS && back == code
        log("probe ${Viture.nativeDisplayModeName(code)} (0x${code.toString(16)}): set=${Viture.describe(rc)} readback=${Viture.nativeDisplayModeName(back)} after ${waitedMs} ms, was=${Viture.nativeDisplayModeName(before)} -> ${if (accepted) "ACCEPTED" else "rejected"}")
        onProbeResult?.invoke(code, accepted)
        refreshAll()
        if (accepted && code != preferredDisplayMode) {
            log("probe: reverting to ${Viture.nativeDisplayModeName(preferredDisplayMode)} in ${holdMs / 1000}s; 'Keep current' cancels")
            worker.postDelayed(probeRevert, holdMs)
        } else {
            // A late apply would otherwise leave the glasses in the probed mode: put the preferred one back.
            if (rc == Viture.SUCCESS && back != preferredDisplayMode) sendDisplayMode(preferredDisplayMode)
            probing = false
        }
    }

    private val probeRevert = Runnable {
        if (_state.value.phase == Phase.Connected) {
            val r = sendDisplayMode(preferredDisplayMode)
            log("probe: reverted to ${Viture.nativeDisplayModeName(preferredDisplayMode)}: ${Viture.describe(r)}")
        }
        probing = false
        refreshAll()
        scheduleIdleRelease()
    }

    /** Keeps the probed mode for the rest of this process; the persisted setting is not changed. */
    fun keepProbedMode() = runWhenConnected {
        worker.removeCallbacks(probeRevert)
        if (!probing) { log("probe: nothing to keep"); return@runWhenConnected }
        val current = link.nativeGetDisplayMode()
        preferredDisplayMode = current
        probing = false
        log("probe: keeping ${Viture.nativeDisplayModeName(current)} until the app restarts")
        onPreferredDisplayModeChanged?.invoke(current)
    }

    /**
     * Opens an IMU stream for [durationMs], counts samples, closes it, and logs the result.
     * Blocks the worker for the duration; other glasses commands queue behind it.
     */
    fun imuTest(mode: Int, freq: Int = Viture.IMU_60HZ, durationMs: Long = 5_000) =
        runWhenConnected { imuTestLocked(mode, freq, durationMs.coerceIn(0, 600_000)) }

    /** Worker thread only. */
    private fun imuTestLocked(mode: Int, freq: Int, durationMs: Long) {
        val pose = mode == Viture.IMU_MODE_POSE
        val label = "IMU ${if (pose) "pose" else "raw"} @${Viture.imuHz(freq)} Hz (nativeMode=${link.nativeGetMode()})"
        if (imuOpenMode >= 0) closeImuLocked("a diag took the stream")
        val pid = _state.value.device?.productId ?: -1
        val supported = link.supportsImuFrequency(pid, mode, freq)
        val count = AtomicInteger(0)
        var first = ""
        var last = ""
        // The raw stream's figures: one listener thread adds, and they are read after the close.
        val stats = ImuStats(Viture.imuHz(freq))
        fun fmt(d: FloatArray) = d.joinToString(" ") { "%.2f".us(it) }
        if (pose) link.poseListener = { d, ts ->
            val n = count.incrementAndGet()
            val line = "[${fmt(d)}] ts=$ts"
            if (n == 1) first = line
            last = line
        } else link.rawListener = RawImuListener { d, ts, vs ->
            val n = count.incrementAndGet()
            stats.add(d, ts)
            if (n == 1) first = "[${fmt(d)}] ts=$ts vsync=$vs"
            lastRaw = d; lastRawTs = ts; lastRawVsync = vs
        }
        val open = if (pose) link.openPoseStream(freq) else link.openRawStream(freq)
        imuOpenMode = mode
        if (open == Viture.SUCCESS) Thread.sleep(durationMs)
        val close = closeImuLocked()
        if (!pose) lastRaw?.let { last = "[${fmt(it)}] ts=$lastRawTs vsync=$lastRawVsync" }
        log("$label on ${link.kind}: supported=$supported open=${Viture.describe(open)} close=${Viture.describe(close)} samples=${count.get()} in ${durationMs} ms")
        if (count.get() > 0) { log("  first $first"); log("  last  $last") }
        if (!pose) stats.summary().forEach(log)
        if (hostImu != null) openHostImuLocked() // the diag took the stream from the app's head tracking
    }

    /**
     * The official demo streams host pose only in bypass mode. This drops to bypass, runs a raw and
     * a pose test, then restores the standard mode. Leaving native mode may re-plug the display.
     */
    fun imuTestInBypass(freq: Int = Viture.IMU_60HZ, durationMs: Long = 5_000) = runWhenConnected {
        val r = link.nativeSetMode(Viture.MODE_BYPASS)
        log("bypass test: native_set_mode(bypass): ${Viture.describe(r)}")
        if (r == Viture.SUCCESS) {
            Thread.sleep(2_000)
            imuTestLocked(Viture.IMU_MODE_RAW, freq, durationMs)
            imuTestLocked(Viture.IMU_MODE_POSE, freq, durationMs)
        }
        log("bypass test: restoring standard mode")
        applyStandardModeLocked(Viture.DOF_3)
    }

    /** Logs and shows a command that failed; true when it did not. */
    private fun report(what: String, code: Int): Boolean {
        if (code == Viture.SUCCESS) return true
        log("$what: ${Viture.describe(code)}")
        _state.update { it.copy(lastError = UiText(R.string.link_refused, "$what: ${Viture.describe(code)}")) }
        return false
    }

    private fun onDeviceState(id: Int, value: Int) {
        log("glasses callback id=$id value=$value")
        reported += id // before the state: a read that ends now must see one of the two
        _state.update {
            when (id) {
                Viture.CB_BRIGHTNESS -> it.copy(brightness = value)
                Viture.CB_VOLUME -> it.copy(volume = value)
                // Raw payload units are unverified (steps or voltage); the log line above shows them.
                Viture.CB_FILM -> it.copy(film = value)
                Viture.CB_NATIVE_DOF -> it.copy(dof = value)
                Viture.CB_WEAR_STATUS -> it.copy(wearStatus = value)
                else -> it
            }
        }
        // The display-mode payload namespace is ambiguous (bypass vs native codes); read back instead.
        if (id == Viture.CB_DISPLAY_MODE) refreshAll()
    }

    companion object {
        /**
         * False only when [code] is a known mode and [shown] (the phone's display) cannot be showing it:
         * another width, or a refresh rate more than 10 Hz off; for a 3840-wide mode another height too
         * (#199). An unknown size or rate counts as fitting.
         */
        fun fitsDisplay(code: Int, shown: Shown?): Boolean {
            if (shown == null) return true
            val w = Viture.nativeDisplayWidth(code)
            val hz = Viture.nativeDisplayRefresh(code)
            val widthFits = shown.width <= 0 || w < 0 || w == shown.width
            val rateFits = shown.hz <= 0f || hz < 0 || kotlin.math.abs(shown.hz - hz) < 10f
            val heightFits = w != 3840 || shown.height <= 0 || Viture.nativeDisplayHeight(code) == shown.height
            return widthFits && heightFits && rateFits
        }

        /**
         * True when [shown] has the width of [code] but another refresh rate (10 Hz or more off): the
         * phone shows the canvas, at a rate it can drive.
         */
        fun rateDiffers(code: Int, shown: Shown): Boolean {
            val w = Viture.nativeDisplayWidth(code)
            val hz = Viture.nativeDisplayRefresh(code)
            val widthFits = shown.width <= 0 || w < 0 || w == shown.width
            return widthFits && shown.hz > 0f && hz >= 0 && kotlin.math.abs(shown.hz - hz) >= 10f
        }

        /**
         * The mode that counts when the glasses read back [read], [preferred] is the mode last sent and
         * the phone shows [shown]: [read], unless it does not fit the display while [preferred] does.
         * When neither fits, [read] stays (and [isStale] decides whether to send the mode again).
         */
        fun trustedMode(read: Int, preferred: Int, shown: Shown?): Int =
            if (shown == null || fitsDisplay(read, shown) || !fitsDisplay(preferred, shown)) read else preferred

        /**
         * The glasses report [preferred] (or it was taken as true by [trustedMode]) while the display
         * shows something else: they believe they are there, and ignore the mode sent again.
         */
        fun isStale(current: Int, preferred: Int, shown: Shown?): Boolean =
            current == preferred && !fitsDisplay(current, shown)

        private const val ACTION_USB_PERMISSION = "dev.nargarnd.xrbuddy.USB_PERMISSION"
        private const val IDLE_RELEASE_MS = 15_000L
        /** How long the USB permission dialog waits for a shell service that is coming ([shellComing]). */
        private const val SHELL_WAIT_MS = 2_000L
        private const val SHELL_POLL_MS = 250L
        private const val PROBE_READBACK_MS = 4_000L
        /**
         * How long the glasses need for a display-mode switch before the next command is safe and the
         * mode read back is true (the display-mode callback arrives 2.6-2.8 s after the command).
         */
        private const val MODE_SETTLE_MS = 3_000L
        /** How long a canvas is trusted after its command went out: the settle time, a second read and some time for each. */
        private const val CANVAS_SENT_MS = 10_000L
        /** How often [checkWide] looks at the display again while it waits. */
        private const val WIDE_CHECK_MS = 1_000L
        /** Glasses away from USB this long were unplugged (the session's UNPLUG_MS). */
        private const val ABSENT_MS = 5_000L
        private const val STANDARD_TRIES = 3
        /**
         * How long a canvas asked for with [setCanvas] is trusted while its command has not gone out.
         * Long enough for a queue of switches (each waits out the one before): when it ran out first,
         * a 3D desktop turned off while its SBS switch was still queued saw Standard, did not switch
         * back, and the queued switch left the glasses in SBS.
         */
        private const val CANVAS_ASKED_MS = 60_000L
        /**
         * How long a command waits for the link ([WaitingCommands]): over [ABSENT_MS], for one asked
         * for while a switch of the display mode enumerates the glasses again, and over some tries to connect.
         */
        private const val COMMAND_WAIT_MS = 10_000L
        /** Gap between commands of a batch. */
        private const val PACE_MS = 150L
        private const val KEY_DOF_BEFORE = "dofBefore"
        private const val KEY_DOF_PID = "dofBeforePid"
        private const val KEY_STREAM = "lastStream"
        private const val KEY_STREAM_AT = "lastStreamAt"
        private const val KEY_STOP = "lastStop"
        private const val KEY_STOP_AT = "lastStopAt"
        private const val KEY_FAILURE = "lastFailure"
        private const val KEY_FAILURE_AT = "lastFailureAt"
        /** The lines of [hostImuHeader]. */
        private const val HEADER_LINES = 2
        /** The highest rate asked of the glasses for head tracking; the Beast refuses more. */
        const val HOST_IMU_MAX_HZ = 500
        /** How long a new head-tracking stream has to bring half its samples before a slower rate is tried. */
        const val RATE_CHECK_MS = 2_000L
        /** A head-tracking switch takes a moment on the glasses before other values are safe to send. */
        private const val DOF_SETTLE_MS = 600L
        /** Before reading back a batch. */
        private const val VERIFY_MS = 800L
    }
}
