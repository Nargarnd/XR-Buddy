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

    /** 3D was asked for and can't be shown: the session takes the 3D mode back ([GlassesController.onWideGivenUp]). */
    @Volatile var onWideGivenUp: ((Canvas) -> Unit)? = null

    override var autoConnect: Boolean = false
    override var releaseWhenIdle: Boolean = true
        set(value) { field = value; worker.post { scheduleIdleRelease() } }
    override var preferredDisplayMode: Int = Viture.NATIVE_DISPLAY_1920_1080_60
    override var onPreferredDisplayModeChanged: ((Int) -> Unit)? = null

    // ---- the glasses on USB --------------------------------------------------------

    @Volatile private var model: XrealModel? = null
    @Volatile private var device: UsbDevice? = null
    private var pluggedAt = 0L

    /** Debug builds (diag `xreal:sim`): glasses that are a program at this address, with no USB device. */
    @Volatile private var simulated: String? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val d = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java) ?: return
            if (d.vendorId != XrealProtocol.VENDOR_ID) return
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
            network.stop()
            // A stream asked for stays asked for: some phones see the glasses leave and come back at a
            // display re-plug. The session's end takes it back ([closeImu]).
            worker.post { teardownLocked("unplugged"); pending.clear(); displayMode = -1; asked = null; askedWide = null; _state.value = GlassesState() }
            return
        }
        log("XREAL: ${m.name} on USB (pid 0x${m.pids.first().toString(16)}); control over their USB network, NOT verified on real glasses")
        pluggedAt = SystemClock.uptimeMillis()
        if (simulated == null) network.start()
        // After a re-plug that was too short for a detach to be seen: the old connection is dead.
        worker.post {
            teardownLocked("plugged in again")
            tries = 0
            _state.update { GlassesState(device = d, marketName = m.name, displayMode = it.displayMode) }
            if (hostImu != null) connectLocked()
        }
        _usbPresent.value = true
    }

    /** Diag `xreal:sim` (debug builds): takes the program at [host] for a One, until null. */
    fun simulate(host: String?) {
        simulated = host
        if (host == null) { device = null; present(null, null); lookOnUsb() } else present(null, XrealModel.ALL.first())
    }
    val isSimulated: Boolean get() = simulated != null

    // ---- the display -----------------------------------------------------------------

    /** The mode of the glasses' display as one of the app's codes; -1 while there was none yet. */
    @Volatile private var displayMode = -1
    private class Asked(val canvas: Canvas, val until: Long)
    @Volatile private var asked: Asked? = null
    /** What a 3840-wide display is since the app asked for it; null: what [showDisplay] was told. */
    @Volatile private var askedWide: Canvas? = null

    /** The glasses display in use: its width, and what a wide one means when the app did not ask for it. */
    fun showDisplay(width: Int, wideIsSbs: Boolean) {
        if (width <= 0) return
        val mode = when {
            width < 3840 -> Viture.NATIVE_DISPLAY_1920_1080_60
            (askedWide ?: if (wideIsSbs) Canvas.Sbs3D else Canvas.UltraWide) == Canvas.Sbs3D -> Viture.NATIVE_DISPLAY_3D_SBS_3840_1080_60
            else -> Viture.NATIVE_DISPLAY_ULTRAWIDE_3840_1080_60
        }
        displayMode = mode
        _state.update { it.copy(displayMode = mode) }
    }

    override val currentCanvas: Canvas?
        get() = asked?.takeIf { SystemClock.uptimeMillis() < it.until }?.canvas ?: Canvas.of(displayMode)

    override fun setCanvas(canvas: Canvas) {
        if (canvas == Canvas.UltraWide) { log("XREAL: ultrawide is chosen with the glasses' buttons"); return }
        val sbs = canvas == Canvas.Sbs3D
        val a = Asked(canvas, SystemClock.uptimeMillis() + ASKED_MS)
        asked = a
        askedWide = if (sbs) canvas else null
        run {
            if (asked !== a) return@run // a newer one is on its way
            if (!command("canvas ${canvas.label}", XrealProtocol.SET_INPUT_MODE, if (sbs) XrealProtocol.INPUT_SBS else XrealProtocol.INPUT_REGULAR)) {
                canvasFailed(a)
                return@run
            }
            val sent = Asked(canvas, SystemClock.uptimeMillis() + CANVAS_MS)
            asked = sent
            worker.postDelayed({ checkCanvas(sent) }, CANVAS_MS)
        }
    }

    /** Worker thread only. Whether the phone shows what [setCanvas] asked for, once it had its time. */
    private fun checkCanvas(a: Asked) {
        if (asked !== a) return
        asked = null
        scheduleIdleRelease()
        val shown = Canvas.of(displayMode)
        if (shown == a.canvas) { log("XREAL: canvas ${a.canvas.label}: the phone shows it"); return }
        note("canvas ${a.canvas.label}", "taken, but the phone's display did not follow in ${CANVAS_MS / 1000} s")
        _state.update { it.copy(lastError = UiText(R.string.xreal_canvas_not_shown)) }
        canvasFailed(a)
        // One picture again, or they would split a flat one between the eyes.
        if (a.canvas == Canvas.Sbs3D && link != null) command("canvas ${Canvas.Standard.label}", XrealProtocol.SET_INPUT_MODE, XrealProtocol.INPUT_REGULAR)
    }

    private fun canvasFailed(a: Asked) {
        if (asked === a) asked = null
        askedWide = null
        if (a.canvas == Canvas.Sbs3D) onWideGivenUp?.invoke(a.canvas)
    }

    // ---- the control connection --------------------------------------------------------

    /** Worker thread only, as everything below but the [Volatile] ones. */
    @Volatile private var link: XrealLink? = null
    private val pending = ArrayList<() -> Unit>()
    @Volatile private var config: XrealConfig? = null
    private var waitUntil = 0L
    /** Connections that ended by themselves since the plug-in or the last [connect]. */
    private var tries = 0
    private var lastFailure = ""
    private var refusedLogged = false

    override fun connect() { worker.post { tries = 0; connectLocked(); scheduleIdleRelease() } }
    override fun applyStandardMode(dof: Int) = connect()

    /** Runs [action] on the worker with the connection open, opening it first when needed. */
    private fun run(action: () -> Unit) {
        worker.post {
            if (link != null) action() else { pending += action; connectLocked() }
            scheduleIdleRelease()
        }
    }

    private fun connectLocked() {
        if (link != null) return
        if (!_usbPresent.value) {
            dropPending()
            _state.update { it.copy(phase = GlassesPhase.Disconnected, lastError = UiText(R.string.xreal_replug)) }
            return
        }
        if (!linkAllowed()) {
            if (!refusedLogged) log("XREAL: the glasses are in use by another XR Buddy build; not connecting")
            refusedLogged = true
            dropPending()
            return
        }
        refusedLogged = false
        val via = network.find()
        if (via == null && simulated == null) {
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
            return failed(UiText(R.string.xreal_no_answer, e.said()), "no connection to port ${XrealProtocol.CONTROL_PORT} over $name: ${e.said()}")
        }
        lateinit var opened: XrealLink
        val ready = CountDownLatch(1)
        opened = XrealLink(socket) { why -> ready.await(); worker.post { if (link === opened) linkClosed(why) } }
        link = opened
        ready.countDown()

        val firmware = opened.get(XrealProtocol.GET_FIRMWARE)
        val dsp = opened.get(XrealProtocol.GET_DSP_FIRMWARE)
        val t1 = SystemClock.uptimeMillis()
        val json = opened.get(XrealProtocol.GET_CONFIG, CONFIG_MS)
        val t2 = SystemClock.uptimeMillis()
        if (firmware == Reply.None && dsp == Reply.None && json == Reply.None) {
            link = null
            opened.close()
            return failed(UiText(R.string.xreal_no_answer, NO_REPLY), "connected over $name, but no request was answered")
        }
        val c = if (json is Reply.Text) XrealConfig.parse(json.text) else XrealConfig.nominal("not given (${json.said})")
        config = c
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

    private fun IOException.said() = "${javaClass.simpleName}${message?.let { ": $it" }.orEmpty()}"

    private val networkWait = Runnable {
        waitUntil = 0L
        if (link == null && _usbPresent.value) {
            if (network.find() != null) connectLocked()
            else failed(UiText(R.string.xreal_no_network), "the phone did not bring up the glasses' USB network")
        }
    }

    private fun stopWaiting() { waitUntil = 0L; worker.removeCallbacks(networkWait) }

    /** Worker thread only. The phone's networks changed: the glasses' came, or went. */
    private fun networkChanged() {
        if (simulated != null || !_usbPresent.value) return
        if (network.find() == null) { if (link != null) linkClosed("the glasses' USB network went away"); return }
        if (waitUntil != 0L) connectLocked()
        // It came after the wait was over: the controls are not greyed out any more.
        else if (link == null && _state.value.phase == GlassesPhase.Error) {
            log("XREAL: the glasses' USB network is there now")
            _state.update { it.copy(phase = GlassesPhase.Disconnected, lastError = null) }
            if (autoConnect) connectLocked()
        }
    }

    private fun failed(reason: UiText, detail: String) {
        if (detail != lastFailure) {
            note("connection", "failed: $detail")
            network.report().forEach { log("XREAL:   $it") }
            keepReport()
        }
        lastFailure = detail
        _state.update { it.copy(phase = GlassesPhase.Error, lastError = reason) }
        dropPending()
    }

    /** The connection will not open for what waits for it. */
    private fun dropPending() {
        pending.clear()
        asked?.let(::canvasFailed)
        giveUpStream(_state.value.lastError ?: UiText(R.string.link_not_open))
    }

    /** The connection ended by itself: opened again a few times while something needs it. */
    private fun linkClosed(why: String) {
        note("connection", "ended: $why")
        teardownLocked("the connection ended")
        _state.update { it.copy(phase = GlassesPhase.Disconnected) }
        if (!_usbPresent.value || (releaseWhenIdle && hostImu == null)) return
        if (++tries > RETRIES) return failed(UiText(R.string.xreal_no_answer, why), "ended $tries times: $why")
        worker.postDelayed({ connectLocked() }, RETRY_MS)
    }

    private fun teardownLocked(why: String) {
        stopWaiting()
        closeStream(why)
        link?.close()
        link = null
    }

    private val idleRelease = Runnable {
        if (link == null || !releaseWhenIdle || hostImu != null || pending.isNotEmpty() || asked != null) return@Runnable
        log("XREAL: idle; the connection closes until it is needed")
        teardownLocked("idle")
        _state.update { it.copy(phase = GlassesPhase.Disconnected, lastError = null) }
    }

    private fun scheduleIdleRelease() {
        worker.removeCallbacks(idleRelease)
        if (releaseWhenIdle) worker.postDelayed(idleRelease, IDLE_MS)
    }

    /** The other build holds the glasses: closes this one's connection, waiting at most [timeoutMs]. */
    fun closeIfRefused(timeoutMs: Long) {
        if (link == null) return
        val done = CountDownLatch(1)
        worker.post {
            if (link != null && !linkAllowed()) {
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

    /** Worker thread only, with a connection. False when the glasses did not do it. */
    private fun command(what: String, id: Int, value: Int): Boolean {
        val r = link?.set(id, value) ?: Reply.None
        note(what, "$value: ${r.said}")
        val done = r == Reply.Ok || r is Reply.Number
        _state.update { it.copy(lastError = if (done) null else UiText(R.string.link_refused, "$what: ${r.said}")) }
        return done
    }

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
    @Volatile private var hostImu: HostImu? = null

    /** One connection to the sensor's port, read by a thread of its own. */
    private inner class Stream(val want: HostImu, private val socket: Socket, sampler: (ImuSink) -> XrealSampler, val watch: ImuWatch) {
        private val sampler = sampler { t, gx, gy, gz, ax, ay, az, temp, vsync, arrived ->
            watch.onSample(t, gx, gy, gz, ax, ay, az, temp, arrived)
            if (!closed) want.sink.onSample(t, gx, gy, gz, ax, ay, az, temp, vsync, arrived)
        }
        private val reports = XrealReports(socket.getInputStream(), SystemClock::elapsedRealtimeNanos)
        @Volatile private var closed = false

        fun start() = thread(name = "xreal-imu", isDaemon = true) {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
            val why = try {
                while (reports.next()) if (reports.isImu) sampler.add(reports) else if (reports.isMagnetometer) watch.sawMagnetometer()
                "the glasses closed it"
            } catch (e: IOException) { e.said() }
            if (!closed) worker.post { if (stream === this@Stream) streamEnded(why) }
        }

        fun close() { closed = true; runCatching { socket.close() } }
        fun describe() = "  stream: ${sampler.lost} report(s) lost by their number, ${sampler.odd} with values that are no numbers, ${reports.skipped} byte(s) between reports skipped"
    }
    @Volatile private var stream: Stream? = null
    private var streamTries = 0

    override val hostImuUnavailable: UiText?
        // In ultrawide the glasses move the picture themselves.
        get() = if (currentCanvas == Canvas.UltraWide) UiText(R.string.tracking_wide) else controlUnavailable

    override fun openImu(hz: Int, sink: ImuSink, onStopped: ((reason: UiText) -> Unit)?): Boolean {
        hostImuUnavailable?.let { log("Host IMU not available: $it"); return false }
        hostImu = HostImu(hz, sink, onStopped)
        worker.post { streamTries = 0; if (link != null) startStream() else connectLocked() }
        return true
    }

    override fun closeImu() {
        if (hostImu == null) return
        hostImu = null
        worker.post {
            if (hostImu != null) return@post // asked for again meanwhile
            closeStream("asked to stop")
            if (link != null) restoreStabilizer()
            scheduleIdleRelease()
        }
    }

    private fun startStream() {
        val want = hostImu ?: return
        val l = link ?: return
        if (stream?.want === want) return
        closeStream("a new request took its place")
        val c = config ?: return
        val stabilizer = stopStabilizer(l)
        val socket = try { open(network.find(), XrealProtocol.SENSOR_PORT).apply { soTimeout = SILENT_MS } }
            catch (e: IOException) { return streamEnded("no connection to port ${XrealProtocol.SENSOR_PORT}: ${e.said()}") }
        val every = XrealSampler.every(want.hz)
        val hz = XrealReports.RATE_HZ / every
        val axes = hostImuAxes ?: HostImuAxes(XrealSampler.AXES, null, XrealSampler.AXES)
        val s = _state.value
        val header = listOf(
            "Host IMU stream: ${s.marketName} pid 0x${model?.pids?.first()?.toString(16)} (XREAL One series), firmware ${s.firmware.ifEmpty { "not read" }}, link ${if (simulated != null) "simulated" else "USB network"}, NOT verified on this model",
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
        if (hostImu == null) return
        if (++streamTries > RETRIES) giveUpStream(UiText(R.string.tracking_no_stream, why))
        else worker.postDelayed({ startStream() }, RETRY_MS)
    }

    private fun giveUpStream(reason: UiText) {
        val want = hostImu ?: return
        hostImu = null
        log("Host IMU: stopped ($reason)")
        if (link != null) restoreStabilizer()
        keepReport()
        runCatching { want.onStopped?.invoke(reason) }
    }

    /** Turns the glasses' picture stabilizer off, and keeps on record that it was on. Says what happened. */
    private fun stopStabilizer(l: XrealLink): String {
        val was = l.get(XrealProtocol.GET_STABILIZER)
        note("stabilizer read", was.said)
        if (was !is Reply.Number || was.value != 1) return if (was == Reply.Ok || was is Reply.Number) "was off" else "not read (${was.said})"
        prefs.edit().putBoolean(KEY_STABILIZER, true).commit() // before the command: also after a crash it comes back
        return if (command("stabilizer", XrealProtocol.SET_STABILIZER, 0)) "turned off for the stream" else "did not turn off"
    }

    private fun restoreStabilizer() {
        if (!prefs.getBoolean(KEY_STABILIZER, false)) return
        if (command("stabilizer", XrealProtocol.SET_STABILIZER, 1)) prefs.edit().remove(KEY_STABILIZER).apply()
    }

    private val pid: Int? get() = model?.pids?.first()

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

    private fun note(what: String, result: String) {
        log("XREAL: $what: $result")
        results[what] = result
    }

    private fun now(): List<String> = buildList {
        add("${_state.value.marketName} pid 0x${pid?.toString(16)}${if (simulated != null) " (simulated)" else ""}; phase ${_state.value.phase}")
        synchronized(results) { results.forEach { (k, v) -> add("$k: $v") } }
        config?.let { add(it.describe()) }
        link?.let { add("messages nobody asked for: ${it.unasked()}") }
        stream?.let { s -> addAll(s.watch.report()); add(s.describe()) } ?: addAll(lastStream)
    }

    private fun keepReport() {
        if (model == null) return
        prefs.edit().putString(KEY_REPORT, now().joinToString("\n")).apply()
    }

    /** For the device report: what the glasses answered, now or the last time they were there. Empty when no XREAL One ever was. No identifiers. */
    fun report(): List<String> =
        if (model != null) now() + network.report()
        else prefs.getString(KEY_REPORT, null)?.let { listOf("(from the last time they were plugged in)") + it.split("\n") }.orEmpty()

    private fun capabilities(m: XrealModel?, fov: Float? = null) = GlassesCapabilities(
        canvases = setOf(Canvas.Standard, Canvas.Sbs3D), brightness = true, dimming = true,
        hostImu = true, hostImuVerified = false, ownTrackingByHand = true, fovDiagonalDeg = fov ?: m?.fovDiagonalDeg,
    )

    private companion object {
        const val CONNECT_MS = 3_000
        const val CONFIG_MS = 6_000L
        /** From the plug-in until the phone must have brought the network up, and the wait when asked later. */
        const val NETWORK_MS = 15_000L
        const val NETWORK_AGAIN_MS = 5_000L
        const val IDLE_MS = 15_000L
        const val RETRY_MS = 1_000L
        const val RETRIES = 3
        /** A stream without a report this long is dead. */
        const val SILENT_MS = 3_000
        /** 10 s of samples: a stream that ends after it starts counting its tries anew. */
        const val ENOUGH_SAMPLES = 5_000L
        /** How long a canvas asked for counts while its command waits, and the display's time to follow. */
        const val ASKED_MS = 30_000L
        const val CANVAS_MS = 10_000L
        const val NO_REPLY = "no reply"
        const val KEY_STABILIZER = "stabilizerWasOn"
        const val KEY_REPORT = "lastReport"
    }
}
