package dev.nargarnd.xrbuddy.session

import android.hardware.usb.UsbDevice
import dev.nargarnd.xrbuddy.glasses.Canvas
import dev.nargarnd.xrbuddy.glasses.DisplayOnlyGlasses
import dev.nargarnd.xrbuddy.glasses.GlassesBatch
import dev.nargarnd.xrbuddy.glasses.GlassesCapabilities
import dev.nargarnd.xrbuddy.glasses.GlassesController
import dev.nargarnd.xrbuddy.glasses.GlassesState
import dev.nargarnd.xrbuddy.glasses.OneSMode
import dev.nargarnd.xrbuddy.glasses.XrGlasses
import dev.nargarnd.xrbuddy.glasses.XrealGlasses
import dev.nargarnd.xrbuddy.text.UiText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * One driver owns a display at a time. Prefer the One series USB network controller on
 * compatible hardware. A 1S with only its display identified can still supply motion.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GlassesSelector(
    context: android.content.Context,
    val viture: GlassesController,
    val xreal: XrealGlasses,
    private val displays: GlassesDisplayMonitor,
    private val store: GlassesDisplayStore,
    scope: CoroutineScope,
    private val log: (String) -> Unit,
) : XrGlasses {

    private val generic = DisplayOnlyGlasses()
    private val one = Xreal1sGlasses(context, log)
    // Deliberately in memory. Some phones use the same generic EDID for every HDMI device.
    private val manual1s = MutableStateFlow<GlassesDisplayMonitor.Info?>(null)
    private var selected1s: GlassesDisplayMonitor.Info? = null
    private var controlling = false
    @Volatile private var sessionAutoConnect = false
    val isXreal1s get() = current === one
    val isXrealControl get() = current === xreal && manual1s.value == null
    val isXrealTracking get() = isXreal1s || isXrealControl
    val xrealImuInUse get() = xreal.imuInUse || one.imuInUse
    val xrealFailure get() = one.failure
    val canChoose1sReadOnly get() = canChooseReadOnly(displays.display.value, store.forceGeneric.value,
        viture.usbPresent.value, xreal.usbPresent.value, xreal.isOneS, xreal.isSimulated)

    fun xrealReport() = when {
        isXrealControl -> xreal.report().joinToString("\n")
        !isXreal1s -> "XREAL 1S not selected"
        manual1s.value != null -> one.report() + " (selected for this connection)"
        else -> one.report()
    }

    /** Switching readers mid-stream would leave the tracker listening to the previous one. */
    fun tryXreal1s(enable: Boolean): Boolean {
        if (xrealImuInUse || (enable && !canChoose1sReadOnly)) return false
        manual1s.value = displays.display.value.takeIf { enable }
        return true
    }

    val active: StateFlow<XrGlasses> = combine(
        displays.display, store.forceGeneric, viture.usbPresent, xreal.usbModel, manual1s,
    ) { d, force, usb, model, manual ->
        val xrealUsb = model != null
        val tried = d?.samePlugAs(manual) == true &&
            canChooseReadOnly(d, force, usb, xrealUsb, model?.isOneS == true, xreal.isSimulated)
        if (manual != null && !tried) manual1s.compareAndSet(manual, null)
        val driver = select(d, force, usb, xrealUsb, model?.isOneS == true, xreal.isSimulated, tried,
            dev.nargarnd.xrbuddy.glasses.GlassesBridge.available)
        val useOne = driver == Driver.READ_ONLY
        // A mode switch can briefly remove USB. Leave the controller's restoration timer intact.
        if (controlling && driver != Driver.XREAL && (xrealUsb || force || tried || usb)) {
            xreal.autoConnect = false
            xreal.deselect()
        }
        controlling = driver == Driver.XREAL
        if (!useOne || selected1s?.samePlugAs(d) == false) one.detached()
        selected1s = d.takeIf { useOne }
        val sbs = d?.let { store.wideIsSbs(it.key, it.model?.wideIsSbs ?: true) } ?: true
        if (d != null) {
            if (useOne) one.update(d.width, d.height, sbs)
            else generic.update(d.productName.ifEmpty { d.name }, d.width, sbs)
        }
        xreal.showDisplay(if (controlling) d?.width ?: 0 else 0, sbs)
        when (driver) {
            Driver.XREAL -> xreal
            Driver.READ_ONLY -> one
            Driver.VITURE -> viture
            Driver.DISPLAY -> generic
        }
    }.stateIn(scope, SharingStarted.Eagerly, viture)

    init {
        scope.launch {
            var last: XrGlasses = viture
            active.collect { g ->
                if (g !== last) {
                    if (g === xreal) {
                        xreal.autoConnect = sessionAutoConnect
                        if (sessionAutoConnect && isXrealControl) xreal.connect() else xreal.resumeAfterSelection()
                    }
                    log(when (g) {
                        viture -> "Glasses: VITURE (" + viture.link.kind + " control)"
                        one -> one.report()
                        xreal -> "Glasses: XREAL One series (USB network control)"
                        else -> "Glasses: display-only"
                    })
                }
                last = g
            }
        }
    }

    private val current get() = active.value

    override val state: StateFlow<GlassesState> = active.flatMapLatest { it.state }.stateIn(scope, SharingStarted.Eagerly, viture.state.value)
    override val capabilities: StateFlow<GlassesCapabilities> =
        active.flatMapLatest { it.capabilities }.stateIn(scope, SharingStarted.Eagerly, viture.capabilities.value)
    override val usbPresent: StateFlow<Boolean> = active.flatMapLatest { it.usbPresent }.stateIn(scope, SharingStarted.Eagerly, viture.usbPresent.value)

    override val currentCanvas: Canvas? get() = current.currentCanvas
    override val canvasPending: Boolean get() = current.canvasPending

    // Session preferences belong to the VITURE controller (they persist across plugs); display-only
    // glasses ignore them anyway.
    override var autoConnect: Boolean
        get() = current.autoConnect
        set(value) {
            sessionAutoConnect = value
            current.autoConnect = value
            if (!value) xreal.autoConnect = false
        }
    override var releaseWhenIdle: Boolean
        get() = viture.releaseWhenIdle
        set(value) { viture.releaseWhenIdle = value; xreal.releaseWhenIdle = value }
    override var preferredDisplayMode: Int
        get() = viture.preferredDisplayMode
        set(value) { viture.preferredDisplayMode = value }
    override var onPreferredDisplayModeChanged: ((Int) -> Unit)?
        get() = viture.onPreferredDisplayModeChanged
        set(value) { viture.onPreferredDisplayModeChanged = value }

    override fun findGlasses(): UsbDevice? = current.findGlasses()
    override fun connect() = current.connect()
    override fun askPermissionAgain() = current.askPermissionAgain()
    override val permissionPending: Boolean get() = current.permissionPending
    override val permissionDenied: Boolean get() = current.permissionDenied
    // No glasses at all (no display, nothing on USB): nothing to explain yet.
    override val controlUnavailable: UiText?
        get() = if (displays.display.value == null && !usbPresent.value) null else current.controlUnavailable
    override val wideCanvas: Canvas
        get() = displays.display.value?.let { d -> if (store.wideIsSbs(d.key, d.model?.wideIsSbs ?: true)) Canvas.Sbs3D else Canvas.UltraWide }
            ?: Canvas.Sbs3D
    override val hostImuUnavailable: UiText? get() = current.hostImuUnavailable
    override fun openImu(hz: Int, sink: dev.nargarnd.xrbuddy.glasses.ImuSink, onStopped: ((reason: UiText) -> Unit)?): Boolean =
        current.openImu(hz, sink, onStopped)
    // Always the VITURE controller too: the glasses in use can change while the stream is open.
    override fun closeImu() { one.closeImu(); xreal.closeImu(); viture.closeImu() }
    override val hostImuAxes: dev.nargarnd.xrbuddy.glasses.HostImuAxes? get() = current.hostImuAxes
    override fun setHostImuAxes(axes: dev.nargarnd.xrbuddy.glasses.ImuAxes?): UiText? = current.setHostImuAxes(axes)
    // Only VITURE glasses take a refresh rate from the app; the session keeps the preference.
    override fun setPrefer120Hz(on: Boolean) {
        if (current !== viture) return
        if (viture.prefer120Hz != on) onModeAsked?.invoke()
        viture.setPrefer120Hz(on)
    }
    override fun setCanvas(canvas: Canvas) { onModeAsked?.invoke(); current.setCanvas(canvas) }

    /**
     * The app asked the glasses for another canvas or refresh rate: the display re-plugs, and the
     * session restarts that follow are expected ([RestartGuard.excuse]).
     */
    @Volatile var onModeAsked: (() -> Unit)? = null
    override fun applyStandardMode(dof: Int) = current.applyStandardMode(dof)
    override fun setDof(dof: Int) = current.setDof(dof)
    override fun setOneSMode(mode: OneSMode) = current.setOneSMode(mode)
    override fun setOneSStabilizer(enabled: Boolean) = current.setOneSStabilizer(enabled)
    override fun setOneSScreenSize(percent: Int, atMetres: Int) = current.setOneSScreenSize(percent, atMetres)
    override fun setOneSScreenDistance(metres: Int) = current.setOneSScreenDistance(metres)
    override fun recenterOneS() = current.recenterOneS()
    override fun recenter() = current.recenter()
    override fun setBrightness(level: Int) = current.setBrightness(level)
    override fun refreshBrightness() = current.refreshBrightness()
    override fun observeBrightness(): () -> Unit = current.observeBrightness()
    override fun setVolume(level: Int) = current.setVolume(level)
    override fun setFilmSteps(steps: Int) = current.setFilmSteps(steps)
    override fun setDisplaySize(size: Int) = current.setDisplaySize(size)
    override fun setDisplayDistance(d: Int) = current.setDisplayDistance(d)
    override fun setSideMode(on: Boolean) = current.setSideMode(on)
    override fun applyBatch(b: GlassesBatch) = current.applyBatch(b)

    internal enum class Driver { DISPLAY, VITURE, XREAL, READ_ONLY }

    companion object {
        internal fun isXreal(d: GlassesDisplayMonitor.Info?, vitureUsb: Boolean, simulated: Boolean): Boolean =
            simulated || (!vitureUsb && (d == null || d.xreal1s || d.xrealOne || d.canTry1s))

        internal fun canChooseReadOnly(
            d: GlassesDisplayMonitor.Info?, force: Boolean, vitureUsb: Boolean,
            xrealUsb: Boolean, oneS: Boolean, simulated: Boolean,
        ) = !force && !vitureUsb && !simulated && d != null &&
            if (xrealUsb) oneS && (d.xreal1s || d.canTry1s) else d.canTry1s

        internal fun select(
            d: GlassesDisplayMonitor.Info?, force: Boolean, vitureUsb: Boolean, xrealUsb: Boolean,
            oneS: Boolean, simulated: Boolean, tried: Boolean, vitureSdk: Boolean,
        ): Driver = when {
            force -> Driver.DISPLAY
            tried && canChooseReadOnly(d, force, vitureUsb, xrealUsb, oneS, simulated) -> Driver.READ_ONLY
            xrealUsb && isXreal(d, vitureUsb, simulated) &&
                (simulated || d == null || d.canTry1s || d.xreal1s == oneS) -> Driver.XREAL
            d == null || vitureUsb || (d.viture && vitureSdk) -> Driver.VITURE
            !xrealUsb && d.xreal1s -> Driver.READ_ONLY
            else -> Driver.DISPLAY
        }
    }
}
