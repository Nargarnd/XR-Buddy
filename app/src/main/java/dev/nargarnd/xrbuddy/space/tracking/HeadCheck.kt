package dev.nargarnd.xrbuddy.space.tracking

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
    /** A move the wearer makes, and the axis of the app's frame it turns about, positive. */
    enum class Move(val axis: Int, val ask: String, val short: String) {
        TurnLeft(1, "Turn your head to the left, about a quarter turn, and hold it there.", "turn left"),
        LookUp(0, "Look up, as far as is comfortable, and hold it there.", "look up"),
        TiltLeft(2, "Tilt your head toward your left shoulder and hold it there.", "tilt left"),
    }

    private val AXIS = listOf("x", "y", "z")
    private val AXIS_MEANS = listOf("x (look up)", "y (turn left)", "z (tilt left)")

    /** One line of a result: [ok], and what was measured. */
    data class Line(val ok: Boolean, val text: String)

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
                Line(false, "$n samples: too few (the motion sensor does not stream, or stopped)"),
                Line(false, "rate: not measured"), Line(false, "accelerometer: not measured"), Line(false, "gyroscope at rest: not measured"),
            )
            val rate = hz
            val nominal = RATES.minByOrNull { abs(rate - it) } ?: 0
            val b = bias()
            val turn = sqrt((b[0] * b[0] + b[1] * b[1] + b[2] * b[2]).toDouble())
            return listOf(
                Line(true, "$n samples"),
                Line(
                    abs(rate / nominal - 1.0) <= RATE_TOLERANCE,
                    us("%.1f samples a second", rate) + if (abs(rate / nominal - 1.0) <= RATE_TOLERANCE) " (the $nominal Hz rate)" else ": not one of the glasses' rates (60, 90, 120, 240, 500)",
                ),
                Line(
                    abs(g - 1.0) <= G_TOLERANCE,
                    us("accelerometer %.3f g", g) + when {
                        abs(g - 1.0) <= G_TOLERANCE -> ""
                        abs(g / G - 1.0) <= G_TOLERANCE -> ": this model sends m/s², not g (wrong units in the model table)"
                        else -> ": not about 1 g (wrong units or a wrong report layout, unless the glasses moved)"
                    },
                ),
                Line(
                    turn <= REST_RAD_S,
                    us("gyroscope at rest %.4f %.4f %.4f rad/s", b[0], b[1], b[2]) + if (turn <= REST_RAD_S) "" else ": not near zero (the glasses moved, or the gyroscope is in another unit)",
                ),
            )
        }
    }

    /** One move: the gyroscope, less its rest value, summed over the move. One thread adds. */
    class Turn(private val bias: FloatArray) {
        private val angle = DoubleArray(3)
        private var lastNs = 0L
        var n = 0L
            private set

        fun add(tNs: Long, gx: Float, gy: Float, gz: Float) {
            if (n > 0) {
                val dt = ((tNs - lastNs) / 1e9).coerceIn(0.0, MAX_DT_S)
                angle[0] += (gx - bias[0]) * dt; angle[1] += (gy - bias[1]) * dt; angle[2] += (gz - bias[2]) * dt
            }
            lastNs = tNs
            n++
        }

        /** The turn about the app's x, y and z since the move began, in degrees. */
        fun degrees(): FloatArray = FloatArray(3) { Math.toDegrees(angle[it]).toFloat() }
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
            size < MIN_MOVE_DEG -> Line(false, "${move.short}: no turn seen ($got). Make the move while the ring fills, or the gyroscope reads nothing")
            size > MAX_MOVE_DEG -> Line(false, "${move.short}: $got is more than a head can turn: the gyroscope is in another unit (deg/s would read 57 times too large)")
            most == move.axis && deg[most] > 0 -> Line(true, "${move.short}: $got, as expected ($want)")
            most == move.axis -> Line(false, "${move.short}: $got. The right axis, the wrong way: the sign of ${AXIS[most]} is wrong in the model table (expected $want)")
            else -> Line(false, "${move.short}: $got. It turned about ${if (deg[most] > 0) "+" else "-"}${AXIS_MEANS[most]}, expected $want: the axes are wrong in the model table")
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
