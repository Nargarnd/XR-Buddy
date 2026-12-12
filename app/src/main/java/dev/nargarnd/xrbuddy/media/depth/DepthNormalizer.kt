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
 *
 * Last, the map is kept steady over time where the picture is still ([TemporalDepth]), when the
 * caller says where the picture changed.
 */
class DepthNormalizer(
    /** How fast the range follows each new frame (0..1); lower is steadier but slower to adapt. */
    private val ema: Float = EMA,
    /** How much of the equalised curve is used (0 = the plain linear range, 1 = fully equalised). */
    private val curve: Float = CURVE,
    /** Share of the steady map kept where the picture is still ([TemporalDepth]); 0: no steadying. */
    steady: Float = TemporalDepth.KEEP,
) {
    private val temporal = TemporalDepth(steady)
    private val hist = IntArray(BINS)
    private var lo = Float.NaN
    private var hi = Float.NaN
    private var bytes = ByteArray(0)
    private val levels = IntArray(LEVELS)
    /** The equalised curve (level -> 0..255), smoothed over time; NaN until the first map. */
    private val eq = FloatArray(LEVELS) { Float.NaN }
    private val lut = ByteArray(LEVELS)
    /** The sampled values of the picture ([process]), reused map after map. */
    private var picked = FloatArray(0)

    /** How much of the equalised curve is used. */
    val curveAmount: Float get() = curve

    fun reset() { lo = Float.NaN; hi = Float.NaN; eq[0] = Float.NaN; temporal.reset() }

    /**
     * [content]: the part of the map that is picture, as left, top, right, bottom (right and bottom
     * exclusive), in map pixels; null for all of it. Outside it is a black bar. [change]: how much
     * the picture changed in each block since the last map ([TemporalDepth.change]); null: not
     * known, the map is not steadied.
     */
    fun process(raw: FloatArray, width: Int, height: Int, out: ByteBuffer, reset: Boolean, content: IntArray? = null, change: FloatArray? = null) {
        val n = width * height
        val left = content?.get(0) ?: 0
        val top = content?.get(1) ?: 0
        val right = content?.get(2) ?: width
        val bottom = content?.get(3) ?: height
        val bars = left > 0 || top > 0 || right < width || bottom < height
        // The statistics come from every STRIDE-th value (42,000 of the video model's 168,000):
        // plenty for the 2nd and 98th percentiles, at a quarter of the cost. Values in a bar are
        // skipped; the column and row are carried along, so there is no division per value.
        val stride = if (n >= 4 * MIN_SAMPLES) STRIDE else 1
        if (picked.size < (n + stride - 1) / stride) picked = FloatArray((n + stride - 1) / stride)
        var count = 0
        var i = 0
        var x = 0
        var y = 0
        while (i < n) {
            if (!bars || (x >= left && x < right && y >= top && y < bottom)) picked[count++] = raw[i]
            i += stride
            x += stride
            while (x >= width) { x -= width; y++ }
        }
        var min = Float.POSITIVE_INFINITY
        var max = Float.NEGATIVE_INFINITY
        for (k in 0 until count) { val v = picked[k]; if (v < min) min = v; if (v > max) max = v }
        if (count == 0) { min = 0f; max = 0f } // nothing but bars
        val span = (max - min).coerceAtLeast(1e-6f)

        hist.fill(0)
        val toBin = (BINS - 1) / span
        for (k in 0 until count) hist[((picked[k] - min) * toBin).toInt().coerceIn(0, BINS - 1)]++
        val pLo = min + percentileBin(LOW, count) * span / (BINS - 1)
        val pHi = min + percentileBin(HIGH, count) * span / (BINS - 1)

        if (reset || lo.isNaN()) { lo = pLo; hi = pHi } else { lo += ema * (pLo - lo); hi += ema * (pHi - hi) }
        val inv = 1f / (hi - lo).coerceAtLeast(1e-6f)

        if (bytes.size < n) bytes = ByteArray(n)
        // ((v - lo) * scale) clamped to 0..255 and rounded, as one multiply-add per value.
        val scale = inv * 255f
        val offset = 0.5f - lo * scale
        val b = bytes
        if (curve > 0f) {
            updateCurve(count, scale, offset, reset)
            // The linear level and the curve in one pass.
            val t = lut
            for (j in 0 until n) {
                val v = raw[j] * scale + offset
                b[j] = t[if (v <= 0.5f) 0 else if (v >= 255.5f) 255 else v.toInt()]
            }
        } else {
            for (j in 0 until n) {
                val v = raw[j] * scale + offset
                b[j] = (if (v <= 0.5f) 0 else if (v >= 255.5f) 255 else v.toInt()).toByte()
            }
        }
        temporal.apply(b, width, height, change, reset)
        if (bars) {
            // Bars on the screen plane, row by row.
            for (row in 0 until height) {
                val r0 = row * width
                if (row < top || row >= bottom) b.fill(SCREEN, r0, r0 + width)
                else { b.fill(SCREEN, r0, r0 + left); b.fill(SCREEN, r0 + right, r0 + width) }
            }
        }

        out.clear()
        out.put(bytes, 0, n)
        out.rewind()
    }

    /**
     * The curve ([lut]) for this map, [curve] of the way to equalised: each linear level goes to its
     * place in the cumulative histogram of the picture's levels (the sampled values, bars left out),
     * smoothed over time.
     */
    private fun updateCurve(count: Int, scale: Float, offset: Float, reset: Boolean) {
        levels.fill(0)
        for (k in 0 until count) {
            val v = picked[k] * scale + offset
            levels[if (v <= 0.5f) 0 else if (v >= 255.5f) 255 else v.toInt()]++
        }
        val total = maxOf(count, 1)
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
            val c = minOf(levels[l].toFloat(), cap) + share
            // The middle of the level's own share, so an all-one-level map stays where it is.
            val target = 255f * (acc + c * 0.5f) / total
            acc += c
            eq[l] = if (fresh) target else eq[l] + ema * (target - eq[l])
        }
        for (l in 0 until LEVELS) lut[l] = ((1f - curve) * l + curve * eq[l] + 0.5f).toInt().coerceIn(0, 255).toByte()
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
