package dev.nargarnd.xrbuddy.media.depth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.sin

/**
 * DepthNormalizer: the range from a quarter of the values (same bytes as before 0.4.0 without the
 * curve), the partly equalised curve, and black bars.
 */
class DepthNormalizerTest {

    /** The normalisation as it was before 0.4.0: statistics over every value. */
    private fun reference(raw: FloatArray): ByteArray {
        val bins = 1024
        val min = raw.min(); val max = raw.max()
        val span = (max - min).coerceAtLeast(1e-6f)
        val hist = IntArray(bins)
        for (v in raw) hist[((v - min) / span * (bins - 1)).toInt()]++
        fun pct(p: Float): Int { var acc = 0; for (b in 0 until bins) { acc += hist[b]; if (acc > (p * raw.size).toInt()) return b }; return bins - 1 }
        val lo = min + pct(0.02f) * span / (bins - 1)
        val hi = min + pct(0.98f) * span / (bins - 1)
        val scale = 255f / (hi - lo).coerceAtLeast(1e-6f)
        return ByteArray(raw.size) { i -> (((raw[i] - lo) * scale).coerceIn(0f, 255f) + 0.5f).toInt().toByte() }
    }

    /** A depth-like map: a gradient (floor to horizon), discs in front, a little noise. */
    private fun depthMap(w: Int, h: Int): FloatArray = FloatArray(w * h) { i ->
        val x = i % w; val y = i / w
        var d = 1f + 3f * y / h + 0.05f * sin(x * 0.37f) * sin(y * 0.21f)
        if ((x - 150) * (x - 150) + (y - 200) * (y - 200) < 60 * 60) d = 6f
        if ((x - 400) * (x - 400) + (y - 150) * (y - 150) < 30 * 30) d = 8f
        d
    }

    @Test fun sameBytesAsTheFullStatistics() {
        val w = 546; val h = 308
        val raw = depthMap(w, h)
        val out = ByteBuffer.allocateDirect(w * h)
        DepthNormalizer(curve = 0f).process(raw, w, h, out, reset = true)
        val ours = ByteArray(w * h).also { out.get(it) }
        val ref = reference(raw)
        var worst = 0; var off = 0
        for (i in ours.indices) {
            val d = abs((ours[i].toInt() and 0xff) - (ref[i].toInt() and 0xff))
            worst = maxOf(worst, d); if (d > 1) off++
        }
        assertTrue("worst difference $worst levels", worst <= 2)
        assertTrue("$off values more than 1 level off", off < raw.size / 1000)
    }

    @Test fun smallMapsUseEveryValue() {
        val raw = depthMap(100, 60)
        val out = ByteBuffer.allocateDirect(raw.size)
        DepthNormalizer(curve = 0f).process(raw, 100, 60, out, reset = true)
        val ours = ByteArray(raw.size).also { out.get(it) }
        assertTrue(ours.contentEquals(reference(raw)))
    }

    /** The normaliser with sampled statistics and its smoothing, written out for comparison. */
    private class After15(private val ema: Float) {
        private val hist = IntArray(1024)
        private var lo = Float.NaN
        private var hi = Float.NaN
        fun reset() { lo = Float.NaN; hi = Float.NaN }
        fun process(raw: FloatArray, n: Int, reset: Boolean): ByteArray {
            val stride = if (n >= 40_000) 4 else 1
            var min = Float.POSITIVE_INFINITY; var max = Float.NEGATIVE_INFINITY
            var i = 0
            while (i < n) { val v = raw[i]; if (v < min) min = v; if (v > max) max = v; i += stride }
            val span = (max - min).coerceAtLeast(1e-6f)
            hist.fill(0)
            val toBin = 1023 / span
            var samples = 0
            i = 0
            while (i < n) { hist[((raw[i] - min) * toBin).toInt()]++; samples++; i += stride }
            fun pct(p: Float): Int { val t = (p * samples).toInt(); var acc = 0; for (b in 0 until 1024) { acc += hist[b]; if (acc > t) return b }; return 1023 }
            val pLo = min + pct(0.02f) * span / 1023
            val pHi = min + pct(0.98f) * span / 1023
            if (reset || lo.isNaN()) { lo = pLo; hi = pHi } else { lo += ema * (pLo - lo); hi += ema * (pHi - hi) }
            val scale = 1f / (hi - lo).coerceAtLeast(1e-6f) * 255f
            val offset = 0.5f - lo * scale
            return ByteArray(n) { j -> val v = raw[j] * scale + offset; (if (v <= 0.5f) 0 else if (v >= 255.5f) 255 else v.toInt()).toByte() }
        }
    }

