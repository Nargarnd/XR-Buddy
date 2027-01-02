package dev.nargarnd.xrbuddy.glasses

import android.hardware.usb.UsbDevice
import dev.nargarnd.xrbuddy.text.UiText
import kotlinx.coroutines.flow.StateFlow

// The state types are still the VITURE controller's (its fields are a superset of what other glasses
// can report); these names are what code outside the VITURE layer should use.
typealias GlassesState = GlassesController.State
typealias GlassesPhase = GlassesController.Phase
typealias GlassesBatch = GlassesController.Batch

/** Slider positions use the lens hardware's levels. Presets and GlassesState.film stay on 0..8. */
enum class TintScale(val maxIndex: Int) {
    Standard(Viture.BEAST_FILM_STEPS),
    ThreeLevels(XrealProtocol.DIMMER_MAX);

    /** Unknown until the first reading or successful write. */
    fun indexOf(step: Int): Int = when {
        step < 0 -> -1
        this == ThreeLevels -> XrealProtocol.dimmer(step)
        else -> step.coerceAtMost(maxIndex)
    }

    fun stepAt(index: Int): Int = when (this) {
        Standard -> index.coerceIn(0, maxIndex)
        ThreeLevels -> XrealProtocol.tintStep(index.coerceIn(0, maxIndex))
    }
}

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
    /** Raw IMU samples the app can read, to track the head itself ([XrGlasses.openImu]). */
    val hostImu: Boolean = false,
    /**
     * The app's head tracking was seen to work on this model. False on a model whose stream follows
     * VITURE's library but that nobody checked yet: it runs, and the app says that it is not verified.
     */
    val hostImuVerified: Boolean = false,
    /**
     * The glasses can keep their own picture still in the world and the app can't turn that off:
     * the user sets it on the glasses before the app tracks the head (XREAL: Follow).
     */
    val ownTrackingByHand: Boolean = false,
    /** The optical field of view across the diagonal, in degrees, for a renderer that keeps things still in the world; null while unknown. */
    val fovDiagonalDeg: Float? = null,
    /** Biases measured in this driver's factory-aligned frame cannot be used for raw sensor axes. */
    val factoryImuFrame: Boolean = false,
    val tintScale: TintScale = TintScale.Standard,
) {
    companion object {
        /** Display-only glasses: nothing to control. */
        val NONE = GlassesCapabilities()

        /** Everything the app does with the VITURE Beast today. */
        val VITURE_BEAST = GlassesCapabilities(
            canvases = Canvas.entries.toSet(), refresh120 = true, dof = true, recenter = true,
            brightness = true, volume = true, volumeMax = Viture.BEAST_VOLUME_MAX, dimming = true, displaySize = true, displayDistance = true,
            sideMode = true, wearSensor = true, camera = true, hostImu = true, hostImuVerified = true,
        )
    }
}

/**
 * The IMU axes of the glasses in use (#195): the model's ([ImuStream.axes]), the ones stored for
 * this pair ([ImuAxesStore]; null when none is), and the ones the samples are read with: the
 * stream's that is open now, or the next stream's. [read] is [inUse] but while a debug diag turns
 * the axes (`imu_fault:axes`), or for a stream that opened before the stored axes changed.
 */
data class HostImuAxes(val model: ImuAxes, val stored: ImuAxes?, val read: ImuAxes) {
    /** What the next stream reads with, debug faults aside. */
    val inUse: ImuAxes get() = stored ?: model

    /** One line for the log and the device report. No identifiers. */
    fun describe(): String =
        (if (stored == null) "${model.text}, the model's; none stored for these glasses" else "${stored.text}, stored for these glasses (the model's: ${model.text})") +
            if (read != inUse) "; the samples are read with ${read.text} now" else ""
}

/**
 * Receives the glasses' raw IMU samples ([XrGlasses.openImu]), on a thread of the glasses' link.
 * The values are primitives so that nothing is allocated per sample (up to 500 a second).
 */
fun interface ImuSink {
    /**
     * One sample, in the app's frame as the glasses are worn: x to the right, y up, z back (toward
     * the wearer), right-handed.
     *
     * @param tNs when it was taken, in nanoseconds on the glasses' own clock
     * @param gx angular rate about x, y, z in rad/s (right-hand rule)
     * @param ax specific force along x, y, z in m/s²: at rest, +9.81 on the axis that points up
     * @param tempC the sensor's temperature in °C
     * @param vsyncNs the glasses' last vsync, on the same clock as [tNs]
     * @param arrivedNs when the phone got it (`SystemClock.elapsedRealtimeNanos`)
     */
    fun onSample(
        tNs: Long, gx: Float, gy: Float, gz: Float, ax: Float, ay: Float, az: Float,
        tempC: Float, vsyncNs: Long, arrivedNs: Long,
    )
}

