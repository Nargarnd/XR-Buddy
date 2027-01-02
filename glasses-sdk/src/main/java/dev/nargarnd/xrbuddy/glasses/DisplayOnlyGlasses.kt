package dev.nargarnd.xrbuddy.glasses

import android.hardware.usb.UsbDevice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * Glasses the app can only show a picture on: any USB-C (DisplayPort) glasses without a control
 * SDK here. Nothing to connect, nothing to control; the canvas is whatever the glasses output,
 * which their own buttons choose. A display 3840 wide is side-by-side 3D or ultrawide depending on
 * the model ([wideIsSbs]).
 */
class DisplayOnlyGlasses : XrGlasses {

    private val _state = MutableStateFlow(GlassesState(phase = GlassesPhase.Connected))
    override val state: StateFlow<GlassesState> = _state
    override val capabilities: StateFlow<GlassesCapabilities> = MutableStateFlow(GlassesCapabilities.NONE)
    override val usbPresent: StateFlow<Boolean> = MutableStateFlow(false)

    @Volatile private var width = 0
    @Volatile private var wideIsSbs = true

    /** The glasses display now in use: its product name and width (0 = none). */
    fun update(productName: String, width: Int, wideIsSbs: Boolean) {
        this.width = width
        this.wideIsSbs = wideIsSbs
        _state.update { it.copy(marketName = productName) }
    }

    override val currentCanvas: Canvas?
        get() = when {
            width <= 0 -> null
            width >= 3840 -> if (wideIsSbs) Canvas.Sbs3D else Canvas.UltraWide
            else -> Canvas.Standard
        }

    override var autoConnect: Boolean = false
    override var releaseWhenIdle: Boolean = true
    override var preferredDisplayMode: Int = Viture.NATIVE_DISPLAY_1920_1200_60
    override var onPreferredDisplayModeChanged: ((Int) -> Unit)? = null

    override fun findGlasses(): UsbDevice? = null
    override fun connect() {}
    override fun setPrefer120Hz(on: Boolean) {}
    override fun setCanvas(canvas: Canvas) {}
    override fun applyStandardMode(dof: Int) {}
    override fun setDof(dof: Int) {}
    override fun recenter() {}
    override fun setBrightness(level: Int) {}
    override fun setVolume(level: Int) {}
    override fun setFilmSteps(steps: Int) {}
    override fun setDisplaySize(size: Int) {}
    override fun setDisplayDistance(d: Int) {}
    override fun setSideMode(on: Boolean) {}
    override fun applyBatch(b: GlassesBatch) {}
}