    /** A reused (pooled) output buffer gets the same bytes, map after map. */
    @Test fun sameBytesInAReusedBuffer() {
        val w = 546; val h = 308; val n = w * h
        val ours = DepthNormalizer(0.12f, curve = 0f)
        val before = After15(0.12f)
        val out = ByteBuffer.allocateDirect(n)
        val got = ByteArray(n)
        // A moving scene with a cut at map 5: the smoothing and the reset both take part.
        for (k in 0 until 8) {
            val raw = depthMap(w, h)
            val shift = if (k < 5) 0.2f * k else 3f + 0.1f * k
            for (i in raw.indices) raw[i] = raw[i] * (1f + 0.05f * k) + shift
            val cut = k == 0 || k == 5
            ours.process(raw, w, h, out, reset = cut)
            out.get(got); out.rewind()
            assertTrue("map $k differs", got.contentEquals(before.process(raw, n, cut)))
        }
    }

    private fun bytes(n: DepthNormalizer, raw: FloatArray, w: Int, h: Int, reset: Boolean = true, content: IntArray? = null): IntArray {
        val out = ByteBuffer.allocateDirect(w * h)
        n.process(raw, w, h, out, reset, content)
        return IntArray(w * h) { out.get(it).toInt() and 0xff }
    }

    /** Bars sit on the screen plane and take no part in the range: the picture gets the same bytes as without them. */
    @Test fun barsAreLeftOut() {
        val w = 546; val h = 308; val top = 30; val bottom = 278
        val picture = depthMap(w, h)
        val barred = picture.copyOf()
        // The model gives bars some arbitrary depth, here far nearer than anything in the picture.
        for (i in barred.indices) if (i / w < top || i / w >= bottom) barred[i] = 20f
        val box = intArrayOf(0, top, w, bottom)
        val withBars = bytes(DepthNormalizer(curve = 0f), barred, w, h, content = box)
        val without = bytes(DepthNormalizer(curve = 0f), picture, w, h, content = box)
        for (i in withBars.indices) {
            if (i / w < top || i / w >= bottom) assertEquals("bar at $i", 128, withBars[i])
            else assertEquals("picture at $i", without[i], withBars[i])
        }
        // And without the box the bars would have taken the top of the range from the picture.
        val unboxed = bytes(DepthNormalizer(curve = 0f), barred, w, h)
        assertTrue(unboxed.copyOfRange(top * w, bottom * w).max() < withBars.copyOfRange(top * w, bottom * w).max())
    }

    /**
     * Pillarbox bars on a map whose width is no multiple of the sampling stride: the statistics come
     * from exactly the sampled values inside the box, the column carried along without a division.
     */
    @Test fun pillarboxBarsOnAnOddWidth() {
        val w = 547; val h = 300; val left = 61; val right = 487
        val raw = depthMap(w, h)
        for (i in raw.indices) if (i % w < left || i % w >= right) raw[i] = 30f
        val got = bytes(DepthNormalizer(curve = 0f), raw, w, h, content = intArrayOf(left, 0, right, h))
        // The same statistics written out with i % w, over every 4th value inside the box.
        val picked = raw.indices.filter { it % 4 == 0 && it % w in left until right }.map { raw[it] }
        val min = picked.min(); val max = picked.max(); val span = max - min
        val hist = IntArray(1024)
        for (v in picked) hist[((v - min) * (1023 / span)).toInt().coerceIn(0, 1023)]++
        fun pct(p: Float): Int { var acc = 0; for (b in 0 until 1024) { acc += hist[b]; if (acc > (p * picked.size).toInt()) return b }; return 1023 }
        val lo = min + pct(0.02f) * span / 1023; val hi = min + pct(0.98f) * span / 1023
        val scale = 255f / (hi - lo); val offset = 0.5f - lo * scale
        for (i in raw.indices) {
            val want = if (i % w < left || i % w >= right) 128 else (raw[i] * scale + offset).let { if (it <= 0.5f) 0 else if (it >= 255.5f) 255 else it.toInt() }
            assertEquals("value $i", want, got[i])
        }
    }

