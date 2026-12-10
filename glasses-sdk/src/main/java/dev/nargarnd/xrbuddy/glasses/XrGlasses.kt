package dev.nargarnd.xrbuddy.glasses

import android.hardware.usb.UsbDevice
import kotlinx.coroutines.flow.StateFlow

// The state types are still the VITURE controller's (its fields are a superset of what other glasses
// can report); these names are what code outside the VITURE layer should use.
typealias GlassesState = GlassesController.State
typealias GlassesPhase = GlassesController.Phase
typealias GlassesBatch = GlassesController.Batch

/**
 * What a pair of glasses lets the app do beyond showing a picture. The UI greys out what is false;
 * anything that only needs the display (Glasses Home, trackpad, Moonlight, HUD) needs none of it.
 */
data class GlassesCapabilities(
    /** Canvases the app can switch to itself; others need the glasses' own buttons. */
    val canvases: Set<Canvas> = emptySet(),
    val refresh120: Boolean = false,
    /** Head tracking modes (3DoF anchor / follow). */
    val dof: Boolean = false,
    val recenter: Boolean = false,
    val brightness: Boolean = false,
    val volume: Boolean = false,
    /** The highest volume level the app can set (0 without [volume]). */
    val volumeMax: Int = 0,
    /** Electrochromic dimming. */
    val dimming: Boolean = false,
    val displaySize: Boolean = false,
    val displayDistance: Boolean = false,
    val sideMode: Boolean = false,
    /** Reports whether the glasses are being worn. */
    val wearSensor: Boolean = false,
    /** A camera the app can peek through. */
    val camera: Boolean = false,
) {
    companion object {
        /** Display-only glasses: nothing to control. */
        val NONE = GlassesCapabilities()

        /** Everything the app does with the VITURE Beast today. */
        val VITURE_BEAST = GlassesCapabilities(
            canvases = Canvas.entries.toSet(), refresh120 = true, dof = true, recenter = true,
            brightness = true, volume = true, volumeMax = Viture.BEAST_VOLUME_MAX, dimming = true, displaySize = true, displayDistance = true,
            sideMode = true, wearSensor = true, camera = true,
        )
    }
}

/**
 * The glasses as the rest of the app sees them: their state, what they can do ([capabilities]) and
 * the controls behind it. Calls a pair can't honour are no-ops. VITURE glasses implement it with
 * their SDK ([GlassesController]); VITURE-only diagnostics (IMU, display-mode probes, duty cycle)
 * stay on that class.
 */
interface XrGlasses {
    val state: StateFlow<GlassesState>
    val capabilities: StateFlow<GlassesCapabilities>

    /** True while the glasses' control interface is on USB, whether or not the link is open. */
    val usbPresent: StateFlow<Boolean>

    /** The canvas the glasses are in or are switching to, when the app can tell. */
    val currentCanvas: Canvas?

    /** Open the control link as soon as the glasses appear on USB (set by the session). */
    var autoConnect: Boolean

    /** Close the control link when idle; reopened on demand. */
    var releaseWhenIdle: Boolean

    /** Display mode the session asks for on start; persisted by the session. */
    var preferredDisplayMode: Int
    var onPreferredDisplayModeChanged: ((Int) -> Unit)?

    /** The glasses' control device on USB, if any. */
    fun findGlasses(): UsbDevice?

    /** Opens the control link (no-op without one). */
    fun connect()

    /**
     * The user asked to connect while a USB permission request is still unanswered: its dialog may be
     * hidden under another activity, or gone without an answer. Asks again, so Android shows a dialog
     * on top. No-op without a control link or an open request.
     */
    fun askPermissionAgain() {}

    /** A USB permission request for the glasses is open: its dialog waits for the user. */
    val permissionPending: Boolean get() = false

    /** The last USB permission request for the glasses was refused; a new request clears it. */
    val permissionDenied: Boolean get() = false

    /**
     * Why the app can't send commands to these glasses now (switch their canvas, set brightness...),
     * as what the user can do about it; null when it can, also when the link opens on demand. Glasses
     * with nothing to control return null: their [capabilities] already say it.
     */
    val controlUnavailable: String? get() = null

    /** What a 3840-wide output means on these glasses when they can't be asked: side-by-side 3D, or ultrawide. */
    val wideCanvas: Canvas get() = Canvas.Sbs3D

    fun setPrefer120Hz(on: Boolean)
    fun setCanvas(canvas: Canvas)
    fun applyStandardMode(dof: Int = Viture.DOF_3)
    fun setDof(dof: Int)
    fun recenter()
    fun setBrightness(level: Int)
    fun setVolume(level: Int)
    fun setFilmSteps(steps: Int)
    fun setDisplaySize(size: Int)
    fun setDisplayDistance(d: Int)
    fun setSideMode(on: Boolean)
    fun applyBatch(b: GlassesBatch)
}
