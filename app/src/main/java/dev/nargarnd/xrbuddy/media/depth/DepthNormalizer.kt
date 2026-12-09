package dev.nargarnd.xrbuddy.media.depth

import java.nio.ByteBuffer

/**
 * Turns one raw relative-depth frame into stable 0..255 bytes (255 = nearest).
 *
 * Relative-depth models have no fixed scale: every frame comes out with its own range, and using
 * the plain min/max makes the whole picture "breathe" in and out of the screen. So the range is the
 * 2nd..98th percentile (a few outlier pixels can't stretch it) and is smoothed over time with an
 * exponential average, reset on a scene cut so a new shot doesn't inherit the old one's range.
 * Edges are left sharp: StereoView refines them against the picture.
 *
 * Within that range the depths are then partly equalised ([curve]): depths many pixels share are
 * spread apart, and empty stretches of depth (the jump from a far wall to a curtain in front of it)
 * are squeezed. A scene then keeps its relief where its content is, and a lone near object no longer
 * sits a whole range away from everything else, which is where the view synthesis has to fill the
 * widest gaps. The curve is smoothed over time like the range.
 *
 * Black bars in the picture (a letterboxed film, a pillarboxed clip) are left out of both, and sit on
 * the screen plane: the model gives them an arbitrary depth, which would otherwise take a share of
 * the range away from the picture.
 */