    /** reset() forgets the curve as well as the range: the next map starts afresh. */
    @Test fun resetForgetsTheCurve() {
        val w = 300; val h = 200
        val a = FloatArray(w * h) { i -> 1f + (i / w).toFloat() / h }
        val b = FloatArray(w * h) { i -> if (i / w < 160) 1f + 0.1f * (i / w) / h else 2f }
        val n = DepthNormalizer(0.12f, curve = 1f)
        bytes(n, a, w, h)
        n.reset()
        val afterReset = bytes(n, b, w, h, reset = false)
        val fresh = bytes(DepthNormalizer(0.12f, curve = 1f), b, w, h)
        assertTrue(afterReset.contentEquals(fresh))
    }

    /** The curve keeps the order of depths, and spreads the levels most of the picture shares. */
    @Test fun theCurveSpreadsCrowdedDepthsAndKeepsTheirOrder() {
        val w = 300; val h = 200
        // 80 % of the picture between 1.0 and 1.5 (a far wall with relief), 20 % at 5 (a near object).
        val raw = FloatArray(w * h) { i -> if (i % w < 240) 1f + 0.5f * (i / w) / h else 5f }
        val linear = bytes(DepthNormalizer(curve = 0f), raw, w, h)
        val curved = bytes(DepthNormalizer(curve = 0.5f), raw, w, h)
        val wallLinear = linear.filterIndexed { i, _ -> i % w < 240 }
        val wallCurved = curved.filterIndexed { i, _ -> i % w < 240 }
        assertTrue("the wall gets more relief", wallCurved.max() - wallCurved.min() > wallLinear.max() - wallLinear.min())
        assertTrue("the near object stays in front", curved.filterIndexed { i, _ -> i % w >= 240 }.min() > wallCurved.max())
        val order = raw.indices.sortedBy { raw[it] }
        for (k in 1 until order.size) assertTrue(curved[order[k]] >= curved[order[k - 1]])
    }

    /** Like the range, the curve moves a little per map and jumps at a scene cut. */
    @Test fun theCurveIsSmoothedOverTime() {
        val w = 300; val h = 200
        // The same 2nd..98th percentile range (1 to 2: a tenth of each map at either end), so only the
        // spread in between differs: even in a, crowded near 1 in b.
        fun map(crowded: Boolean) = FloatArray(w * h) { i ->
            val y = i / w
            when {
                y < 20 -> 1f
                y >= 180 -> 2f
                crowded -> 1f + 0.1f * (y - 20) / 160
                else -> 1f + (y - 20).toFloat() / 160
            }
        }
        val a = map(crowded = false)
        val b = map(crowded = true)
        val n = DepthNormalizer(0.12f, curve = 1f)
        bytes(n, a, w, h)
        val smoothed = bytes(n, b, w, h, reset = false)
        val cut = bytes(DepthNormalizer(0.12f, curve = 1f), b, w, h)
        val linear = bytes(DepthNormalizer(0.12f, curve = 0f), b, w, h)
        // The crowded part: at a cut fully spread, smoothed only a little of the way from linear.
        val part = (40 * w until 160 * w)
        fun spread(v: IntArray) = part.maxOf { v[it] } - part.minOf { v[it] }
        assertTrue("cut ${spread(cut)} > smoothed ${spread(smoothed)} > linear ${spread(linear)}",
            spread(cut) > spread(smoothed) && spread(smoothed) > spread(linear))
    }

    @Test fun theFloatTargetHoldsTheWholeTensor() {
        assertEquals(546 to 231, DepthEngine.floatTarget(546, 308)) // 504,504 floats exactly
        assertEquals(392 to 168, DepthEngine.floatTarget(392, 224))
        val (w, h) = DepthEngine.floatTarget(5, 3)                    // 45 floats: 12 texels, 3 rows of 5
        assertTrue(4 * w * h >= 45 && 4 * w * (h - 1) < 45)
    }
}
