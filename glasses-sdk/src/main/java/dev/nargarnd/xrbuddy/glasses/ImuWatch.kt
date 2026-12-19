package dev.nargarnd.xrbuddy.glasses

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.sqrt

/**
 * What the app's head tracking stream shows while it runs, for the log and the device report (#117).
 * The owners of the models that are not verified test a release, with no adb: these lines must be
 * enough to tell afterwards what their glasses sent.
 *
 * It sees every sample as the app gets it (the app's frame: x right, y up, z back; rad/s and m/s²)
 * and logs the figures of the first [FIRST_MS] and then of each [EVERY_MS]: the rate, how even it
 * was, what was lost, each axis at rest, the accelerometer's size (about 1 g when the units are
 * right) and where gravity points (about +y, level, when the axes are right). The first figures
 * are checked, and a warning names the likely cause of what is off.
 *
 * No time source of its own: the samples' arrival times pace it. One thread adds ([onSample]: the
 * link's reader); [afterStart], [end] and [report] come from the controller's worker.
 *
 * @param header the stream's start, already logged: the model, the link, the rate (no identifiers)
 * @param hz the rate asked for
 * @param deviceClock the samples' time is the glasses' own clock (Gen2); false where the phone's
 *   arrival time stands in for it: lost samples can't be counted then (the arrival times jitter)
 * @param checkAxes warn when gravity is not up at the start: for a model whose axes nobody checked.
 *   On a verified model it would only say that the wearer is lying down.
 * @param onFigures called on the link's thread when new figures are in [report]
 */