class DepthNormalizer(
    /** How fast the range follows each new frame (0..1); lower is steadier but slower to adapt. */
    private val ema: Float = EMA,
    /** How much of the equalised curve is used (0 = the plain linear range, 1 = fully equalised). */
    private val curve: Float = CURVE,
) {
    private val hist = IntArray(BINS)
    private var lo = Float.NaN
    private var hi = Float.NaN
    private var bytes = ByteArray(0)
    private val levels = IntArray(LEVELS)
    /** The equalised curve (level -> 0..255), smoothed over time; NaN until the first map. */
    private val eq = FloatArray(LEVELS) { Float.NaN }
    private val lut = ByteArray(LEVELS)

    fun reset() { lo = Float.NaN; hi = Float.NaN; eq[0] = Float.NaN }

    /**
     * [content]: the part of the map that is picture, as left, top, right, bottom (right and bottom
     * exclusive), in map pixels; null for all of it. Outside it is a black bar.
     */
    fun process(raw: FloatArray, width: Int, height: Int, out: ByteBuffer, reset: Boolean, content: IntArray? = null) {
        val n = width * height
        val left = content?.get(0) ?: 0
        val top = content?.get(1) ?: 0
        val right = content?.get(2) ?: width
        val bottom = content?.get(3) ?: height
        val bars = left > 0 || top > 0 || right < width || bottom < height
        // The range comes from every STRIDE-th value (42,000 of the video model's 168,000): plenty for
        // the 2nd and 98th percentiles, at a quarter of the cost. Values in a bar are skipped.
        val stride = if (n >= 4 * MIN_SAMPLES) STRIDE else 1
        var min = Float.POSITIVE_INFINITY
        var max = Float.NEGATIVE_INFINITY
        var i = 0
        while (i < n) {
            if (!bars || inside(i, width, left, top, right, bottom)) { val v = raw[i]; if (v < min) min = v; if (v > max) max = v }
            i += stride
        }
        if (min > max) { min = 0f; max = 0f } // nothing but bars
        val span = (max - min).coerceAtLeast(1e-6f)

        hist.fill(0)
        val toBin = (BINS - 1) / span
        var samples = 0
        i = 0
        while (i < n) {
            if (!bars || inside(i, width, left, top, right, bottom)) { hist[((raw[i] - min) * toBin).toInt().coerceIn(0, BINS - 1)]++; samples++ }
            i += stride
        }
        val pLo = min + percentileBin(LOW, samples) * span / (BINS - 1)
        val pHi = min + percentileBin(HIGH, samples) * span / (BINS - 1)

        if (reset || lo.isNaN()) { lo = pLo; hi = pHi } else { lo += ema * (pLo - lo); hi += ema * (pHi - hi) }
        val inv = 1f / (hi - lo).coerceAtLeast(1e-6f)

        if (bytes.size < n) bytes = ByteArray(n)
        // ((v - lo) * scale) clamped to 0..255 and rounded, as one multiply-add per value.
        val scale = inv * 255f
        val offset = 0.5f - lo * scale
        val b = bytes
        for (j in 0 until n) {
            val v = raw[j] * scale + offset
            b[j] = (if (v <= 0.5f) 0 else if (v >= 255.5f) 255 else v.toInt()).toByte()
        }
        if (curve > 0f) applyCurve(b, n, width, stride, reset, bars, left, top, right, bottom)
        if (bars) {
            // Bars on the screen plane, row by row: no division per value.
            for (y in 0 until height) {
                val row = y * width
                if (y < top || y >= bottom) b.fill(SCREEN, row, row + width)
                else { b.fill(SCREEN, row, row + left); b.fill(SCREEN, row + right, row + width) }
            }
        }

        out.clear()
        out.put(bytes, 0, n)
        out.rewind()
    }

    /**
     * Equalises [b] in place, [curve] of the way: each level goes to its place in the cumulative
     * histogram of the picture's levels (bars left out), smoothed over time.
     */
    private fun applyCurve(b: ByteArray, n: Int, width: Int, stride: Int, reset: Boolean, bars: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        levels.fill(0)
        var total = 0
        var i = 0
        while (i < n) {
            if (!bars || inside(i, width, left, top, right, bottom)) { levels[b[i].toInt() and 0xff]++; total++ }
            i += stride
        }
        if (total == 0) total = 1
        // Contrast-limited: no level counts for more than CURVE_CLIP times the average, the excess
        // shared out evenly. The curve's slope then stays within reach of the straight line, so a
        // flat page, where most of the map shares a few levels, doesn't have the model's noise on it
        // blown up into depth.
        val cap = CURVE_CLIP * total / LEVELS
        var excess = 0f
        for (l in 0 until LEVELS) if (levels[l] > cap) excess += levels[l] - cap
        val share = excess / LEVELS
        val fresh = reset || eq[0].isNaN()
        var acc = 0f
        for (l in 0 until LEVELS) {
            val count = minOf(levels[l].toFloat(), cap) + share
            // The middle of the level's own share, so an all-one-level map stays where it is.
            val target = 255f * (acc + count * 0.5f) / total
            acc += count
            eq[l] = if (fresh) target else eq[l] + ema * (target - eq[l])
        }
        for (l in 0 until LEVELS) lut[l] = ((1f - curve) * l + curve * eq[l] + 0.5f).toInt().coerceIn(0, 255).toByte()
        for (j in 0 until n) b[j] = lut[b[j].toInt() and 0xff]
    }

    private fun inside(i: Int, width: Int, left: Int, top: Int, right: Int, bottom: Int): Boolean {
        val y = i / width
        val x = i - y * width
        return x in left until right && y in top until bottom
    }

    private fun percentileBin(p: Float, n: Int): Int {
        val target = (p * n).toInt()
        var acc = 0
        for (b in 0 until BINS) { acc += hist[b]; if (acc > target) return b }
        return BINS - 1
    }

    companion object {
        private const val BINS = 1024
        private const val LOW = 0.02f
        private const val HIGH = 0.98f
        private const val EMA = 0.12f
        /** Range statistics from every STRIDE-th value of maps with at least 4 x MIN_SAMPLES values. */
        private const val STRIDE = 4
        private const val MIN_SAMPLES = 10_000
        private const val LEVELS = 256
        /** Half equalised: more relief where the content is, without the model's noise blown up. */
        const val CURVE = 0.5f
        /** No level counts for more than this many times the average in the equalisation. */
        const val CURVE_CLIP = 2f
        /** The screen plane, where black bars sit. */
        private const val SCREEN: Byte = 128.toByte()
    }
}
