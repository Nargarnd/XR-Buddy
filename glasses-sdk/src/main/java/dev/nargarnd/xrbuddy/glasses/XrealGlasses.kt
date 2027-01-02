package dev.nargarnd.xrbuddy.glasses

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.system.ErrnoException
import android.system.OsConstants
import dev.nargarnd.xrbuddy.glasses.OneSDisplay.Feedback
import dev.nargarnd.xrbuddy.glasses.OneSDisplay.Field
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
 * The user selects Follow before XR Space. A 1S exposes its own mode and stabilizer separately
 * from the VITURE DoF controls. Never change its screen placement on session start. During host
 * tracking, keep observing the glasses but leave manual changes to the hardware buttons.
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

    @Volatile override var autoConnect: Boolean = false
    override var releaseWhenIdle: Boolean = true
        set(value) { field = value; worker.post { scheduleIdleRelease() } }
    override var preferredDisplayMode: Int = Viture.NATIVE_DISPLAY_1920_1080_60
    override var onPreferredDisplayModeChanged: ((Int) -> Unit)? = null

    // ---- the glasses on USB --------------------------------------------------------

    @Volatile private var model: XrealModel? = null
    val isOneS: Boolean get() = model?.isOneS == true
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
            if (autoConnect && _usbPresent.value && linkAllowed()) connect()
        }
    }

    fun attach() {
        val filter = IntentFilter().apply { addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED); addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) }
        context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        lookOnUsb()
    }

    private fun modelOf(d: UsbDevice): XrealModel? =
        XrealModel.of(d.vendorId, d.productId, d.productName, (0 until d.interfaceCount).map { i -> d.getInterface(i).let { it.interfaceClass to it.interfaceSubclass } })

    // Android cannot associate two identical USB adapters with their Network objects by product ID.
    override fun findGlasses(): UsbDevice? = usb.deviceList.values.singleOrNull { modelOf(it) != null }

    private fun lookOnUsb() {
        if (simulated != null) return
        val d = findGlasses()
        // Seen again under the same name: the same plug.
        if (d?.deviceName == device?.deviceName && d?.productId == device?.productId && d?.vendorId == device?.vendorId) return
        present(d, d?.let(::modelOf))
    }

    // A queued operation belongs to one plug and selection. An open socket or an in-flight read
    // can outlive either, so check the token again before sending any pending command.
    @Volatile private var selection = Any()
    private var workerSelection = selection

    private fun present(d: UsbDevice?, m: XrealModel?) {
        val token = Any()
        selection = token
        device = d
        model = m
        _capabilities.value = capabilities(m)
        if (m == null) {
            log("XREAL: the glasses left USB")
            _usbPresent.value = false
            // A stream asked for stays asked for: some phones see the glasses leave and come back at a
            // display re-plug. The session's end takes it back ([closeImu]). A 3D switch the glasses
            // took is still checked when they are back soon ([forgetCanvas]).
            val unsent = asked?.takeUnless { it.sent }
            worker.post {
                // A switch may just have succeeded while the phone was restarting the display.
                if (asked === unsent) asked = null
                worker.removeCallbacks(forgetCanvas)
                worker.postDelayed(forgetCanvas, REPLUG_MS)
                // DisplayPort may stay up after the USB interface vanishes. End a dead stream.
                hostImu?.let { lost ->
                    worker.postDelayed({
                        if (selection === token && !_usbPresent.value) {
                            giveUpStream(lost, UiText(R.string.xreal_replug))
                        }
                    }, SILENT_MS.toLong())
                }
                teardownLocked("unplugged")
                workerSelection = token
                keepReport()
                if (!_usbPresent.value) network.stop()
                pending.clear()
                _state.value = GlassesState(displayMode = displayMode)
            }
            return
        }
        val otherModel = reported?.pid != m.pid
        val previous = if (otherModel) wanted.getAndSet(null) else null
        if (otherModel) { results.clear(); lastStream = emptyList() }
        reported = m
        log("XREAL: ${m.name} on USB (pid 0x${m.pid.toString(16)}); control over their USB network")
        pluggedAt = SystemClock.uptimeMillis()
        if (simulated == null) network.start()
        // connectLocked may run as soon as the worker is posted, including on a short re-plug.
        _usbPresent.value = true
        // After a re-plug that was too short for a detach to be seen: the old connection is dead.
        worker.post {
            teardownLocked("plugged in again")
            pending.clear()
            workerSelection = token
            previous?.let { runCatching { it.onStopped?.invoke(UiText(R.string.xreal_replug)) } }
            tries = 0
            config = null
            networkLines = emptyList()
            _state.value = GlassesState(
                device = d, marketName = m.name, displayMode = displayMode,
                oneSBrightness = if (m.isOneS) OneSBrightness() else null,
            )
            worker.removeCallbacks(forgetCanvas)
            if (otherModel) forgetCanvas.run()
            // The display has its whole time again, from here.
            asked?.takeIf { it.sent }?.let { awaitCanvas(it.canvas) }
            if (needsLinkAfterPlug() && linkAllowed()) connectLocked()
        }
    }

    /** The 1S simulator uses the same USB identity check as the tested pair. */
    fun simulate(host: String?, oneS: Boolean = false) {
        simulated = host
        if (host == null) { present(null, null); lookOnUsb(); return }
        val pair = if (oneS) XrealModel.of(XrealProtocol.VENDOR_ID, 0x043E, null, listOf(2 to 6)) else XrealModel.ONE
        present(null, pair)
    }

    /** Diag `xreal:sim:replug:<ms>`: the simulated pair leaves USB and is back after [ms]. */
    fun simulateReplug(ms: Long) {
        if (simulated == null) return
        val pair = model ?: return
        present(null, null)
        val token = selection
        Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (selection === token && simulated != null) present(null, pair)
        }, ms)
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
                if (asked === a) canvasFailed(a, notShown = false)
                return@run
            }
            if (asked === a) awaitCanvas(canvas)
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
    private var spatialRetryAt = 0L
    private val screenRetryAt = mutableMapOf<Field, Long>()
    private var diagonalRetryAt = 0L
    private val clearScreenFeedback = Runnable { screenFeedback(null) }
    private var tintRetryAt = 0L
    private var lastTintRead: Int? = null
    private val brightnessMonitor = OneSBrightnessMonitor(
        post = { task, delay -> worker.postDelayed(task, delay) },
        cancel = { worker.removeCallbacks(it) },
        read = { linkAllowed() && exchangeBrightness(null, automatic = true) },
    )
    private val modeWatch = OneSModeWatch()
    // With the panel closed nothing else reads the mode, and Anchor decides if XR Space can open.
    private val refreshMode = Runnable {
        if (trackingBusy) return@Runnable // afterStream reads it
        if (!brightnessMonitor.observed && linkAllowed()) link?.let {
            syncSpatial(it, manual = true)
            modeWatch.onRead(_state.value.oneSSpatial.mode)
        }
        watchMode()
    }

    private fun watchMode() {
        if (link != null && modeWatch.again(_state.value.oneSSpatial.mode)) refreshModeIn(MODE_RECHECK_MS)
    }

    /** Something may have changed the mode: a new read, with its own tries. */
    private fun readModeSoon() {
        modeWatch.reset()
        refreshModeIn(SPATIAL_SETTLE_MS)
    }

    private fun refreshModeIn(delayMs: Long) {
        worker.removeCallbacks(refreshMode)
        worker.postDelayed(refreshMode, delayMs)
    }

    /** Nothing read the mode during the stream: a key may have changed it. And the link is not needed for it any more. */
    private fun afterStream() {
        if (isOneS && link != null) readModeSoon()
        scheduleIdleRelease()
    }
    @Volatile private var config: XrealConfig? = null
    private var waitUntil = 0L
    /** The network the connection is on. */
    private var linkNetwork: XrealNetwork.Endpoint? = null
    private var linkedAt = 0L
    /** [link] is open and answers nothing any more: it is about to be replaced ([ask]). */
    private var silent = false
    /** A question [link] answered when it opened. */
    private var known = XrealProtocol.GET_FIRMWARE
    /** Connections that did not open or ended by themselves, since one that lasted, the plug-in or the last [connect]. */
    private var tries = 0
    private val reconnect = Runnable { if (_usbPresent.value) connectLocked() }
    private var waitingForWired = false
    private var refusedLogged = false

    /** The selector chose another driver. A brief USB detach alone must not call this: it may
     * be the display coming back after a 3D switch. Never wait on the caller's thread. */
    fun deselect() {
        autoConnect = false
        val token = Any()
        selection = token
        val previous = wanted.getAndSet(null)
        asked = null
        askedWide = null
        backTo2d = false
        worker.post {
            worker.removeCallbacks(forgetCanvas)
            worker.removeCallbacks(idleRelease)
            pending.clear()
            teardownLocked("another driver selected", restore = true)
            workerSelection = token
            _state.update { it.copy(phase = GlassesPhase.Disconnected, lastError = null) }
            previous?.let { runCatching { it.onStopped?.invoke(UiText(R.string.link_not_open)) } }
        }
    }

    private fun needsLinkAfterPlug() = hostImu != null || backTo2d || (isOneS && brightnessMonitor.observed)

    /** The selector can observe a re-plug after the USB worker. Resume only an outstanding request. */
    fun resumeAfterSelection() {
        val token = selection
        worker.post {
            if (selection === token && linkAllowed() && needsLinkAfterPlug()) wantLink()
        }
    }

    override fun connect() { worker.post { tries = 0; connectLocked(); scheduleIdleRelease() } }
    override fun applyStandardMode(dof: Int) = connect()

    /** Runs [action] on the worker with the connection open, opening it first when needed. */
    private fun run(action: () -> Unit) {
        val token = selection
        worker.post {
            if (token !== selection) return@post
            if (link != null) action() else { pending += { if (token === selection) action() }; wantLink() }
            scheduleIdleRelease()
        }
    }

    /** Worker thread only. Opens the connection, unless the next try is already on its way. */
    private fun wantLink() { if (!worker.hasCallbacks(reconnect)) connectLocked() }

    /** @param waited the wait for the glasses' USB network is over */
    private fun connectLocked(waited: Boolean = false) {
        worker.removeCallbacks(reconnect)
        if (link != null || workerSelection !== selection) return
        if (!_usbPresent.value) {
            dropPending()
            _state.update { it.copy(phase = GlassesPhase.Disconnected, lastError = UiText(R.string.xreal_replug)) }
            return
        }
        if (!linkAllowed()) {
            if (!refusedLogged) log("XREAL: the glasses are in use by another XR Buddy build; not connecting")
            refusedLogged = true
            stopWaiting()
            network.releaseWired()
            _state.update { it.copy(phase = GlassesPhase.Disconnected, lastError = null) }
            dropPending()
            return
        }
        refusedLogged = false
        val check = if (simulated == null) network.check(model) else null
        val via = check?.endpoint
        if (workerSelection !== selection) return
        if (via == null && check != null) {
            if (waited) {
                val message = when (check.failure) {
                    XrealNetwork.Failure.NO_ADDRESS -> R.string.xreal_no_address
                    XrealNetwork.Failure.NO_ROUTE -> R.string.xreal_no_route
                    XrealNetwork.Failure.AMBIGUOUS -> R.string.xreal_multiple_links
                    else -> R.string.xreal_no_network
                }
                waitingForWired = true
                return failed(UiText(message), "USB network unavailable (" + check.failure + ")")
            }
            // The phone needs some seconds after the plug-in to bring the network up.
            val now = SystemClock.uptimeMillis()
            if (waitUntil == 0L) {
                waitUntil = maxOf(pluggedAt + NETWORK_MS, now + NETWORK_AGAIN_MS)
                if (isOneS && check.failure != XrealNetwork.Failure.AMBIGUOUS) network.requestWired()
                worker.postDelayed(networkWait, waitUntil - now)
                worker.postDelayed(networkRecheck, RECHECK_MS)
                _state.update { it.copy(phase = GlassesPhase.Connecting) }
            }
            return
        }
        stopWaiting()
        waitingForWired = false
        _state.update { it.copy(phase = GlassesPhase.Connecting, lastError = null) }
        val name = via?.let { network.nameOf(it.network) + " to " + it.host.hostAddress } ?: "simulated"
        val t0 = SystemClock.uptimeMillis()
        val socket = try { open(via, XrealProtocol.CONTROL_PORT) } catch (e: IOException) {
            return tryAgain(UiText(R.string.xreal_no_answer, e.said()), "no connection to port ${XrealProtocol.CONTROL_PORT} over $name: ${e.said()}")
        }
        if (workerSelection !== selection) { runCatching { socket.close() }; return }
        lateinit var opened: XrealLink
        val ready = CountDownLatch(1)
        val button = OneSButton()
        opened = XrealLink(socket, onKey = { body ->
            // Measure on the reader, before worker delays. A key event can only trigger reads.
            if (isOneS) {
                val held = button.longPress(body, SystemClock.elapsedRealtime())
                worker.post {
                    if (link === opened && workerSelection === selection) {
                        brightnessMonitor.onKey()
                        if (!brightnessMonitor.observed && !trackingBusy) readModeSoon()
                        if (held && brightnessMonitor.observed && !trackingBusy) {
                            note("screen key", "long press")
                            screenFeedback(Feedback.LongPress)
                        }
                    }
                }
            }
        }) { why -> ready.await(); worker.post { if (link === opened) linkClosed(why) } }
        link = opened
        linkNetwork = via
        linkedAt = SystemClock.uptimeMillis()
        silent = false
        ready.countDown()

        val firmware = opened.get(XrealProtocol.GET_FIRMWARE)
        val dsp = opened.get(XrealProtocol.GET_DSP_FIRMWARE)
        val t1 = SystemClock.uptimeMillis()
        // A listening port, an unrecognised reply or a rejected request does not identify a controller.
        val identified = firmware.isVersion || dsp.isVersion
        val json = if (identified) opened.get(XrealProtocol.GET_CONFIG, CONFIG_MS) else Reply.None
        val t2 = SystemClock.uptimeMillis()
        if (workerSelection !== selection) return // the already queued teardown owns this link
        if (!identified) {
            link = null
            linkNetwork = null
            opened.close()
            return tryAgain(UiText(R.string.xreal_no_answer, NO_REPLY), "connected over $name, but neither firmware version was readable")
        }
        val c = if (json is Reply.Text) XrealConfig.parse(json.text) else XrealConfig.nominal("not given (${json.said})")
        config = c
        known = if (firmware.isVersion) XrealProtocol.GET_FIRMWARE else XrealProtocol.GET_DSP_FIRMWARE
        if (simulated == null) c.fovDiagonalDeg?.let { f -> prefs.edit().putFloat(KEY_FOV + pid, f).apply() }
        networkLines = network.report(model)
        waitingForWired = false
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
        if (isOneS && workerSelection === selection && link === opened) {
            brightnessMonitor.linkReady(true)
            // Known before XR Space is asked for, so that Anchor greys it out first. A stream read it already.
            if (!brightnessMonitor.observed && !trackingBusy) refreshMode.run()
        }
    }

    /** Opens a socket to the glasses on their network only; the rest of the app stays on the phone's. */
    private fun open(via: XrealNetwork.Endpoint?, port: Int): Socket {
        val address = if (via == null) InetSocketAddress(simulated ?: throw IOException("no USB network"), port)
        else {
            if (via != network.find(model)) throw IOException("USB network changed")
            InetSocketAddress(via.host, port)
        }
        val s = if (via == null) Socket() else via.network.socketFactory.createSocket()
        try {
            s.tcpNoDelay = true
            s.connect(address, CONNECT_MS)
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

    // OEM builds may omit the link-properties callback after assigning IPv4. Bound the
    // fallback to the existing connection deadline. Never issue a second network request.
    private val networkRecheck = object : Runnable {
        override fun run() {
            if (waitUntil == 0L || link != null || !_usbPresent.value || workerSelection !== selection) return
            networkChanged()
            if (waitUntil > SystemClock.uptimeMillis() + RECHECK_MS) worker.postDelayed(this, RECHECK_MS)
        }
    }

    private fun stopWaiting() {
        waitUntil = 0L
        worker.removeCallbacks(networkWait)
        worker.removeCallbacks(networkRecheck)
    }

    /** Worker thread only. The phone's networks changed: the glasses' came, or went. */
    private fun networkChanged() {
        if (simulated != null || !_usbPresent.value || workerSelection !== selection) return
        val via = network.find(model)
        if (link != null) { if (linkNetwork != via) linkClosed("the glasses' USB network went away"); return }
        if (via == null) return
        if (waitUntil != 0L) connectLocked()
        // It came after the wait was over: the controls are not greyed out any more.
        else if (waitingForWired && _state.value.phase == GlassesPhase.Error) {
            waitingForWired = false
            log("XREAL: the glasses' USB network is there now")
            _state.update { it.copy(phase = GlassesPhase.Disconnected, lastError = null) }
            if (autoConnect || (isOneS && brightnessMonitor.observed)) connectLocked()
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
        // A manual retry after an identical timeout still needs a fresh network report.
        stopWaiting()
        networkLines = network.report(model)
        note("connection", "failed: $detail")
        networkLines.forEach { log("XREAL:   $it") }
        network.releaseWired()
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
        if (!_usbPresent.value || (releaseWhenIdle && hostImu == null && pending.isEmpty() && !backTo2d && !brightnessMonitor.observed)) return
        if (SystemClock.uptimeMillis() - linkedAt > LASTED_MS) tries = 0
        tryAgain(UiText(R.string.xreal_no_answer, why), "ended: $why")
    }

    private fun teardownLocked(why: String, restore: Boolean = false) {
        brightnessMonitor.linkReady(false)
        worker.removeCallbacks(refreshMode)
        modeWatch.reset()
        spatialRetryAt = 0L
        screenRetryAt.clear()
        diagonalRetryAt = 0L
        worker.removeCallbacks(clearScreenFeedback)
        _state.update { it.copy(oneSSpatial = OneSSpatial(), oneSDisplay = OneSDisplay()) }
        tintRetryAt = 0L
        lastTintRead = null
        stopWaiting()
        worker.removeCallbacks(reconnect)
        closeStream(why)
        if (restore && link != null && _usbPresent.value) restoreStabilizer()
        link?.close()
        link = null
        linkNetwork = null
        waitingForWired = false
        network.releaseWired()
    }

    private val idleRelease = Runnable {
        if (workerSelection !== selection || link == null || !releaseWhenIdle || hostImu != null || pending.isNotEmpty() || asked != null) return@Runnable
        if (isOneS && brightnessMonitor.observed && linkAllowed()) return@Runnable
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
                teardownLocked("the other build holds the glasses", restore = true)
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
        if (silent || (linkNetwork != null && linkNetwork != network.find(model))) return Reply.None
        val r = l.question()
        if (r != Reply.None || l.get(known) != Reply.None) return r
        silent = true
        // After what runs now, and before the commands that wait: each would wait for an answer too.
        worker.postAtFrontOfQueue { if (link === l) linkClosed("the glasses stopped answering") }
        return r
    }

    /** Worker thread only, with a connection. False when the glasses did not do it. */
    private fun command(what: String, id: Int, value: Int, restoring: Boolean = false): Boolean {
        if (workerSelection !== selection && !restoring) return false
        val r = ask { set(id, value) }
        note(what, "$value: ${r.said}")
        val done = r == Reply.Ok || r is Reply.Number
        _state.update { it.copy(lastError = if (done) it.lastError.keptAfterSuccess() else UiText(R.string.link_refused, "$what: ${r.said}")) }
        return done
    }

    /** That 3D did not show stays said while other commands work, until 3D is asked for again. */
    private fun UiText?.keptAfterSuccess(): UiText? = takeIf { it == NOT_SHOWN }

    override fun setBrightness(level: Int) = run { brightness(level) }
    fun observeBrightness(): () -> Unit {
        val owner = Any()
        val token = selection
        worker.post {
            if (selection !== token || !isOneS || !_usbPresent.value) return@post
            val first = !brightnessMonitor.observed
            brightnessMonitor.attach(owner)
            if (first && link == null && _state.value.phase == GlassesPhase.Disconnected && linkAllowed()) wantLink()
        }
        return {
            worker.post {
                brightnessMonitor.detach(owner)
                if (!brightnessMonitor.observed) scheduleIdleRelease()
            }
        }
    }

    fun refreshBrightness() {
        if (isOneS) run { exchangeBrightness(null) }
    }
    override fun setFilmSteps(steps: Int) = run { tint(steps) }
    override fun applyBatch(b: GlassesBatch) = run {
        if (b.brightness >= 0 || (isOneS && b.brightness1s >= 0)) brightness(b.brightness, b.brightness1s)
        if (b.film >= 0) tint(b.film)
    }

    private fun brightness(step: Int, exact: Int = -1) {
        if (isOneS) {
            // Presets carry both a common step and an exact level. A slider sends only the level.
            OneSBrightness.target(step, exact)?.let { exchangeBrightness(it, preset = step >= 0 && exact >= 0) }
        } else if (step >= 0 && command("brightness", XrealProtocol.SET_BRIGHTNESS, XrealProtocol.brightness(step))) {
            _state.update { it.copy(brightness = step.coerceIn(0, Viture.BEAST_BRIGHTNESS_MAX)) }
        }
    }

    // Optional queries stay out of the tracking handshake. A missing getter alone is not a dead link.
    private fun exchangeBrightness(requested: Int?, automatic: Boolean = false, preset: Boolean = false): Boolean {
        val previous = _state.value.oneSBrightness ?: return false
        val activeLink = link ?: return false
        if (!isOneS || workerSelection !== selection || silent) return false
        if (linkNetwork != null && linkNetwork != network.find(model)) return false
        val timeout = if (automatic) BRIGHTNESS_SYNC_MS else BRIGHTNESS_READ_MS
        var countRead = false
        fun query(id: Int): Reply {
            if (workerSelection !== selection || silent) return Reply.None
            val reply = activeLink.get(id, timeout)
            val count = id == XrealProtocol.GET_BRIGHTNESS_COUNT
            if (count) countRead = reply is Reply.Number && reply.value in 2..(OneSBrightness.MAX_INDEX + 1)
            if (!automatic) note(if (count) "brightness count" else "brightness read", reply.said)
            return reply
        }
        val next = previous.exchange(requested, ::query, preset) { command("brightness", XrealProtocol.SET_BRIGHTNESS, it) }
        if (workerSelection !== selection) return false
        // Avoid logging, writing preferences or emitting state on every unchanged sample.
        if (next != previous || !automatic) {
            val source = if (automatic) "sync" else requested?.toString() ?: "none"
            note("brightness range", "max ${next.maxIndex}, requested $source, level ${next.level}, confirmed ${next.confirmed}")
            _state.update { it.copy(brightness = next.commonStep, oneSBrightness = next) }
        }
        if (automatic) syncTint(activeLink)
        if (requested == null) {
            syncSpatial(activeLink, manual = !automatic)
            if (!_state.value.oneSDisplay.pending) syncDisplay(activeLink, manual = !automatic)
        }
        return countRead && next.confirmed
    }

    /** Reuse the foreground read loop. A missing optional getter must not slow every brightness poll. */
    private fun syncTint(activeLink: XrealLink) {
        if (SystemClock.uptimeMillis() < tintRetryAt || workerSelection !== selection || silent) return
        val reply = activeLink.get(XrealProtocol.GET_DIMMER, BRIGHTNESS_SYNC_MS)
        if (workerSelection !== selection) return
        val level = XrealProtocol.tintLevel(reply)
        if (level == null) {
            if (tintRetryAt == 0L) note("lens tint sync", reply.said)
            tintRetryAt = SystemClock.uptimeMillis() + TINT_RETRY_MS
            return
        }
        if (level != lastTintRead || tintRetryAt != 0L) note("lens tint sync", "level $level")
        tintRetryAt = 0L
        lastTintRead = level
        val step = XrealProtocol.tintStep(level)
        if (_state.value.film != step) _state.update { it.copy(film = step) }
    }

    private fun tint(step: Int) {
        val level = XrealProtocol.dimmer(step)
        if (command("lens tint", XrealProtocol.SET_DIMMER, level)) {
            lastTintRead = null
            tintRetryAt = 0L
            _state.update { it.copy(film = XrealProtocol.tintStep(level)) }
        }
    }

    // Native 1S display settings. Stay on the serial control worker, never queue a write for reconnect.
    private val trackingBusy: Boolean get() = hostImu != null || stream != null

    private fun readSpatial(active: XrealLink, timeout: Long): OneSSpatial =
        OneSSpatial.read { id ->
            if (workerSelection !== selection || silent || link !== active) Reply.None else active.get(id, timeout)
        }.copy(tracking = trackingBusy)

    private fun syncSpatial(active: XrealLink, manual: Boolean) {
        val old = _state.value.oneSSpatial
        if (old.pending || workerSelection !== selection || link !== active || silent) return
        if (!manual && SystemClock.uptimeMillis() < spatialRetryAt) return
        val sample = readSpatial(active, if (manual) BRIGHTNESS_READ_MS else BRIGHTNESS_SYNC_MS)
        if (workerSelection !== selection) return
        if (!sample.complete && spatialRetryAt == 0L) note("spatial read", "missing mode or stabilization")
        spatialRetryAt = if (sample.complete) 0L else SystemClock.uptimeMillis() + SPATIAL_RETRY_MS
        val keepError = old.failed && !manual && old.mode == sample.mode && old.stabilized == sample.stabilized
        publishSpatial(sample.copy(failed = keepError))
    }

    private fun publishSpatial(next: OneSSpatial) {
        val old = _state.value.oneSSpatial
        if (next == old) return
        if (!next.pending) {
            note("spatial sync", "mode ${next.mode}, stabilizer ${next.stabilized}, tracking ${next.tracking}, failed ${next.failed}")
        }
        _state.update { it.copy(oneSSpatial = next) }
        watchMode()
    }

    fun setOneSMode(mode: OneSMode) {
        if (mode != OneSMode.SideView) changeSpatial(OneSChange.Mode(mode))
    }

    fun setOneSStabilizer(enabled: Boolean) = changeSpatial(OneSChange.Stabilizer(enabled))

    private fun changeSpatial(change: OneSChange) {
        val token = selection
        val active = link ?: return
        if (!isOneS || nativeControlPending) return
        worker.post {
            fun current() = token === selection && workerSelection === token && link === active && isOneS
            if (!current() || !linkAllowed() || trackingBusy || silent || nativeControlPending) return@post
            val before = readSpatial(active, BRIGHTNESS_READ_MS)
            if (!current()) return@post
            val accepted = change.send(before) { id, value ->
                if (!current() || trackingBusy || !linkAllowed()) false
                else command(if (id == XrealProtocol.SET_SPATIAL_MODE) "spatial mode" else "follow stabilizer", id, value)
            }
            if (!current()) return@post
            if (accepted && change is OneSChange.Stabilizer) clearStabilizerRestore()
            publishSpatial(before.copy(pending = true))
            // A SET acknowledgement is not a mode reading. Give the display time to apply it.
            worker.postDelayed({
                if (current()) {
                    val after = if (linkAllowed()) readSpatial(active, BRIGHTNESS_READ_MS) else OneSSpatial()
                    if (current()) {
                        spatialRetryAt = 0L
                        publishSpatial(after.copy(failed = !change.matches(after)))
                        if (brightnessMonitor.observed) brightnessMonitor.onKey()
                    }
                }
            }, SPATIAL_SETTLE_MS)
        }
    }

    private val nativeControlPending: Boolean
        get() = _state.value.let { it.oneSSpatial.pending || it.oneSDisplay.pending }

    private fun screenFeedback(value: Feedback?) {
        worker.removeCallbacks(clearScreenFeedback)
        _state.update { it.copy(oneSDisplay = it.oneSDisplay.copy(feedback = value)) }
        if (value != null) worker.postDelayed(clearScreenFeedback, FEEDBACK_MS)
    }

    private fun syncDisplay(active: XrealLink, manual: Boolean) {
        fun current() = link === active && workerSelection === selection && !silent
        if (!current()) return
        val old = _state.value.oneSDisplay
        val now = SystemClock.uptimeMillis()
        val timeout = if (manual) BRIGHTNESS_READ_MS else BRIGHTNESS_SYNC_MS
        val fields = old.read { field ->
            val retry = screenRetryAt[field]
            if (!current() || (!manual && retry != null && now < retry)) return@read Reply.None
            val reply = active.get(field.getter, timeout)
            if (field.decode(reply) != null) {
                screenRetryAt.remove(field)
            } else {
                if (retry == null || manual) note("screen $field read", reply.said)
                screenRetryAt[field] = now + SPATIAL_RETRY_MS
            }
            reply
        }
        // Read the current diagonal even when the two rounded controls stayed put. This also
        // catches fine adjustments and a delayed response after changing the display format.
        if (!current()) return
        val next = if (fields.distanceMetres != null && (manual || now >= diagonalRetryAt)) {
            val report = active.get(XrealProtocol.GET_SCREEN_DIAGONAL, timeout)
            val inches = OneSDisplay.diagonal(report)
            if (inches == null && (diagonalRetryAt == 0L || manual)) note("screen diagonal", report.said)
            diagonalRetryAt = if (inches == null) now + TINT_RETRY_MS else 0L
            fields.copy(measuredInches = inches)
        } else fields
        if (!current() || (!manual && next == old)) return
        _state.update { it.copy(oneSDisplay = next) }
        note("screen sync", "size ${next.sizePercent}%, distance ${next.distanceMetres} m, " +
            "diagonal ${next.measuredInches} in, menu ${next.menu}, factor ${next.scale}, selected ${next.selectedPercent}")
    }

    fun setOneSScreenSize(percent: Int, atMetres: Int) = changeDisplay(Field.Size, percent, atMetres)
    fun setOneSScreenDistance(metres: Int) = changeDisplay(Field.Distance, metres)
    fun recenterOneS() = changeDisplay(null)

    /** Explicit actions only. A null field means one native recenter, never replayed or retried. */
    private fun changeDisplay(field: Field?, value: Int = 0, atMetres: Int? = null) {
        val token = selection
        val active = link ?: return
        val mode = _state.value.oneSSpatial.mode
        if (!isOneS || nativeControlPending || (mode != OneSMode.Anchor && mode != OneSMode.Follow)) return
        if (field != null && value !in field.stops) return
        if (field == Field.Size && (atMetres == null || _state.value.oneSDisplay.distanceMetres != atMetres)) return
        worker.post {
            fun current() = token === selection && workerSelection === token && link === active && isOneS
            fun writable() = current() && !silent && linkAllowed() && !trackingBusy && !nativeControlPending
            if (!writable()) return@post
            // Discard stale gestures on mode changes. Recheck the targeted getter before any SET.
            val sameMode = currentOneSMode() == mode
            val before = if (field != null && sameMode && writable()) {
                field.decode(active.get(field.getter, BRIGHTNESS_READ_MS))
            } else null
            // An inch label belongs to one row. Do not apply it after a glasses-side distance change.
            val sameDistance = field != Field.Size || (before != null && writable() &&
                Field.Distance.decode(active.get(Field.Distance.getter, BRIGHTNESS_READ_MS)) == atMetres)
            if (!current()) return@post
            if (!sameMode || !sameDistance || !writable() || (field != null && before == null)) {
                screenFeedback(Feedback.Rejected)
                brightnessMonitor.onKey()
                return@post
            }
            val id = field?.setter ?: XrealProtocol.RECENTER
            val body = field?.encode(value) ?: XrealProtocol.RECENTER_BODY
            val reply = ask { ask(id, body) }
            if (!current()) return@post
            val accepted = reply == Reply.Ok || reply is Reply.Number || reply is Reply.Decimal
            val what = if (field == null) "native recenter" else "screen $field"
            note(what, if (field == null) reply.said else "$before -> $value: ${reply.said}")
            screenFeedback(when {
                !accepted -> Feedback.Rejected
                field == null -> Feedback.Accepted
                else -> null
            })
            _state.update { it.copy(oneSDisplay = it.oneSDisplay.copy(pending = true)) }
            // A size or distance adjustment can change both values. Show only their readbacks.
            worker.postDelayed({
                if (current() && !silent) {
                    if (linkAllowed()) syncDisplay(active, manual = true)
                    else _state.update { it.copy(oneSDisplay = OneSDisplay()) }
                }
            }, SPATIAL_SETTLE_MS)
        }
    }

    // Generic VITURE controls do not address the native 1S screen.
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
    val imuInUse: Boolean get() = hostImu != null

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
            if (!closed && hostImu === want) want.sink.onSample(t, gx, gy, gz, ax, ay, az, temp, vsync, arrived)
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
        get() = when {
            currentCanvas == Canvas.UltraWide -> UiText(R.string.tracking_wide)
            isOneS -> controlUnavailable ?: OneSSpatial.trackingUnavailable(_state.value.oneSSpatial.mode)
            else -> controlUnavailable
        }

    override fun openImu(hz: Int, sink: ImuSink, onStopped: ((reason: UiText) -> Unit)?): Boolean {
        hostImuUnavailable?.let { log("Host IMU not available: $it"); return false }
        val want = HostImu(hz, sink, onStopped)
        if (!wanted.compareAndSet(null, want)) { log("Host IMU already in use"); return false }
        worker.post {
            if (hostImu !== want) return@post
            streamTries = 0
            if (link != null) startStream() else wantLink()
        }
        return true
    }

    override fun closeImu() {
        if (wanted.getAndSet(null) == null) return
        worker.post {
            if (hostImu != null) return@post // asked for again meanwhile
            closeStream("asked to stop")
            if (link != null) restoreStabilizer()
            afterStream()
        }
    }

    private fun startStream() {
        val want = hostImu ?: return
        if (link == null || stream?.want === want || workerSelection !== selection) return
        closeStream("a new request took its place")
        val c = config ?: return
        // The glasses can change mode after the last panel read, or before the first one.
        val mode = if (isOneS) currentOneSMode() else null
        if (silent || hostImu !== want || workerSelection !== selection) return
        OneSSpatial.trackingUnavailable(mode)?.let { reason ->
            publishSpatial(OneSSpatial(mode))
            return giveUpStream(want, reason)
        }
        val stabilizer = if (isOneS && mode != OneSMode.Follow) "unchanged (Follow not confirmed)" else stopStabilizer(c)
        if (silent || hostImu !== want || workerSelection !== selection) return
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
        afterStream()
        keepReport()
        runCatching { want.onStopped?.invoke(reason) }
    }

    /** Turns the glasses' picture stabilizer off, and keeps on record that it was on. Says what happened. */
    private fun stopStabilizer(c: XrealConfig): String {
        val was = ask { get(XrealProtocol.GET_STABILIZER) }
        note("stabilizer read", was.said)
        if (was !is Reply.Number || was.value != 1) return if (was == Reply.Ok || was is Reply.Number) "was off" else "not read (${was.said})"
        // A restore after a crash must be limited to this pair, even if a different one is used in between.
        if (c.serialHash.isBlank()) return "left on (unknown pair)"
        if (!prefs.edit().putBoolean(KEY_STABILIZER + c.serialHash, true).commit()) return "left on (could not save)"
        return if (command("stabilizer", XrealProtocol.SET_STABILIZER, 0)) "turned off for the stream" else "did not turn off"
    }

    private fun currentOneSMode(): OneSMode? =
        OneSSpatial.modeOf(ask { get(XrealProtocol.GET_SPATIAL_MODE, BRIGHTNESS_READ_MS) })

    private fun clearStabilizerRestore() {
        val pair = config ?: return
        if (pair.serialHash.isBlank()) return
        val edit = prefs.edit().remove(KEY_STABILIZER + pair.serialHash)
        if (pair.matchesSerialHash(prefs.getString(KEY_STABILIZER, null))) edit.remove(KEY_STABILIZER)
        edit.apply()
    }

    private fun restoreStabilizer() {
        val pair = config ?: return
        val key = KEY_STABILIZER + pair.serialHash
        if (pair.serialHash.isBlank()) return
        // Older builds saved one serial hash under the unsuffixed key. Keep it until restoration succeeds.
        if (!prefs.getBoolean(key, false) && !pair.matchesSerialHash(prefs.getString(KEY_STABILIZER, null))) return
        if (isOneS) {
            val mode = currentOneSMode() ?: return // Retry later if the link was unavailable.
            if (mode != OneSMode.Follow) {
                // Respect a switch made with the glasses' buttons during host tracking.
                clearStabilizerRestore()
                return
            }
        }
        if (command("stabilizer", XrealProtocol.SET_STABILIZER, 1, restoring = true)) clearStabilizerRestore()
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
        if (model != null) now() + network.report(model)
        else prefs.getString(KEY_REPORT, null)?.let { listOf("(from the last time they were plugged in)") + it.split("\n") }.orEmpty()

    private fun capabilities(m: XrealModel?, fov: Float? = null) = GlassesCapabilities(
        canvases = setOf(Canvas.Standard, Canvas.Sbs3D), brightness = true, dimming = true,
        tintScale = TintScale.ThreeLevels,
        hostImu = true, hostImuVerified = false, ownTrackingByHand = true,
        // The pair's own; before the connection the one read last from this model, or XREAL's figure.
        fovDiagonalDeg = fov ?: m?.let { prefs.getFloat(KEY_FOV + it.pid, 0f).takeIf { f -> f > 0f } ?: it.fovDiagonalDeg },
    )

    private companion object {
        const val CONNECT_MS = 3_000
        const val CONFIG_MS = 6_000L
        const val BRIGHTNESS_READ_MS = 400L
        const val BRIGHTNESS_SYNC_MS = 120L
        const val TINT_RETRY_MS = 5_000L
        const val SPATIAL_RETRY_MS = 1_500L
        const val SPATIAL_SETTLE_MS = 180L
        const val MODE_RECHECK_MS = 2_000L
        const val FEEDBACK_MS = 2_500L
        /** From the plug-in until the phone must have brought the network up, and the wait when asked later. */
        const val RECHECK_MS = 1_200L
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
