package dev.nargarnd.xrbuddy.session

import android.hardware.usb.UsbDevice
import dev.nargarnd.xrbuddy.glasses.Canvas
import dev.nargarnd.xrbuddy.glasses.DisplayOnlyGlasses
import dev.nargarnd.xrbuddy.glasses.GlassesBatch
import dev.nargarnd.xrbuddy.glasses.GlassesCapabilities
import dev.nargarnd.xrbuddy.glasses.GlassesController
import dev.nargarnd.xrbuddy.glasses.GlassesState
import dev.nargarnd.xrbuddy.glasses.XrGlasses
import dev.nargarnd.xrbuddy.glasses.XrealGlasses
import dev.nargarnd.xrbuddy.text.UiText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The [XrGlasses] the app uses: the VITURE controller when the glasses are VITURE (or nothing is
 * plugged in, so a VITURE pair appearing on USB is handled as before), [XrealGlasses] while XREAL One
 * glasses are on USB, display-only glasses for any other glasses display. [GlassesDisplayStore.forceGeneric] makes VITURE glasses display-only too,
 * to try the generic path on VITURE hardware.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GlassesSelector(
    val viture: GlassesController,
    val xreal: XrealGlasses,
    private val displays: GlassesDisplayMonitor,
    private val store: GlassesDisplayStore,
    scope: CoroutineScope,
    private val log: (String) -> Unit,
) : XrGlasses {

    private val generic = DisplayOnlyGlasses()

    /** The implementation in use. */
    val active: StateFlow<XrGlasses> = combine(displays.display, store.forceGeneric, viture.usbPresent, xreal.usbPresent) { d, force, usb, xrealUsb ->
        // Without VITURE's SDK in the build, only models XR Buddy's own protocol drives (usb = one of
        // them is on USB) get VITURE control; other VITURE glasses are display-only (controls greyed).
        val isViture = d == null || usb || (d.viture && dev.nargarnd.xrbuddy.glasses.GlassesBridge.available)
        if (d != null) {
            val wideIsSbs = store.wideIsSbs(d.key, d.model?.wideIsSbs ?: true)
            generic.update(d.productName.ifEmpty { d.name }, d.width, wideIsSbs)
            xreal.showDisplay(d.width, wideIsSbs)
        } else xreal.showDisplay(0, wideIsSbs = true)
        when {
            force -> generic
            xrealUsb && isXreal(d, usb, xreal.isSimulated) -> xreal
            isViture -> viture
            else -> generic
        }
    }.stateIn(scope, SharingStarted.Eagerly, viture)

    init {
        scope.launch {
            var last: XrGlasses = viture
            active.collect { g ->
                if (g !== last) {
                    // A display drop alone leaves the USB controller selected. Drop pending
                    // writes only if another driver takes over while XREAL is still on USB.
                    if (last === xreal && xreal.usbPresent.value) xreal.deselect()
                    if (g === xreal) {
                        if (xreal.autoConnect) xreal.connect() else xreal.resumeAfterSelection()
                    }
                    log(when { g === viture -> "Glasses: VITURE (${viture.link.kind} control)"; g === xreal -> "Glasses: XREAL One series (USB network control)"; else -> "Glasses: display-only" })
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
        set(value) { current.autoConnect = value; xreal.autoConnect = value }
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
    // Every one: the glasses in use can change while the stream is open.
    override fun closeImu() { viture.closeImu(); xreal.closeImu() }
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
    override fun recenter() = current.recenter()
    override fun setBrightness(level: Int) = current.setBrightness(level)
    override fun setVolume(level: Int) = current.setVolume(level)
    override fun setFilmSteps(steps: Int) = current.setFilmSteps(steps)
    override fun setDisplaySize(size: Int) = current.setDisplaySize(size)
    override fun setDisplayDistance(d: Int) = current.setDisplayDistance(d)
    override fun setSideMode(on: Boolean) = current.setSideMode(on)
    override fun applyBatch(b: GlassesBatch) = current.applyBatch(b)

    companion object {
        /**
         * XREAL One glasses are on USB: whether the display in use is theirs. VITURE glasses there too
         * keep the app ([vitureUsb]), and so does a display of another brand; a simulated pair
         * ([simulated], debug builds) stands in for whatever is plugged in.
         */
        internal fun isXreal(d: GlassesDisplayMonitor.Info?, vitureUsb: Boolean, simulated: Boolean): Boolean =
            simulated || (!vitureUsb && (d == null || d.model == null || d.model.brand == KnownGlasses.XREAL))
    }
}
