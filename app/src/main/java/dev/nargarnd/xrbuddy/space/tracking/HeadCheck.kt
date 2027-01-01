package dev.nargarnd.xrbuddy.space.tracking

import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.text.UiText
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * "Check head tracking" (#118): what an owner of a model nobody here has runs from the phone, in a
 * release build, to show how the app reads their glasses' motion sensor. Two parts:
 * - [Still]: the glasses lie still; the stream's rate, the accelerometer's size and the gyroscope
 *   at rest are checked.
 * - [Turn]: the glasses are worn; the wearer turns the head left, looks up, and tilts the head to
 *   the left shoulder, one at a time. Each move must show as a positive turn about one axis of the
 *   app's frame (x right, y up, z back): y, x and z. A wrong axis or sign is named.
 *
 * No Android here: the unit tests reach all of it. The samples are the app's (rad/s, m/s²).
 */
object HeadCheck {
    /**
     * A move the wearer makes, and the axis of the app's frame it turns about, positive. [title] and
     * [ask] are its card's; [short] names it inside a line of the result.
     */
    enum class Move(val axis: Int, val title: UiText, val ask: UiText, val short: UiText) {
        TurnLeft(1, UiText(R.string.head_check_left), UiText(R.string.head_check_left_ask), UiText(R.string.head_check_left_short)),
        LookUp(0, UiText(R.string.head_check_up), UiText(R.string.head_check_up_ask), UiText(R.string.head_check_up_short)),
        TiltLeft(2, UiText(R.string.head_check_tilt), UiText(R.string.head_check_tilt_ask), UiText(R.string.head_check_tilt_short)),
    }

    private val AXIS = listOf("x", "y", "z")

    /** One line of a result: [ok], and what was measured. */
    data class Line(val ok: Boolean, val text: UiText, val detail: UiText? = null)

    /** The still part: the samples of the glasses lying still. One thread adds; [lines] after the last sample. */
    class Still {
        var n = 0L
            private set
        private var firstNs = 0L
        private var lastNs = 0L
        private val sum = DoubleArray(6)

        fun add(arrivedNs: Long, gx: Float, gy: Float, gz: Float, ax: Float, ay: Float, az: Float) {
            if (n == 0L) firstNs = arrivedNs
            lastNs = arrivedNs
            sum[0] += gx; sum[1] += gy; sum[2] += gz; sum[3] += ax; sum[4] += ay; sum[5] += az
            n++
        }

        /** The gyroscope at rest (rad/s): what [Turn] takes off each sample. */
        fun bias(): FloatArray = FloatArray(3) { if (n > 0) (sum[it] / n).toFloat() else 0f }

        /** The accelerometer's mean (m/s², the app's frame as read): where gravity is, for [ImuAxesFit]. */
        fun gravity(): FloatArray = FloatArray(3) { if (n > 0) (sum[3 + it] / n).toFloat() else 0f }

        /** Samples a second, by the phone's clock. */
        val hz: Double get() = if (n > 1 && lastNs > firstNs) (n - 1) * 1e9 / (lastNs - firstNs) else 0.0

        /** The mean accelerometer's size, in g. */
        val g: Double get() = if (n == 0L) 0.0 else sqrt((3..5).sumOf { (sum[it] / n) * (sum[it] / n) }) / G

        /** The checks of the still part: enough samples, a rate the glasses offer, about 1 g, a gyroscope near zero. */
        fun lines(): List<Line> {
            // With no stream there is nothing to measure: one finding, not three more guesses.
            if (n < MIN_SAMPLES) return listOf(
                Line(false, UiText.plural(R.plurals.head_check_few, n.toInt(), n)),
                Line(false, UiText(R.string.head_check_no_rate)), Line(false, UiText(R.string.head_check_no_g)), Line(false, UiText(R.string.head_check_no_rest)),
            )
            val rate = hz
            val nominal = RATES.minByOrNull { abs(rate - it) } ?: 0
            val b = bias()
            val turn = sqrt((b[0] * b[0] + b[1] * b[1] + b[2] * b[2]).toDouble())
            val steady = abs(rate / nominal - 1.0) <= RATE_TOLERANCE
            return listOf(
                Line(true, UiText.plural(R.plurals.head_check_samples, n.toInt(), n)),
                Line(steady, if (steady) UiText(R.string.head_check_rate_ok, rate, nominal) else UiText(R.string.head_check_rate_bad, rate)),
                when {
                    abs(g - 1.0) <= G_TOLERANCE -> Line(true, UiText(R.string.head_check_g_ok, g))
                    abs(g / G - 1.0) <= G_TOLERANCE -> Line(false, UiText(R.string.head_check_g_unit, g))
                    else -> Line(false, UiText(R.string.head_check_g_bad, g))
                },
                Line(turn <= REST_RAD_S, UiText(if (turn <= REST_RAD_S) R.string.head_check_rest_ok else R.string.head_check_rest_bad, b[0], b[1], b[2])),
            )
        }
    }

    /** A single phase. Compare the clocks and keep the largest excursion as well as the
     * signed integral. A turn out and back can have a zero integral despite a working gyro. */
    class Turn(private val bias: FloatArray) {
        private val angle = DoubleArray(3)
        private val peak = DoubleArray(3)
        private var largest = 0.0
        private var path = 0.0
        private var maxRate = 0.0
        private var firstNs = 0L
        private var lastNs = 0L
        private var firstArrival = 0L
        private var lastArrival = 0L
        private var seconds = 0.0
        private var clipped = 0
        private var nonIncreasing = 0
        private val gravity = DoubleArray(3)
        private var steadySeconds = 0.0
        private var steadyCount = 0
        var n = 0L
            private set

        @Synchronized
        fun add(
            tNs: Long, gx: Float, gy: Float, gz: Float,
            ax: Float = 0f, ay: Float = 0f, az: Float = 0f, arrivedNs: Long = tNs,
        ) {
            val x = (gx - bias[0]).toDouble()
            val y = (gy - bias[1]).toDouble()
            val z = (gz - bias[2]).toDouble()
            val rate = sqrt(x * x + y * y + z * z)
            maxRate = maxOf(maxRate, rate)
            if (n == 0L) {
                firstNs = tNs
                firstArrival = arrivedNs
            }
            val raw = if (n == 0L) 0.0 else (tNs - lastNs) / 1e9
            if (raw > MAX_DT_S) clipped++
            if (n > 0 && raw <= 0.0) nonIncreasing++
            val dt = raw.coerceIn(0.0, MAX_DT_S)
            seconds += dt
            path += rate * dt
            angle[0] += x * dt
            angle[1] += y * dt
            angle[2] += z * dt
            val size = maxOf(abs(angle[0]), abs(angle[1]), abs(angle[2]))
            if (size > largest) {
                largest = size
                angle.copyInto(peak)
            }
            // A quiet endpoint provides an independent tilt measurement. Never use it for
            // yaw, to change the gain or to select axes. Ignore endpoints still in motion.
            val norm = sqrt((ax * ax + ay * ay + az * az).toDouble()) / G
            if (rate > 0.12 || norm !in 0.92..1.08 || raw !in 0.0..MAX_DT_S) {
                steadySeconds = 0.0
                steadyCount = 0
                gravity.fill(0.0)
            } else {
                if (steadyCount > 0) steadySeconds += dt
                steadyCount++
                gravity[0] += ax.toDouble()
                gravity[1] += ay.toDouble()
                gravity[2] += az.toDouble()
            }
            lastNs = tNs
            lastArrival = arrivedNs
            n++
        }

        private fun asDegrees(rad: DoubleArray) = FloatArray(3) { Math.toDegrees(rad[it]).toFloat() }

        @Synchronized fun degrees(): FloatArray = asDegrees(angle)

        @Synchronized fun snapshot() = TurnStats(
            n, (lastNs - firstNs) / 1e9, (lastArrival - firstArrival) / 1e9, seconds, clipped, nonIncreasing,
            asDegrees(angle), asDegrees(peak), Math.toDegrees(path), maxRate,
            if (steadySeconds >= 0.25 && steadyCount >= 10) DoubleArray(3) { gravity[it] / steadyCount } else null,
        )
    }

    data class TurnStats(
        val count: Long, val deviceSeconds: Double, val arrivalSeconds: Double, val integratedSeconds: Double,
        val clipped: Int, val nonIncreasing: Int, val net: FloatArray, val peak: FloatArray,
        val pathDegrees: Double, val maxRadPerSec: Double, val gravity: DoubleArray?,
    ) {
        val peakSize get() = peak.maxOf { abs(it) }
        val netSize get() = net.maxOf { abs(it) }

        fun tiltFrom(before: TurnStats, move: Move): Double? {
            if (move == Move.TurnLeft) return null
            val a = before.gravity ?: return null
            val b = gravity ?: return null
            val length = sqrt(a.sumOf { it * it } * b.sumOf { it * it })
            if (length < 1.0) return null
            val dot = a.indices.sumOf { a[it] * b[it] } / length
            return Math.toDegrees(kotlin.math.acos(dot.coerceIn(-1.0, 1.0)))
        }

        /** Only aggregate motion statistics go into the diagnostic report. */
        fun describe(phase: String): String = us(
            "  %s n=%d device/phone/used=%.3f/%.3f/%.3fs clipped=%d reversedOrEqual=%d " +
                "netDeg=(%+.1f,%+.1f,%+.1f) peakDeg=(%+.1f,%+.1f,%+.1f) pathDeg=%.1f maxRadPerSec=%.3f",
            phase, count, deviceSeconds, arrivalSeconds, integratedSeconds, clipped, nonIncreasing,
            net[0], net[1], net[2], peak[0], peak[1], peak[2], pathDegrees, maxRadPerSec,
        )
    }

    /**
     * What a move showed: [deg] about the app's x, y and z. Right when the largest turn is about
     * the move's axis, positive, and of a head's size. Otherwise the line names what turned.
     */
    fun judge(move: Move, deg: FloatArray): Line {
        val most = (0..2).maxByOrNull { abs(deg[it]) } ?: 0
        // Whole degrees, so that a turn of -0.2° does not read "-0°".
        val got = us("x %+d°, y %+d°, z %+d°", Math.round(deg[0]), Math.round(deg[1]), Math.round(deg[2]))
        val size = abs(deg[most])
        val want = "+${AXIS[move.axis]}"
        return when {
            size < MIN_MOVE_DEG -> Line(false, UiText(R.string.head_check_move_none, move.short, got))
            size > MAX_MOVE_DEG -> Line(false, UiText(R.string.head_check_move_large, move.short, got))
            most == move.axis && deg[most] > 0 -> Line(true, UiText(R.string.head_check_move_ok, move.short, got, want))
            most == move.axis -> Line(false, UiText(R.string.head_check_move_sign, move.short, got, AXIS[most], want))
            else -> {
                val seen = (if (deg[most] > 0) "+" else "-") + AXIS[most]
                Line(false, UiText(R.string.head_check_move_axis, move.short, got, seen, Move.entries.first { it.axis == most }.short, want))
            }
        }
    }

    /** The whole result as the log and the device report hold it. */
    fun summary(model: String, still: List<Line>, moves: List<Line>): List<String> {
        val all = still + moves
        val verdict = when {
            all.isEmpty() -> "not run"
            all.all { it.ok } -> "PASSED"
            else -> "FAILED (${all.count { !it.ok }} of ${all.size} checks)"
        }
        return listOf("Check head tracking on $model: $verdict") + all.map { "  ${if (it.ok) "ok  " else "FAIL"} ${it.text}" }
    }

    private fun us(format: String, vararg args: Any?) = String.format(Locale.US, format, *args)

    private const val G = 9.80665
    /** The slowest rate brings this many in a second: fewer in the whole still part is no stream. */
    const val MIN_SAMPLES = 50L
    /** The rates the app asks for: 500 Hz at most. */
    private val RATES = listOf(60, 90, 120, 240, 500)
    const val RATE_TOLERANCE = 0.10
    const val G_TOLERANCE = 0.2
    /** rad/s: a gyroscope at rest reads its bias, a few hundredths at most (3°/s here). */
    const val REST_RAD_S = 0.05
    /** Degrees: a move smaller than this is no move; one larger than this is not a head's. */
    const val MIN_MOVE_DEG = 15f
    const val MAX_MOVE_DEG = 200f
    /** Seconds: a gap between two samples counts for this much at most. */
    private const val MAX_DT_S = 0.1
    /** How long the glasses lie still, and how long each move is watched. */
    const val STILL_MS = 10_000L
    const val MOVE_MS = 4_000L
    /**
     * The start of the still part that is not measured: the stream's rate is settled by then (a
     * rate the glasses do not keep is given up after 2 s).
     */
    const val SETTLE_MS = 2_500L
    /** After "Ready", before a move is watched: the wearer looks up from the phone first. */
    const val LEAD_MS = 2_000L
    /** With no sample for this long, the stream is gone (taken, unplugged, the session stopped). */
    const val SILENT_MS = 2_500L
    /** How long the check waits for "Ready" with the stream open (the glasses' own head tracking is off meanwhile). */
    const val READY_WAIT_MS = 90_000L
}