class ImuWatch(
    private val header: List<String>,
    private val hz: Int,
    private val deviceClock: Boolean,
    private val checkAxes: Boolean,
    private val log: (String) -> Unit,
    private val onFigures: () -> Unit = {},
) {
    private class Window {
        var n = 0L
        var firstT = 0L; var lastT = 0L
        var firstArrived = 0L; var lastArrived = 0L
        var sumDt = 0.0; var sumDt2 = 0.0; var minDt = Long.MAX_VALUE; var maxDt = 0L; var intervals = 0L
        var lost = 0L; var gaps = 0L; var outOfOrder = 0L; var restarts = 0L
        val sum = DoubleArray(6); val sum2 = DoubleArray(6)
        var temp = 0.0
    }

    private var window = Window()
    private var windowMs = FIRST_MS
    private var first = true
    /** Windows since the figures were last logged: a quiet minute is logged only each [QUIET_EVERY]th time. */
    private var quiet = 0
    @Volatile private var total = 0L
    @Volatile private var lostTotal = 0L
    @Volatile private var restartsTotal = 0L
    @Volatile private var outOfOrderTotal = 0L
    @Volatile private var magnetometer = false
    private var lastT = 0L

    /** The last figures and warnings, for [report]. */
    @Volatile private var figures: List<String> = emptyList()
    @Volatile private var warnings: List<String> = emptyList()
    @Volatile private var ended: String? = null

    /** The link's thread: a raw sample has a magnetometer value that is not zero. */
    fun sawMagnetometer() { magnetometer = true }

    /** The link's thread: one sample, as the app gets it. */
    fun onSample(tNs: Long, gx: Float, gy: Float, gz: Float, ax: Float, ay: Float, az: Float, tempC: Float, arrivedNs: Long) {
        val w = window
        if (w.n == 0L) { w.firstT = tNs; w.firstArrived = arrivedNs }
        if (total > 0) {
            val dt = tNs - lastT
            when {
                // The glasses' clock started again (a re-plug), or a time in another unit jumped back.
                dt <= -RESTART_NS -> { w.restarts++; restartsTotal++; w.firstT = tNs }
                dt <= 0 -> { w.outOfOrder++; outOfOrderTotal++ }
                else -> {
                    w.sumDt += dt; w.sumDt2 += dt.toDouble() * dt; w.intervals++
                    if (dt < w.minDt) w.minDt = dt
                    if (dt > w.maxDt) w.maxDt = dt
                    val period = 1e9 / hz
                    if (deviceClock && dt > 1.5 * period) { val missing = Math.round(dt / period) - 1; w.gaps++; w.lost += missing; lostTotal += missing }
                }
            }
        }
        if (total == 0L || tNs > lastT || lastT - tNs >= RESTART_NS) lastT = tNs
        w.lastT = lastT
        w.lastArrived = arrivedNs
        w.sum[0] += gx; w.sum[1] += gy; w.sum[2] += gz; w.sum[3] += ax; w.sum[4] += ay; w.sum[5] += az
        w.sum2[0] += gx.toDouble() * gx; w.sum2[1] += gy.toDouble() * gy; w.sum2[2] += gz.toDouble() * gz
        w.sum2[3] += ax.toDouble() * ax; w.sum2[4] += ay.toDouble() * ay; w.sum2[5] += az.toDouble() * az
        w.temp += tempC
        w.n++
        total++
        if (arrivedNs - w.firstArrived >= windowMs * 1_000_000L) close(w)
    }

    /**
     * The link's thread: [w]'s figures go into [report], the first ones are checked, and the next
     * window starts. The log gets the first figures, then a minute's only when something is off in
     * it (samples lost or out of order, a clock restart, the rate) and each [QUIET_EVERY]th
     * otherwise: three lines a minute would push everything else out of the app's log in two hours.
     */
    private fun close(w: Window) {
        val what = if (first) "first ${FIRST_MS / 1000} s" else "last ${EVERY_MS / 1000} s"
        val lines = lines(w, what)
        figures = lines
        val off = w.lost > 0 || w.outOfOrder > 0 || w.restarts > 0 || abs(rate(w) / hz - 1.0) > RATE_TOLERANCE
        if (first || off || ++quiet >= QUIET_EVERY) { quiet = 0; lines.forEach(log) }
        if (first) {
            warnings = check(w)
            warnings.forEach(log)
        }
        first = false
        windowMs = EVERY_MS
        window = Window()
        onFigures()
    }

    private fun rate(w: Window): Double {
        val phoneS = (w.lastArrived - w.firstArrived) / 1e9
        return if (w.n > 1 && phoneS > 0) (w.n - 1) / phoneS else 0.0
    }

    private fun lines(w: Window, what: String): List<String> {
        val phoneS = (w.lastArrived - w.firstArrived) / 1e9
        val deviceS = (w.lastT - w.firstT) / 1e9
        val rate = if (w.n > 1 && phoneS > 0) (w.n - 1) / phoneS else 0.0
        val meanDt = if (w.intervals > 0) w.sumDt / w.intervals else 0.0
        val sdDt = if (w.intervals > 0) sqrt((w.sumDt2 / w.intervals - meanDt * meanDt).coerceAtLeast(0.0)) else 0.0
        val clock = if (!deviceClock) "samples timed by the phone (the glasses' clock is not known on this model)"
            else if (phoneS > 0 && w.restarts == 0L) "glasses' clock x%.5f of the phone's".us(deviceS / phoneS) else "glasses' clock restarted"
        fun mean(i: Int) = if (w.n > 0) w.sum[i] / w.n else 0.0
        fun sd(i: Int) = if (w.n > 1) sqrt((w.sum2[i] / w.n - mean(i) * mean(i)).coerceAtLeast(0.0)) else 0.0
        fun three(from: Int, f: (Int) -> Double, digits: Int) = (from until from + 3).joinToString(" ") { "%.${digits}f".us(f(it)) }
        val g = gravity(w)
        return listOf(
            "Host IMU figures, $what: ${w.n} samples, %.1f Hz (asked $hz); interval mean %.3f ms, sd %.3f, min %.3f, max %.3f; ".us(
                rate, meanDt / 1e6, sdDt / 1e6, if (w.intervals > 0) w.minDt / 1e6 else 0.0, w.maxDt / 1e6,
            ) + (if (deviceClock) "lost ${w.lost} in ${w.gaps} gap(s), " else "") + "out of order ${w.outOfOrder}, clock restarts ${w.restarts}; $clock",
            "  gyro mean ${three(0, ::mean, 4)} rad/s, sd ${three(0, ::sd, 4)}; accel mean ${three(3, ::mean, 3)} m/s², sd ${three(3, ::sd, 3)}",
            "  accelerometer %.3f g; gravity on (%.2f, %.2f, %.2f) of the app's frame, %.0f° from up; temperature %.1f °C; magnetometer %s".us(
                g.size, g.x, g.y, g.z, g.fromUpDeg, if (w.n > 0) w.temp / w.n else 0.0, if (magnetometer) "present" else "not seen",
            ),
        )
    }

    private class Gravity(val size: Double, val x: Double, val y: Double, val z: Double, val fromUpDeg: Double)

    /** The mean specific force of [w]: its size in g, its direction, and its angle from the app's +y. */
    private fun gravity(w: Window): Gravity {
        if (w.n == 0L) return Gravity(0.0, 0.0, 0.0, 0.0, 0.0)
        val x = w.sum[3] / w.n; val y = w.sum[4] / w.n; val z = w.sum[5] / w.n
        val norm = sqrt(x * x + y * y + z * z)
        if (norm < 1e-9) return Gravity(0.0, 0.0, 0.0, 0.0, 0.0)
        return Gravity(norm / ImuAxes.STANDARD_GRAVITY, x / norm, y / norm, z / norm, Math.toDegrees(acos((y / norm).coerceIn(-1.0, 1.0))))
    }

    /** What is off in the first figures, each with its likely cause. */
    private fun check(w: Window): List<String> {
        val out = ArrayList<String>()
        val phoneS = (w.lastArrived - w.firstArrived) / 1e9
        val rate = if (w.n > 1 && phoneS > 0) (w.n - 1) / phoneS else 0.0
        if (abs(rate / hz - 1.0) > RATE_TOLERANCE) out += "Host IMU WARNING: %.0f samples a second arrive, $hz were asked for (the glasses do not keep this rate, or send another report beside this one)".us(rate)
        val g = gravity(w)
        if (abs(g.size - 1.0) > G_TOLERANCE) {
            val cause = when {
                abs(g.size / ImuAxes.STANDARD_GRAVITY - 1.0) <= G_TOLERANCE -> "the accelerometer of this model is in m/s², not in g: wrong scaling in the model table"
                g.size < 1e-3 -> "the accelerometer reads nothing: wrong report layout"
                else -> "wrong scaling or a wrong report layout, unless the glasses were moved"
            }
            out += "Host IMU WARNING: the accelerometer reads %.3f g at the start, not about 1 ($cause)".us(g.size)
        } else if (checkAxes && g.fromUpDeg > UP_TOLERANCE_DEG) {
            out += "Host IMU WARNING: gravity is on (%.2f, %.2f, %.2f), %.0f° from the app's up (a wrong axis mapping in the model table, unless the glasses were not level: worn, or lying flat as worn)".us(g.x, g.y, g.z, g.fromUpDeg)
        }
        return out
    }

    /**
     * The worker, [FIRST_MS] after the start: with no sample at all there are no figures to check,
     * and that is the finding.
     */
    fun afterStart() {
        if (total > 0 || ended != null) return
        warnings = listOf("Host IMU WARNING: no samples in the first ${FIRST_MS / 1000} s (the start command did nothing, or the samples come in a report or on an interface that is not read)")
        warnings.forEach(log)
    }

    /** The stream ended for [reason]: the totals, logged and kept for [report]. */
    fun end(reason: String) {
        if (ended != null) return
        val line = "Host IMU ended ($reason): $total samples in all, ${if (deviceClock) "$lostTotal lost, " else ""}$outOfOrderTotal out of order, $restartsTotal clock restart(s)"
        ended = line
        log(line)
    }

    /** The samples so far. */
    val samples: Long get() = total

    /** The stream as the device report gives it: its start, its last figures, its warnings and its end. */
    fun report(): List<String> = header + figures.ifEmpty { listOf("  no figures yet ($total samples)") } + warnings + listOfNotNull(ended)

    /** Numbers as in a report anyone can read: the same on every phone, whatever its language. */
    private fun String.us(vararg args: Any?): String = String.format(java.util.Locale.US, this, *args)

    companion object {
        const val FIRST_MS = 2_000L
        const val EVERY_MS = 60_000L
        /** A minute with nothing off is logged each this many minutes; the report always has the last one. */
        const val QUIET_EVERY = 10
        /** A step back in time larger than this is the glasses' clock starting again, not a sample out of order. */
        private const val RESTART_NS = 1_000_000_000L
        /** How far the measured rate may be from the one asked for. */
        const val RATE_TOLERANCE = 0.10
        /** How far the accelerometer's size at the start may be from 1 g. */
        const val G_TOLERANCE = 0.2
        /** How far gravity at the start may point from the app's +y: the glasses are about level when worn or lying as worn. */
        const val UP_TOLERANCE_DEG = 45.0
    }
}
