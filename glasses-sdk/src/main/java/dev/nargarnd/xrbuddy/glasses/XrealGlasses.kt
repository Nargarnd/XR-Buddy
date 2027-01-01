package dev.nargarnd.xrbuddy.glasses

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Network
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.system.ErrnoException
import android.system.OsConstants
import dev.nargarnd.xrbuddy.glasses.XrealProtocol.Reply
import dev.nargarnd.xrbuddy.text.UiText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * XREAL One series glasses (#210), over [XrealProtocol]: brightness, lens tint, 2D/3D and the motion
 * sensor. They are a USB network adapter to the phone: no USB permission is needed, but the phone
 * must bring their network up ([XrealNetwork]). Where it does not, everything here says why and the
 * glasses stay what they were: a display.
 *
 * **Not checked on real glasses**: written from public descriptions of the protocol and tried
 * against a simulated pair (tools/xreal-sim). [report] is what an owner's device report says.
 *
 * The glasses' own Follow / Anchor can't be read or set. An anchored picture moves against the
 * head, and XR Space on top of it would move twice: the user sets the glasses to Follow
 * ([GlassesCapabilities.ownTrackingByHand]). The app turns their picture stabilizer off meanwhile.
 *
 * All commands run on one worker thread.
 */
class XrealGlasses(private val context: Context, private val log: (String) -> Unit) : XrGlasses {

    private val _state = MutableStateFlow(GlassesState())
    override val state: StateFlow<GlassesState> = _state
    private val _capabilities = MutableStateFlow(capabilities(null))
    override val capabilities: StateFlow<GlassesCapabilities> = _capabilities
    private val _usbPresent = MutableStateFlow(false)
    override val usbPresent: StateFlow<Boolean> = _usbPresent

    private val usb = context.getSystemService(UsbManager::class.java)
    private val thread = HandlerThread("glasses-xreal").apply { start() }
    private val worker = Handler(thread.looper)
    private val network = XrealNetwork(context, log) { worker.post { networkChanged() } }
    private val prefs by lazy { context.getSharedPreferences("glasses_xreal", Context.MODE_PRIVATE) }
    private val axesStore by lazy { ImuAxesStore(context) }

    /** False while XR Buddy's other build drives the glasses ([GlassesController.linkAllowed]). Set by the app. */
    @Volatile var linkAllowed: () -> Boolean = { true }

    /**
     * 3D was asked for and did not come: the session takes the 3D mode back. `notShown`: the glasses
     * took the switch and the phone's display did not follow ([GlassesController.onWideGivenUp]);
     * else the switch did not reach them, or they refused it, and it may be tried again.
     */
    @Volatile var onCanvasFailed: ((canvas: Canvas, notShown: Boolean) -> Unit)? = null

    override var autoConnect: Boolean = false
    override var releaseWhenIdle: Boolean = true
        set(value) { field = value; worker.post { scheduleIdleRelease() } }
    override var preferredDisplayMode: Int = Viture.NATIVE_DISPLAY_1920_1080_60
    override var onPreferredDisplayModeChanged: ((Int) -> Unit)? = null

    // ---- the glasses on USB --------------------------------------------------------

    @Volatile private var model: XrealModel? = null
    /** [model], or the last one after an unplug: whose answers [results] has. */
    @Volatile private var reported: XrealModel? = null
    @Volatile private var device: UsbDevice? = null
    private var pluggedAt = 0L

    /** Debug builds (diag `xreal:sim`): glasses that are a program at this address, with no USB device. */
    @Volatile private var simulated: String? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val d = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java) ?: return
            if (d.vendorId !in XrealModel.VENDORS) return
            lookOnUsb()
            if (autoConnect && _usbPresent.value) connect()
        }
    }

    fun attach() {
        val filter = IntentFilter().apply { addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED); addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) }
        context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        lookOnUsb()
    }

    private fun modelOf(d: UsbDevice): XrealModel? =
        XrealModel.of(d.vendorId, d.productId, d.productName, (0 until d.interfaceCount).map { i -> d.getInterface(i).let { it.interfaceClass to it.interfaceSubclass } })

    override fun findGlasses(): UsbDevice? = usb.deviceList.values.firstOrNull { modelOf(it) != null }

    private fun lookOnUsb() {
        if (simulated != null) return
        val d = findGlasses()
        // Seen again under the same name: the same plug.
        if (d?.deviceName == device?.deviceName) return
        present(d, d?.let(::modelOf))
    }

    private fun present(d: UsbDevice?, m: XrealModel?) {
        device = d
        model = m
        _capabilities.value = capabilities(m)
        if (m == null) {
            log("XREAL: the glasses left USB")
            _usbPresent.value = false
            // A stream asked for stays asked for: some phones see the glasses leave and come back at a
            // display re-plug. The session's end takes it back ([closeImu]). A 3D switch the glasses
            // took is still checked when they are back soon ([forgetCanvas]).
            if (asked?.sent != true) asked = null
            worker.post {
                worker.removeCallbacks(forgetCanvas)
                worker.postDelayed(forgetCanvas, REPLUG_MS)
                teardownLocked("unplugged")
                keepReport()
                if (!_usbPresent.value) network.stop()
                pending.clear()
                _state.value = GlassesState(displayMode = displayMode)
            }
            return
        }
        val otherModel = reported?.pid != m.pid
        if (otherModel) { results.clear(); lastStream = emptyList() }
        reported = m
        log("XREAL: ${m.name} on USB (pid 0x${m.pid.toString(16)}); control over their USB network, NOT verified on real glasses")
        pluggedAt = SystemClock.uptimeMillis()
        if (simulated == null) network.start()
        // After a re-plug that was too short for a detach to be seen: the old connection is dead.
        worker.post {
            teardownLocked("plugged in again")
            tries = 0
            config = null
            networkLines = emptyList()
            _state.value = GlassesState(device = d, marketName = m.name, displayMode = displayMode)
            worker.removeCallbacks(forgetCanvas)
            if (otherModel) forgetCanvas.run()
            // The display has its whole time again, from here.
            asked?.takeIf { it.sent }?.let { awaitCanvas(it.canvas) }
            if (hostImu != null || backTo2d) connectLocked()
        }
        _usbPresent.value = true
    }

    /** Diag `xreal:sim` (debug builds): takes the program at [host] for a One, until null. */
    fun simulate(host: String?) {
        simulated = host
        if (host == null) { device = null; present(null, null); lookOnUsb() } else present(null, XrealModel.ONE)
    }

    /** Diag `xreal:sim:replug:<ms>`: the simulated pair leaves USB and is back after [ms]. */
    fun simulateReplug(ms: Long) {
        if (simulated == null) return
        present(null, null)
        Handler(android.os.Looper.getMainLooper()).postDelayed({ if (simulated != null) present(null, XrealModel.ONE) }, ms)
    }
    val isSimulated: Boolean get() = simulated != null

    // ---- the display -----------------------------------------------------------------

    /** The mode of the glasses' display as one of the app's codes; -1 while there is none. Only [showDisplay] sets it. */
    @Volatile private var displayMode = -1
    /** [sent]: the glasses took the switch; only the display is still to follow. */
    private class Asked(val canvas: Canvas, val until: Long, val sent: Boolean)
    @Volatile private var asked: Asked? = null
    /** What a 3840-wide display is since the app asked for it; null: what [showDisplay] was told. */
    @Volatile private var askedWide: Canvas? = null
    /**
     * The glasses took 3D and the display did not follow: they must go back to one picture, or they
     * split a flat one between the eyes. True until they answered to that. Worker thread only, but [setCanvas].
     */
    @Volatile private var backTo2d = false

    /** The glasses are gone for longer than a re-plug: nothing of the switch counts any more. */
    private val forgetCanvas = Runnable { if (asked?.sent == true) asked = null; askedWide = null; backTo2d = false }

    /** The glasses display in use: its width (0: none), and what a wide one means when the app did not ask for it. */
    fun showDisplay(width: Int, wideIsSbs: Boolean) {
        // Back to one picture: a later wide one is the glasses' own buttons again.
        if (width in 1..3839 && asked == null) askedWide = null
        val mode = when {
            width <= 0 -> -1
            width < 3840 -> Viture.NATIVE_DISPLAY_1920_1080_60
            (askedWide ?: if (wideIsSbs) Canvas.Sbs3D else Canvas.UltraWide) == Canvas.Sbs3D -> Viture.NATIVE_DISPLAY_3D_SBS_3840_1080_60
            else -> Viture.NATIVE_DISPLAY_ULTRAWIDE_3840_1080_60
        }
        displayMode = mode
        _state.update { it.copy(displayMode = mode) }
    }

    override val currentCanvas: Canvas?
        get() = asked?.takeIf { SystemClock.uptimeMillis() < it.until }?.canvas ?: Canvas.of(displayMode)

    /** Sent and shown is over after [CANVAS_SETTLE_MS]; [Asked.until] is how long the display may take. */
    override val canvasPending: Boolean
        get() {
            val a = asked ?: return false
            val now = SystemClock.uptimeMillis()
            return now < a.until && (!a.sent || Canvas.of(displayMode) != a.canvas || now < a.until - CANVAS_MS + CANVAS_SETTLE_MS)
        }

    override fun setCanvas(canvas: Canvas) {
        if (canvas == Canvas.UltraWide) { log("XREAL: ultrawide is chosen with the glasses' buttons"); return }
        val sbs = canvas == Canvas.Sbs3D
        val a = Asked(canvas, SystemClock.uptimeMillis() + ASKED_MS, sent = false)
        asked = a
        askedWide = if (sbs) canvas else null
        backTo2d = false
        if (sbs) _state.update { it.copy(lastError = null) }
        run {
            if (asked !== a) return@run // a newer one is on its way
            if (!command("canvas ${canvas.label}", XrealProtocol.SET_INPUT_MODE, if (sbs) XrealProtocol.INPUT_SBS else XrealProtocol.INPUT_REGULAR)) {
                canvasFailed(a, notShown = false)
                return@run
            }
            awaitCanvas(canvas)
        }
    }

    /** Worker thread only. The glasses took [canvas]: the display has [CANVAS_MS] to follow. */
    private fun awaitCanvas(canvas: Canvas) {
        val sent = Asked(canvas, SystemClock.uptimeMillis() + CANVAS_MS, sent = true)
        asked = sent
        worker.postDelayed({ checkCanvas(sent) }, CANVAS_MS)
    }

    /** Worker thread only. Whether the phone shows what [setCanvas] asked for, once it had its time. */
    private fun checkCanvas(a: Asked) {
        // Off USB there is no display to judge: the check starts again when they are back.
        if (asked !== a || !_usbPresent.value) return
        asked = null
        scheduleIdleRelease()
        val shown = Canvas.of(displayMode)
        if (shown == a.canvas) { log("XREAL: canvas ${a.canvas.label}: the phone shows it"); return }
        note("canvas ${a.canvas.label}", "taken, but the phone's display did not follow in ${CANVAS_MS / 1000} s")
        if (a.canvas == Canvas.Sbs3D) { backTo2d = true; if (link != null) sendBackTo2d() else wantLink() }
        _state.update { it.copy(lastError = NOT_SHOWN) }
        canvasFailed(a, notShown = true)
    }

    /** Worker thread only, with a connection. Again at the next connection when this one gave no answer. */
    private fun sendBackTo2d() {
        if (!backTo2d) return
        command("canvas ${Canvas.Standard.label}", XrealProtocol.SET_INPUT_MODE, XrealProtocol.INPUT_REGULAR)
        if (!silent) backTo2d = false
    }

    private fun canvasFailed(a: Asked, notShown: Boolean) {
        if (asked === a) asked = null
        askedWide = null
        if (a.canvas == Canvas.Sbs3D) onCanvasFailed?.invoke(a.canvas, notShown)
    }

    // ---- the control connection --------------------------------------------------------

    /** Worker thread only, as everything below but the [Volatile] ones. */
    @Volatile private var link: XrealLink? = null
    private val pending = ArrayList<() -> Unit>()
    @Volatile private var config: XrealConfig? = null
    private var waitUntil = 0L
    /** The network the connection is on. */
    private var linkNetwork: Network? = null
    private var linkedAt = 0L
    /** [link] is open and answers nothing any more: it is about to be replaced ([ask]). */
    private var silent = false
    /** A question [link] answered when it opened. */
    private var known = XrealProtocol.GET_FIRMWARE
    /** Connections that did not open or ended by themselves, since one that lasted, the plug-in or the last [connect]. */
    private var tries = 0
    private val reconnect = Runnable { if (_usbPresent.value) connectLocked() }
    private var lastFailure = ""
    private var refusedLogged = false

    override fun connect() { worker.post { tries = 0; connectLocked(); scheduleIdleRelease() } }
    override fun applyStandardMode(dof: Int) = connect()

    /** Runs [action] on the worker with the connection open, opening it first when needed. */
    private fun run(action: () -> Unit) {
        worker.post {
            if (link != null) action() else { pending += action; wantLink() }
            scheduleIdleRelease()
        }
    }

    /** Worker thread only. Opens the connection, unless the next try is already on its way. */
    private fun wantLink() { if (!worker.hasCallbacks(reconnect)) connectLocked() }

    /** @param waited the wait for the glasses' network is over: any network that could be theirs is tried */
    private fun connectLocked(waited: Boolean = false) {
        worker.removeCallbacks(reconnect)
        if (link != null) return
        if (!_usbPresent.value) {
            dropPending()
            _state.update { it.copy(phase = GlassesPhase.Disconnected, lastError = UiText(R.string.xreal_replug)) }
            return
        }
        if (!linkAllowed()) {
            if (!refusedLogged) log("XREAL: the glasses are in use by another XR Buddy build; not connecting")
            refusedLogged = true
            stopWaiting()
            _state.update { it.copy(phase = GlassesPhase.Disconnected, lastError = null) }
            dropPending()
            return
        }
        refusedLogged = false
        val via = network.find(sure = !waited)
        if (via == null && simulated == null) {
            if (waited) return failed(UiText(R.string.xreal_no_network), "the phone did not bring up the glasses' USB network")
            // The phone needs some seconds after the plug-in to bring the network up.
            val now = SystemClock.uptimeMillis()
            if (waitUntil == 0L) {
                waitUntil = maxOf(pluggedAt + NETWORK_MS, now + NETWORK_AGAIN_MS)
                worker.postDelayed(networkWait, waitUntil - now)
                _state.update { it.copy(phase = GlassesPhase.Connecting) }
            }
            return
        }
        stopWaiting()
        _state.update { it.copy(phase = GlassesPhase.Connecting) }
        val name = via?.let(network::nameOf) ?: "simulated"
        val t0 = SystemClock.uptimeMillis()
        val socket = try { open(via, XrealProtocol.CONTROL_PORT) } catch (e: IOException) {
            return tryAgain(UiText(R.string.xreal_no_answer, e.said()), "no connection to port ${XrealProtocol.CONTROL_PORT} over $name: ${e.said()}")
        }
        lateinit var opened: XrealLink
        val ready = CountDownLatch(1)
        opened = XrealLink(socket) { why -> ready.await(); worker.post { if (link === opened) linkClosed(why) } }
        link = opened
        linkNetwork = via
        linkedAt = SystemClock.uptimeMillis()
        silent = false
        ready.countDown()

        val firmware = opened.get(XrealProtocol.GET_FIRMWARE)
        val dsp = opened.get(XrealProtocol.GET_DSP_FIRMWARE)
        val t1 = SystemClock.uptimeMillis()
        val mute = firmware == Reply.None && dsp == Reply.None
        val json = if (mute) Reply.None else opened.get(XrealProtocol.GET_CONFIG, CONFIG_MS)
        val t2 = SystemClock.uptimeMillis()
        if (mute) {
            link = null
            opened.close()
            return tryAgain(UiText(R.string.xreal_no_answer, NO_REPLY), "connected over $name, but no request was answered")
        }
        val c = if (json is Reply.Text) XrealConfig.parse(json.text) else XrealConfig.nominal("not given (${json.said})")
        config = c
        known = if (firmware == Reply.None) XrealProtocol.GET_DSP_FIRMWARE else XrealProtocol.GET_FIRMWARE
        if (simulated == null) c.fovDiagonalDeg?.let { f -> prefs.edit().putFloat(KEY_FOV + pid, f).apply() }
        networkLines = network.report()
        lastFailure = ""
        note("firmware", if (firmware is Reply.Text) firmware.text else firmware.said)
        note("dsp firmware", if (dsp is Reply.Text) dsp.text else dsp.said)
        note("connection", "open over $name; ${t1 - t0} ms to the firmware's version, ${t2 - t1} ms for the configuration")
        log("XREAL: ${c.describe()}")
        _capabilities.value = capabilities(model, c.fovDiagonalDeg)
        _state.update {
            it.copy(
                phase = GlassesPhase.Connected, firmware = (firmware as? Reply.Text)?.text.orEmpty(), sdkVersion = (dsp as? Reply.Text)?.text?.let { v -> "DSP $v" }.orEmpty(),
                snHash = c.serialHash, lastError = null,
            )
        }
        keepReport()
        sendBackTo2d()
        if (hostImu == null) restoreStabilizer()
        val actions = pending.toList()
        pending.clear()
        actions.forEach { it() }
        startStream()
    }

    /** Opens a socket to the glasses on their network only; the rest of the app stays on the phone's. */
    private fun open(via: Network?, port: Int): Socket {
        val s = via?.socketFactory?.createSocket() ?: Socket()
        try {
            s.tcpNoDelay = true
            s.connect(InetSocketAddress(simulated ?: XrealProtocol.HOST, port), CONNECT_MS)
            return s
        } catch (e: IOException) {
            runCatching { s.close() }
            throw e
        }
    }

    /** For the log, the report and the user: without the system's message, which can hold the phone's address and a port that differs each time. */
    private fun IOException.said(): String {
        val errno = generateSequence<Throwable>(this) { it.cause }.take(5).firstNotNullOfOrNull { it as? ErrnoException }
        return javaClass.simpleName + errno?.let { " ${OsConstants.errnoName(it.errno) ?: it.errno}" }.orEmpty()
    }

    private val networkWait = Runnable {
        waitUntil = 0L
        if (link == null && _usbPresent.value) connectLocked(waited = true)
    }

    private fun stopWaiting() { waitUntil = 0L; worker.removeCallbacks(networkWait) }

    /** Worker thread only. The phone's networks changed: the glasses' came, or went. */
    private fun networkChanged() {
        if (simulated != null || !_usbPresent.value) return
        if (link != null) { if (linkNetwork?.let(network::has) == false) linkClosed("the glasses' USB network went away"); return }
        if (network.find(sure = true) == null) return
        if (waitUntil != 0L) connectLocked()
        // It came after the wait was over: the controls are not greyed out any more.
        else if (_state.value.phase == GlassesPhase.Error) {
            log("XREAL: the glasses' USB network is there now")
            _state.update { it.copy(phase = GlassesPhase.Disconnected, lastError = null) }
            if (autoConnect) connectLocked()
        }
    }

    /** The connection did not open or did not last: again after a pause that grows, a few times. */
    private fun tryAgain(reason: UiText, detail: String) {
        if (++tries > RETRIES) return failed(reason, "$detail (tried $tries times)")
        note("connection", "try $tries: $detail")
        _state.update { it.copy(phase = GlassesPhase.Connecting) }
        worker.postDelayed(reconnect, RETRY_MS * tries)
    }

    private fun failed(reason: UiText, detail: String) {
        tries = 0
        if (detail != lastFailure) {
            networkLines = network.report()
            note("connection", "failed: $detail")
            networkLines.forEach { log("XREAL:   $it") }
        }
        lastFailure = detail
        _state.update { it.copy(phase = GlassesPhase.Error, lastError = reason) }
        dropPending()
    }

    /** The connection will not open for what waits for it. */
    private fun dropPending() {
        pending.clear()
        // One the glasses already took stays: only the display is still to follow ([checkCanvas]).
        asked?.takeIf { !it.sent }?.let { canvasFailed(it, notShown = false) }
        hostImu?.let { giveUpStream(it, _state.value.lastError ?: UiText(R.string.link_not_open)) }
    }

    /** The connection ended by itself: opened again a few times while something needs it. */
    private fun linkClosed(why: String) {
        note("connection", "ended: $why")
        teardownLocked("the connection ended")
        _state.update { it.copy(phase = GlassesPhase.Disconnected) }
        if (!_usbPresent.value || (releaseWhenIdle && hostImu == null && pending.isEmpty() && !backTo2d)) return
        if (SystemClock.uptimeMillis() - linkedAt > LASTED_MS) tries = 0
        tryAgain(UiText(R.string.xreal_no_answer, why), "ended: $why")
    }

    private fun teardownLocked(why: String) {
        stopWaiting()
        worker.removeCallbacks(reconnect)
        closeStream(why)
        link?.close()
        link = null
        linkNetwork = null
    }

    private val idleRelease = Runnable {
        if (link == null || !releaseWhenIdle || hostImu != null || pending.isNotEmpty() || asked != null) return@Runnable
        log("XREAL: idle; the connection closes until it is needed")
        teardownLocked("idle")
        _state.update { it.copy(phase = GlassesPhase.Disconnected, lastError = it.lastError.keptAfterSuccess()) }
    }

    private fun scheduleIdleRelease() {
        worker.removeCallbacks(idleRelease)
        if (releaseWhenIdle) worker.postDelayed(idleRelease, IDLE_MS)
    }

    /** The other build holds the glasses: closes this one's connection, waiting at most [timeoutMs]. */
    fun closeIfRefused(timeoutMs: Long) {
        // Also one that is still opening: it would be there right after.
        if (link == null && _state.value.phase != GlassesPhase.Connecting) return
        val done = CountDownLatch(1)
        worker.post {
            if ((link != null || _state.value.phase == GlassesPhase.Connecting) && !linkAllowed()) {
                log("XREAL: another XR Buddy build holds the glasses; connection closed")
                teardownLocked("the other build holds the glasses")
                dropPending()
                _state.update { it.copy(phase = GlassesPhase.Disconnected, lastError = null) }
            }
            done.countDown()
        }
        done.await(timeoutMs, TimeUnit.MILLISECONDS)
    }

    override val controlUnavailable: UiText?
        get() = when {
            _state.value.phase == GlassesPhase.Connected -> null
            !_usbPresent.value -> UiText(R.string.xreal_replug)
            !linkAllowed() -> UiText(R.string.link_other_build)
            _state.value.phase == GlassesPhase.Error -> _state.value.lastError
            else -> null
        }

    // ---- commands ------------------------------------------------------------------------

    /**
     * Worker thread only. Asks over the connection. Without an answer it asks something the glasses
     * answered before: when that has no answer either, the connection is dead though open, and a new one
     * takes its place. When it has, they only don't know the first request.
     */
    private fun ask(question: XrealLink.() -> Reply): Reply {
        val l = link ?: return Reply.None
        if (silent) return Reply.None
        val r = l.question()
        if (r != Reply.None || l.get(known) != Reply.None) return r
        silent = true
        // After what runs now, and before the commands that wait: each would wait for an answer too.
        worker.postAtFrontOfQueue { if (link === l) linkClosed("the glasses stopped answering") }
        return r
    }

    /** Worker thread only, with a connection. False when the glasses did not do it. */
    private fun command(what: String, id: Int, value: Int): Boolean {
        val r = ask { set(id, value) }
        note(what, "$value: ${r.said}")
        val done = r == Reply.Ok || r is Reply.Number
        _state.update { it.copy(lastError = if (done) it.lastError.keptAfterSuccess() else UiText(R.string.link_refused, "$what: ${r.said}")) }
        return done
    }

    /** That 3D did not show stays said while other commands work, until 3D is asked for again. */
    private fun UiText?.keptAfterSuccess(): UiText? = takeIf { it == NOT_SHOWN }

    override fun setBrightness(level: Int) = run { brightness(level) }
    override fun setFilmSteps(steps: Int) = run { tint(steps) }
    override fun applyBatch(b: GlassesBatch) = run {
        if (b.brightness >= 0) brightness(b.brightness)
        if (b.film >= 0) tint(b.film)
    }

    private fun brightness(step: Int) {
        if (command("brightness", XrealProtocol.SET_BRIGHTNESS, XrealProtocol.brightness(step))) _state.update { it.copy(brightness = step.coerceIn(0, Viture.BEAST_BRIGHTNESS_MAX)) }
    }

    private fun tint(step: Int) {
        val level = XrealProtocol.dimmer(step)
        if (command("lens tint", XrealProtocol.SET_DIMMER, level)) _state.update { it.copy(film = XrealProtocol.tintStep(level)) }
    }

    // Not on these glasses, or only with their own buttons ([capabilities]).
    override fun setPrefer120Hz(on: Boolean) {}
    override fun setDof(dof: Int) {}
    override fun recenter() {}
    override fun setVolume(level: Int) {}
    override fun setDisplaySize(size: Int) {}
    override fun setDisplayDistance(d: Int) {}
    override fun setSideMode(on: Boolean) {}

    // ---- the motion sensor ------------------------------------------------------------------

    private class HostImu(val hz: Int, val sink: ImuSink, val onStopped: ((UiText) -> Unit)?)
    private val wanted = AtomicReference<HostImu?>()
    private val hostImu: HostImu? get() = wanted.get()

    /** One connection to the sensor's port, read by a thread of its own. */
    private inner class Stream(val want: HostImu, private val socket: Socket, sampler: (ImuSink) -> XrealSampler, val watch: ImuWatch) {
        private var watchFailed = false
        private val sampler = sampler { t, gx, gy, gz, ax, ay, az, temp, vsync, arrived ->
            // Only a witness: its failure must not end the head tracking.
            if (!watchFailed) try {
                watch.onSample(t, gx, gy, gz, ax, ay, az, temp, arrived)
            } catch (e: RuntimeException) {
                watchFailed = true
                log("Host IMU: the figures stopped ($e); the stream goes on")
            }
            if (!closed) want.sink.onSample(t, gx, gy, gz, ax, ay, az, temp, vsync, arrived)
        }
        private val reports = XrealReports(socket.getInputStream(), SystemClock::elapsedRealtimeNanos)
        @Volatile private var closed = false

        fun start() = thread(name = "xreal-imu", isDaemon = true) {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
            val why = try {
                while (reports.next()) if (reports.isImu) sampler.add(reports) else if (reports.isMagnetometer) watch.sawMagnetometer()
                "the glasses closed it"
            } catch (e: IOException) {
                e.said()
            } catch (e: RuntimeException) {
                // The receiver is the caller's code: the same again after a new start.
                log("Host IMU: the receiver threw ($e); stopping")
                worker.post { if (stream === this@Stream) { closeStream("the receiver of the samples failed"); giveUpStream(want, UiText(R.string.tracking_receiver)) } }
                return@thread
            }
            if (!closed) worker.post { if (stream === this@Stream) streamEnded(why) }
        }

        fun close() { closed = true; runCatching { socket.close() } }
        fun describe() = "  stream: ${sampler.lost} report(s) lost by their number, ${sampler.odd} with impossible values${sampler.firstOdd}, ${reports.skipped} byte(s) between reports skipped"
    }
    @Volatile private var stream: Stream? = null
    private var streamTries = 0

    override val hostImuUnavailable: UiText?
        // In ultrawide the glasses move the picture themselves.
        get() = if (currentCanvas == Canvas.UltraWide) UiText(R.string.tracking_wide) else controlUnavailable

    override fun openImu(hz: Int, sink: ImuSink, onStopped: ((reason: UiText) -> Unit)?): Boolean {
        hostImuUnavailable?.let { log("Host IMU not available: $it"); return false }
        wanted.set(HostImu(hz, sink, onStopped))
        worker.post { streamTries = 0; if (link != null) startStream() else wantLink() }
        return true
    }

    override fun closeImu() {
        if (wanted.getAndSet(null) == null) return
        worker.post {
            if (hostImu != null) return@post // asked for again meanwhile
            closeStream("asked to stop")
            if (link != null) restoreStabilizer()
            scheduleIdleRelease()
        }
    }

    private fun startStream() {
        val want = hostImu ?: return
        if (link == null || stream?.want === want) return
        closeStream("a new request took its place")
        val c = config ?: return
        val stabilizer = stopStabilizer(c)
        if (silent) return // the new connection starts it
        val socket = try { open(linkNetwork, XrealProtocol.SENSOR_PORT).apply { soTimeout = SILENT_MS } }
            catch (e: IOException) { return streamEnded("no connection to port ${XrealProtocol.SENSOR_PORT}: ${e.said()}") }
        val every = XrealSampler.every(want.hz)
        val hz = XrealReports.RATE_HZ / every
        val axes = hostImuAxes ?: HostImuAxes(XrealSampler.AXES, null, XrealSampler.AXES)
        val s = _state.value
        val header = listOf(
            "Host IMU stream: ${s.marketName} pid 0x${pid?.toString(16)} (XREAL One series), firmware ${s.firmware.ifEmpty { "not read" }}, link ${if (simulated != null) "simulated" else "USB network"}, NOT verified on this model",
            "  $hz Hz, the mean of $every reports each; picture stabilizer $stabilizer; axes ${axes.describe()}",
            "  ${c.describe()}",
        )
        header.forEach(log)
        val watch = ImuWatch(header, hz, deviceClock = true, checkAxes = true, log = log, onFigures = { worker.post { keepReport() } })
        val opened = Stream(want, socket, { sink -> XrealSampler(c, axes.inUse, every, sink) }, watch)
        stream = opened
        opened.start()
        worker.postDelayed({ if (stream === opened) watch.afterStart() }, ImuWatch.FIRST_MS)
    }

    private fun closeStream(why: String) {
        val s = stream ?: return
        s.close()
        s.watch.end(why)
        log(s.describe())
        lastStream = s.watch.report() + s.describe()
        stream = null
        keepReport()
    }

    /** The stream ended by itself, or did not open: again a few times, then its owner is told. */
    private fun streamEnded(why: String) {
        val had = stream?.watch?.samples ?: 0L
        closeStream(why)
        note("motion sensor", why)
        if (had > ENOUGH_SAMPLES) streamTries = 0
        val want = hostImu ?: return
        if (++streamTries > RETRIES) giveUpStream(want, UiText(R.string.tracking_no_stream, why))
        else worker.postDelayed({ startStream() }, RETRY_MS)
    }

    /** Tells the owner of [want] that it ended, unless a newer request took its place. */
    private fun giveUpStream(want: HostImu, reason: UiText) {
        if (!wanted.compareAndSet(want, null)) return
        log("Host IMU: stopped ($reason)")
        if (link != null) restoreStabilizer()
        keepReport()
        runCatching { want.onStopped?.invoke(reason) }
    }

    /** Turns the glasses' picture stabilizer off, and keeps on record that it was on. Says what happened. */
    private fun stopStabilizer(c: XrealConfig): String {
        val was = ask { get(XrealProtocol.GET_STABILIZER) }
        note("stabilizer read", was.said)
        if (was !is Reply.Number || was.value != 1) return if (was == Reply.Ok || was is Reply.Number) "was off" else "not read (${was.said})"
        prefs.edit().putString(KEY_STABILIZER, c.serialHash).commit() // before the command: also after a crash it comes back
        return if (command("stabilizer", XrealProtocol.SET_STABILIZER, 0)) "turned off for the stream" else "did not turn off"
    }

    private fun restoreStabilizer() {
        val pair = config ?: return
        if (prefs.getString(KEY_STABILIZER, null) != pair.serialHash) return // none, or another pair's
        if (command("stabilizer", XrealProtocol.SET_STABILIZER, 1)) prefs.edit().remove(KEY_STABILIZER).apply()
    }

    private val pid: Int? get() = model?.pid

    override val hostImuAxes: HostImuAxes?
        get() = pid?.let { p -> axesStore.load(p, _state.value.snHash).let { HostImuAxes(XrealSampler.AXES, it, it ?: XrealSampler.AXES) } }

    override fun setHostImuAxes(axes: ImuAxes?): UiText? {
        val p = pid ?: return UiText(R.string.tracking_connect_first)
        val keep = axes?.takeIf { it != XrealSampler.AXES }
        axesStore.save(p, _state.value.snHash, keep)
        log("Host IMU axes: " + (keep?.let { "${it.text} stored for these glasses (the model's: ${XrealSampler.AXES.text})" } ?: "the model's ${XrealSampler.AXES.text}, none stored"))
        return null
    }

    // ---- what an owner's report says -----------------------------------------------------------

    /** The last result of each kind of command, by its name. */
    private val results = java.util.Collections.synchronizedMap(LinkedHashMap<String, String>())
    @Volatile private var lastStream: List<String> = emptyList()
    /** [XrealNetwork.report] when the connection last opened or failed: after an unplug the networks are gone. */
    @Volatile private var networkLines: List<String> = emptyList()
    private val keep = Runnable { keepReport() }

    private fun note(what: String, result: String) {
        log("XREAL: $what: $result")
        results[what] = result
        // Soon, once for a row of slider steps.
        worker.removeCallbacks(keep)
        worker.postDelayed(keep, KEEP_MS)
    }

    private fun now(): List<String> = buildList {
        val m = reported ?: return@buildList
        add("${m.name} pid 0x${m.pid.toString(16)}${if (simulated != null) " (simulated)" else ""}; phase ${_state.value.phase}")
        synchronized(results) { results.forEach { (k, v) -> add("$k: $v") } }
        config?.let { add(it.describe()) }
        link?.let { add("messages nobody asked for: ${it.unasked()}") }
        stream?.let { s -> addAll(s.watch.report()); add(s.describe()) } ?: addAll(lastStream)
    }

    private fun keepReport() {
        if (reported == null) return
        prefs.edit().putString(KEY_REPORT, (now() + networkLines).joinToString("\n")).apply()
    }

    /** For the device report: what the glasses answered, now or the last time they were there. Empty when no XREAL One ever was. No identifiers. */
    fun report(): List<String> =
        if (model != null) now() + network.report()
        else prefs.getString(KEY_REPORT, null)?.let { listOf("(from the last time they were plugged in)") + it.split("\n") }.orEmpty()

    private fun capabilities(m: XrealModel?, fov: Float? = null) = GlassesCapabilities(
        canvases = setOf(Canvas.Standard, Canvas.Sbs3D), brightness = true, dimming = true,
        hostImu = true, hostImuVerified = false, ownTrackingByHand = true,
        // The pair's own; before the connection the one read last from this model, or XREAL's figure.
        fovDiagonalDeg = fov ?: m?.let { prefs.getFloat(KEY_FOV + it.pid, 0f).takeIf { f -> f > 0f } ?: it.fovDiagonalDeg },
    )

    private companion object {
        const val CONNECT_MS = 3_000
        const val CONFIG_MS = 6_000L
        /** From the plug-in until the phone must have brought the network up, and the wait when asked later. */
        const val NETWORK_MS = 15_000L
        const val NETWORK_AGAIN_MS = 5_000L
        const val IDLE_MS = 15_000L
        /** The pause before the first new try; the next ones are longer. */
        const val RETRY_MS = 1_000L
        /** A connection that lasted this long starts counting the tries anew. */
        const val LASTED_MS = 30_000L
        const val KEEP_MS = 500L
        /** Glasses back on USB within this were re-plugged by the phone, not by the user. */
        const val REPLUG_MS = 10_000L
        const val RETRIES = 3
        /** A stream without a report this long is dead. */
        const val SILENT_MS = 3_000
        /** 10 s of samples: a stream that ends after it starts counting its tries anew. */
        const val ENOUGH_SAMPLES = 5_000L
        /** How long a canvas asked for counts while its command waits, and the display's time to follow. */
        const val ASKED_MS = 30_000L
        const val CANVAS_MS = 10_000L
        /** A display that shows what was asked for may still show it from before the switch, for this long. */
        private const val CANVAS_SETTLE_MS = 3_000L
        const val NO_REPLY = "no reply"
        val NOT_SHOWN = UiText(R.string.xreal_canvas_not_shown)
        /** The hash of the pair whose stabilizer the app turned off. */
        const val KEY_STABILIZER = "stabilizerWasOnOf"
        const val KEY_FOV = "fov_"
        const val KEY_REPORT = "lastReport"
    }
}
