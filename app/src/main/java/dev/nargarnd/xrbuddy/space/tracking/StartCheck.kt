package dev.nargarnd.xrbuddy.space.tracking

import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.text.UiText
import dev.nargarnd.xrbuddy.text.us
import kotlin.math.acos
import kotlin.math.sqrt

/**
 * The head tracker's first second of samples, checked before XR Space opens (#101): a model whose
 * accelerometer or timestamps XR Buddy reads wrong would show a space that tilts or swims. Three
 * checks, wide enough for a head that moves or glasses that lie on a table:
 * - the accelerometer's mean is about 1 g ([G_MIN]..[G_MAX]): its scaling;
 * - gravity is not more than [MAX_TILT_DEG] from up (+y in the app's frame): an up axis the wrong
 *   way. Glasses that lie upside down fail it too, and the reason says so; worn glasses whose
 *   sensor is turned (#195) get Check head tracking named, which finds their axes. Two axes
 *   swapped give about 90° and pass;
 * - the glasses' clock runs at the phone's rate ([CLOCK_MIN]..[CLOCK_MAX]): the timestamps.
 * The gyroscope is not checked: a turn read the wrong way passes.
 *
 * Fed on the link's thread ([add]); read from any thread ([verdict]). [restart] starts it again,
 * for a space that opens on a tracker that runs already.
 */
class StartCheck(private val windowNs: Long = WINDOW_NS, private val minSamples: Int = MIN_SAMPLES) {
    sealed interface Verdict {
        /** Not enough samples yet. */
        data object Pending : Verdict
        data class Passed(val figures: String) : Verdict
        /** [reason] in the user's words; [figures] for the log and the device report. */
        data class Failed(val reason: UiText, val figures: String) : Verdict
        /** Head tracking stopped by itself before a verdict, with its [reason]: no more samples come (#289). */
        data class Stopped(val reason: UiText) : Verdict
    }

    private var n = 0
    private var sx = 0.0; private var sy = 0.0; private var sz = 0.0
    private var sMag = 0.0
    private var firstT = 0L; private var lastT = 0L
    private var firstArrived = 0L; private var lastArrived = 0L
    private var lastRawT = 0L
    @Volatile private var result: Verdict = Verdict.Pending

    /** One sample: the accelerometer in m/s² in the app's frame, the glasses' time and the phone's arrival time, in ns. */
    @Synchronized fun add(tNs0: Long, ax0: Float, ay0: Float, az0: Float, arrivedNs: Long) {
        if (result != Verdict.Pending) return
        // The glasses' clock went back (it restarts at times): the window starts again from here.
        if (n > 0 && tNs0 < lastRawT) clear()
        lastRawT = tNs0
        // Diag space:check: a fault forced on what the check sees, to test the refusal on the Beast.
        val tNs = if (fault == Fault.Clock && n > 0) firstT + (tNs0 - firstT) * 2 else tNs0
        val k = if (fault == Fault.Scale) 2f else 1f
        val ax = ax0 * k; val az = az0 * k
        val ay = ay0 * k * (if (fault == Fault.Axes) -1f else 1f)
        if (n == 0) { firstT = tNs; firstArrived = arrivedNs }
        n++
        lastT = tNs; lastArrived = arrivedNs
        sx += ax; sy += ay; sz += az
        sMag += sqrt((ax * ax + ay * ay + az * az).toDouble())
        if (n >= minSamples && arrivedNs - firstArrived >= windowNs) result = judge()
    }

    fun verdict(): Verdict = result

    /** A new check from the next sample, with [fault] (diag `space:check`). */
    @Synchronized fun restart(fault: Fault?) {
        this.fault = fault
        clear()
        lastRawT = 0L
        result = Verdict.Pending
    }

    private fun clear() {
        n = 0
        sx = 0.0; sy = 0.0; sz = 0.0; sMag = 0.0
        firstT = 0L; lastT = 0L; firstArrived = 0L; lastArrived = 0L
    }

    /** Debug builds (diag `space:check`): what to get wrong on purpose. */
    enum class Fault { Scale, Axes, Clock }

    @Volatile var fault: Fault? = null

    private fun judge(): Verdict {
        val g = sMag / n / STANDARD_GRAVITY
        val mx = sx / n; val my = sy / n; val mz = sz / n
        val norm = sqrt(mx * mx + my * my + mz * mz).coerceAtLeast(1e-9)
        val tiltDeg = Math.toDegrees(acos((my / norm).coerceIn(-1.0, 1.0)))
        val arrived = (lastArrived - firstArrived).coerceAtLeast(1L)
        val clock = (lastT - firstT).toDouble() / arrived
        val figures = "%d samples; accelerometer %.2f g; gravity %.0f° from up; the glasses' clock %.2f× the phone's".us(n, g, tiltDeg, clock)
        return when {
            g !in G_MIN..G_MAX -> Verdict.Failed(UiText(R.string.space_check_scale, g), figures)
            // About 1 g, the wrong way: glasses upside down, or a unit whose sensor is turned (#195).
            tiltDeg > MAX_TILT_DEG -> Verdict.Failed(
                UiText(R.string.space_check_tilt, tiltDeg),
                figures,
            )
            clock !in CLOCK_MIN..CLOCK_MAX -> Verdict.Failed(UiText(R.string.space_check_clock, clock), figures)
            else -> Verdict.Passed(figures)
        }
    }

    companion object {
        const val WINDOW_NS = 1_000_000_000L
        const val MIN_SAMPLES = 30
        const val STANDARD_GRAVITY = 9.80665
        const val G_MIN = 0.8
        const val G_MAX = 1.2
        const val MAX_TILT_DEG = 100.0
        const val CLOCK_MIN = 0.8
        const val CLOCK_MAX = 1.25
    }
}