/**
 * The glasses as the rest of the app sees them: their state, what they can do ([capabilities]) and
 * the controls behind it. Calls a pair can't honour are no-ops. VITURE glasses implement it with
 * their SDK or XR Buddy's own protocol ([GlassesController]), XREAL One glasses with
 * [XrealGlasses]; VITURE-only diagnostics (IMU, display-mode probes, duty cycle)
 * stay on that class.
 */
interface XrGlasses {
    val state: StateFlow<GlassesState>
    val capabilities: StateFlow<GlassesCapabilities>

    /** True while the glasses' control interface is on USB, whether or not the link is open. */
    val usbPresent: StateFlow<Boolean>

    /** The canvas the glasses are in or are switching to, when the app can tell. */
    val currentCanvas: Canvas?

    /** A canvas asked for with [setCanvas] is still on its way: the display and the mode read back can be the old ones. */
    val canvasPending: Boolean get() = false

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
    val controlUnavailable: UiText? get() = null

    /** What a 3840-wide output means on these glasses when they can't be asked: side-by-side 3D, or ultrawide. */
    val wideCanvas: Canvas get() = Canvas.Sbs3D

    /**
     * Why the app can't track the head itself with these glasses now, as what the user can do about
     * it; null when [openImu] can run.
     */
    val hostImuUnavailable: UiText? get() = NO_HOST_IMU

    /**
     * Starts head tracking by the app: raw IMU samples go to [sink] at about [hz] (the nearest rate
     * the glasses give, not above it), and **the glasses' own head tracking (DoF) is off for as long
     * as it runs**, or the picture would be corrected for head motion twice. The DoF it replaces
     * comes back with [closeImu], also after a process that died with the stream open. The stream
     * survives a session restart and comes back by itself after the control link was reopened.
     * On a canvas where the glasses keep their own tracking (the Beast's UltraWide) theirs is on
     * again until the canvas changes, while the samples go on.
     *
     * A second call replaces the first one's sink and rate.
     *
     * False when [hostImuUnavailable] says why not; then nothing changes. True means the stream was
     * asked for: when it then can't start (also because the control link did not open), or is given
     * up later, [onStopped] gets the reason, on a thread of the glasses' link or of the system, and
     * the glasses' head tracking is back as it was. After [onStopped] the request is gone: ask again.
     */
    fun openImu(hz: Int, sink: ImuSink, onStopped: ((reason: UiText) -> Unit)? = null): Boolean = false

    /** Stops [openImu]'s stream and puts the glasses' own head tracking back. */
    fun closeImu() {}

    /** The IMU axes of the glasses in use; null with no glasses connected, or none whose motion sensor the app reads. */
    val hostImuAxes: HostImuAxes? get() = null

    /**
     * Stores [axes] for the glasses in use, in place of the model's; null (or the model's own) goes
     * back to the model's. Used from the next start of [openImu]'s stream. Null when stored, else
     * why not.
     */
    fun setHostImuAxes(axes: ImuAxes?): UiText? = NO_HOST_IMU

    fun setPrefer120Hz(on: Boolean)
    fun setCanvas(canvas: Canvas)
    fun applyStandardMode(dof: Int = Viture.DOF_3)
    fun setDof(dof: Int)
    /** Explicit One S controls, separate from session defaults and saved VITURE presets. */
    fun setOneSMode(mode: OneSMode) {}
    fun setOneSStabilizer(enabled: Boolean) {}
    fun setOneSScreenSize(percent: Int, atMetres: Int) {}
    fun setOneSScreenDistance(metres: Int) {}
    fun recenterOneS() {}
    fun recenter()
    /** The common 0..8 scale used by older presets and diagnostics. */
    fun setBrightness(level: Int)
    /** Read the current range and position on glasses that expose them. */
    fun refreshBrightness() {}
    /** Observe hardware changes while a brightness control is in the foreground. Call the result to stop. */
    fun observeBrightness(): () -> Unit = {}
    fun setVolume(level: Int)
    fun setFilmSteps(steps: Int)
    fun setDisplaySize(size: Int)
    fun setDisplayDistance(d: Int)
    fun setSideMode(on: Boolean)
    fun applyBatch(b: GlassesBatch)

    companion object {
        val NO_HOST_IMU: UiText = UiText(R.string.tracking_no_sensor)
    }
}
