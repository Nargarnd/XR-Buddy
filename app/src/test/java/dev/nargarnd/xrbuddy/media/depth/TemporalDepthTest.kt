package dev.nargarnd.xrbuddy.media.depth

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class TemporalDepthTest {
    private val w = 32
    private val h = 24
    private val n = w * h
    private val blocks = TemporalDepth.blocksX(w) * TemporalDepth.blocksY(h)
    private val still = FloatArray(blocks) // no change in any block
    private val moved = FloatArray(blocks) { 40f } // a large change in every block

    private fun map(value: (Int) -> Int) = ByteArray(n) { value(it).coerceIn(0, 255).toByte() }
    private fun u(b: Byte) = b.toInt() and 0xff

    @Test fun theFirstMapIsTakenAsItIs() {
        val t = TemporalDepth()
        val m = map { it % 200 }
        val copy = m.copyOf()
        t.apply(m, w, h, still, reset = false)
        assertArrayEquals(copy, m)
    }

    @Test fun noiseOnAStillPictureShrinks() {
        val t = TemporalDepth()
        val rnd = Random(1)
        var rawStep = 0.0
        var outStep = 0.0
        var lastRaw: ByteArray? = null
        var lastOut: ByteArray? = null
        repeat(200) {
            val raw = map { 128 + rnd.nextInt(-6, 7) }
            val out = raw.copyOf()
            t.apply(out, w, h, still, reset = false)
            if (lastRaw != null && it > 20) {
                for (i in 0 until n) {
                    rawStep += Math.abs(u(raw[i]) - u(lastRaw!![i]))
                    outStep += Math.abs(u(out[i]) - u(lastOut!![i]))
                }
            }
            lastRaw = raw; lastOut = out
        }
        assertTrue("raw $rawStep, steadied $outStep", outStep < rawStep * 0.45)
    }

    @Test fun whereThePictureMovedTheNewMapIsTaken() {
        val t = TemporalDepth()
        t.apply(map { 100 }, w, h, still, reset = false)
        val m = map { 110 }
        t.apply(m, w, h, moved, reset = false)
        assertEquals(110, u(m[0]))
        assertEquals(110, u(m[n - 1]))
    }

    @Test fun aJumpInDepthIsTakenEvenOnAStillPicture() {
        val t = TemporalDepth()
        t.apply(map { 60 }, w, h, still, reset = false)
        // A near object the picture's luma didn't show (same brightness): 60 -> 200.
        val m = map { 200 }
        t.apply(m, w, h, still, reset = false)
        assertEquals(200, u(m[0]))
    }

    @Test fun aLastingChangeOnAStillPictureIsFollowedWithinAFewMaps() {
        val t = TemporalDepth()
        t.apply(map { 100 }, w, h, still, reset = false)
        var v = 0
        repeat(15) {
            val m = map { 110 }
            t.apply(m, w, h, still, reset = false)
            v = u(m[0])
        }
        // Half a second at 30 maps a second.
        assertTrue("after 15 maps: $v", v >= 109)
    }

    @Test fun aResetOrAnUnknownChangeStartsAgain() {
        val t = TemporalDepth()
        t.apply(map { 100 }, w, h, still, reset = false)
        val a = map { 108 }
        t.apply(a, w, h, still, reset = true)
        assertEquals(108, u(a[0]))
        val b = map { 100 }
        t.apply(b, w, h, null, reset = false)
        assertEquals(100, u(b[0]))
    }

    @Test fun offKeepsEveryMapAsItIs() {
        val t = TemporalDepth(keep = 0f)
        t.apply(map { 100 }, w, h, still, reset = false)
        val m = map { 104 }
        t.apply(m, w, h, still, reset = false)
        assertEquals(104, u(m[0]))
    }

    /** The artifacts of the first version: still and moving blocks side by side must not speckle the map. */
    @Test fun stillAndMovingBlocksSideBySideGiveASmoothMap() {
        val t = TemporalDepth()
        t.apply(map { 100 }, w, h, still, reset = false)
        val bx = TemporalDepth.blocksX(w)
        val checker = FloatArray(blocks) { b -> if ((b % bx + b / bx) % 2 == 0) 0f else 40f }
        val m = map { 116 }
        t.apply(m, w, h, checker, reset = false)
        // Every value lies between the old and the new depth, and neighbours differ by little.
        for (y in 0 until h) for (x in 0 until w) {
            val v = u(m[y * w + x])
            assertTrue("($x, $y) = $v", v in 100..116)
            if (x > 0) assertTrue("step at ($x, $y)", Math.abs(v - u(m[y * w + x - 1])) <= 4)
            if (y > 0) assertTrue("step at ($x, $y)", Math.abs(v - u(m[(y - 1) * w + x])) <= 4)
        }
    }

    @Test fun theChangeIsTheMeanOfEachBlock() {
        val before = ByteArray(n) { 50 }
        // One block 8 brighter everywhere, one pixel 64 brighter in another block (grain).
        val now = before.copyOf()
        for (y in 0 until 8) for (x in 8 until 16) now[y * w + x] = 58
        now[10 * w + 3] = 114
        val out = FloatArray(blocks)
        TemporalDepth.change(now, before, w, h, out)
        val bx = TemporalDepth.blocksX(w)
        assertEquals(8f, out[1], 1e-4f)
        assertEquals(1f, out[1 * bx + 0], 1e-4f)
        assertEquals(0f, out[0], 1e-4f)
        // Darker counts the same as brighter.
        TemporalDepth.change(before, now, w, h, out)
        assertEquals(8f, out[1], 1e-4f)
    }

    @Test fun blocksAtTheEdgesAreSmaller() {
        // 13 x 9: the last block column is 5 wide, the last block row 1 high.
        val before = ByteArray(13 * 9)
        val now = ByteArray(13 * 9) { 10 }
        val out = FloatArray(TemporalDepth.blocksX(13) * TemporalDepth.blocksY(9))
        TemporalDepth.change(now, before, 13, 9, out)
        for (v in out) assertEquals(10f, v, 1e-4f)
    }
}
