package dev.nargarnd.xrbuddy.glasses

import dev.nargarnd.xrbuddy.text.us
import kotlin.math.sqrt

/**
 * What a run of raw IMU samples shows, for the diagnostics: the rate that really arrived, how even
 * it was, samples lost, each axis at rest, and how far the gyro turned.
 *
 * A sample is the raw stream's payload ([gyro xyz, accel xyz, mag xyz, temperature]) with the
 * glasses' timestamp in nanoseconds. Not thread-safe: one thread adds, and [summary] is read after
 * the stream has stopped.
 */
class ImuStats(nominalHz: Int) {
    private val nominalHz = nominalHz.coerceAtLeast(1)
    var count = 0
        private set
    private var firstNs = 0L
    private var lastNs = 0L
    private var sumDt = 0.0
    private var sumDt2 = 0.0
    private var minDt = Long.MAX_VALUE
    private var maxDt = 0L
    private var gaps = 0
    private var lost = 0L
    private var backwards = 0
    private var outOfOrder = 0
    private val sum = DoubleArray(AXES)
    private val sum2 = DoubleArray(AXES)
    private val turned = DoubleArray(3)

    fun add(d: FloatArray, tsNs: Long) {
        if (count > 0) {
            val dt = tsNs - lastNs
            // A timestamp earlier than the newest one seen: the sample is there, stamped out of
            // order. The newest stays the reference, and the next interval, which then spans this
            // sample's period too, does not count it as lost.
            if (dt <= 0) { backwards++; outOfOrder++ } else {
                sumDt += dt; sumDt2 += dt.toDouble() * dt
                if (dt < minDt) minDt = dt
                if (dt > maxDt) maxDt = dt
                // More than a period and a half since the last sample: at least one is missing.
                val period = 1e9 / nominalHz
                if (dt > 1.5 * period) {
                    val missing = Math.round(dt / period) - 1 - outOfOrder
                    if (missing > 0) { gaps++; lost += missing }
                }
                outOfOrder = 0
                for (i in 0 until 3) if (i < d.size) turned[i] += d[i] * (dt / 1e9)
            }
        } else firstNs = tsNs
        if (count == 0 || tsNs > lastNs) lastNs = tsNs
        for (i in 0 until AXES) if (i < d.size) { sum[i] += d[i]; sum2[i] += d[i].toDouble() * d[i] }
        count++
    }

    /** Samples a second by the glasses' own clock; 0 with fewer than two samples. */
    val hz: Double get() = if (count < 2 || lastNs <= firstNs) 0.0 else (count - 1) * 1e9 / (lastNs - firstNs)

    fun mean(axis: Int): Double = if (count == 0) 0.0 else sum[axis] / count

    fun stdev(axis: Int): Double {
        if (count < 2) return 0.0
        val m = mean(axis)
        return sqrt(((sum2[axis] / count) - m * m).coerceAtLeast(0.0))
    }

    /** The gyro's integral over the run on [axis] (0..2), in the gyro's unit times seconds. */
    fun turned(axis: Int): Double = turned[axis]

    /** Samples missing from the run, from the gaps between timestamps. */
    val lostSamples: Long get() = lost

    /** The lines of the diag log. */
    fun summary(): List<String> {
        if (count < 2) return listOf("  $count sample(s)")
        val n = count - 1 - backwards
        val meanDt = if (n > 0) sumDt / n else 0.0
        val sdDt = if (n > 0) sqrt(((sumDt2 / n) - meanDt * meanDt).coerceAtLeast(0.0)) else 0.0
        fun f(v: Double) = "%.4f".us(v)
        fun axes(from: Int, block: (Int) -> Double) = (from until from + 3).joinToString(" ") { f(block(it)) }
        return listOf(
            "  rate %.1f Hz; interval mean %.3f ms, sd %.3f, min %.3f, max %.3f; gaps %d (%d lost); backwards %d".us(
                hz, meanDt / 1e6, sdDt / 1e6, minDt / 1e6, maxDt / 1e6, gaps, lost, backwards),
            "  gyro  mean ${axes(0, ::mean)}  sd ${axes(0, ::stdev)}  integral ${axes(0, ::turned)}",
            "  accel mean ${axes(3, ::mean)}  sd ${axes(3, ::stdev)}  norm ${f(sqrt((3..5).sumOf { mean(it) * mean(it) }))}",
            "  temp  mean ${f(mean(9))}",
        )
    }

    private companion object {
        const val AXES = 10
    }
}
