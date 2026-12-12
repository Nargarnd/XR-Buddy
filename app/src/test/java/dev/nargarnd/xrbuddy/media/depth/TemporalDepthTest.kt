package dev.nargarnd.xrbuddy.media.depth

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class TemporalDepthTest {
    private fun map(n: Int, value: (Int) -> Int) = ByteArray(n) { value(it).coerceIn(0, 255).toByte() }
    private fun u(b: Byte) = b.toInt() and 0xff
    private val still = ByteArray(64) // no change anywhere
    private val moved = ByteArray(64) { 60 } // a large change everywhere

    @Test fun theFirstMapIsTakenAsItIs() {
        val t = TemporalDepth()
        val m = map(64) { it * 3 }
        val copy = m.copyOf()
        t.apply(m, 64, still, reset = false)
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
            val raw = map(64) { 128 + rnd.nextInt(-6, 7) }
            val out = raw.copyOf()
            t.apply(out, 64, still, reset = false)
            if (lastRaw != null && it > 20) {
                for (i in 0 until 64) {
                    rawStep += Math.abs(u(raw[i]) - u(lastRaw!![i]))
                    outStep += Math.abs(u(out[i]) - u(lastOut!![i]))
                }
            }
            lastRaw = raw; lastOut = out
        }
        // The steps from map to map shrink to well under half.
        assertTrue("raw $rawStep, steadied $outStep", outStep < rawStep * 0.45)
    }

    @Test fun whereThePictureMovedTheNewMapIsTaken() {
        val t = TemporalDepth()
        t.apply(map(64) { 100 }, 64, still, reset = false)
        val m = map(64) { 110 }
        t.apply(m, 64, moved, reset = false)
        assertEquals(110, u(m[0]))
    }

    @Test fun aJumpInDepthIsTakenEvenOnAStillPicture() {
        val t = TemporalDepth()
        t.apply(map(64) { 60 }, 64, still, reset = false)
        // A near object the picture's luma didn't show (same brightness): 60 -> 200.
        val m = map(64) { 200 }
        t.apply(m, 64, still, reset = false)
        assertEquals(200, u(m[0]))
    }

    @Test fun aLastingChangeOnAStillPictureIsFollowedWithinAFewMaps() {
        val t = TemporalDepth()
        t.apply(map(64) { 100 }, 64, still, reset = false)
        var v = 0
        repeat(15) {
            val m = map(64) { 110 }
            t.apply(m, 64, still, reset = false)
            v = u(m[0])
        }
        // Half a second at 30 maps a second.
        assertTrue("after 15 maps: $v", v >= 109)
    }

    @Test fun aResetOrAnUnknownChangeStartsAgain() {
        val t = TemporalDepth()
        t.apply(map(64) { 100 }, 64, still, reset = false)
        val a = map(64) { 108 }
        t.apply(a, 64, still, reset = true)
        assertEquals(108, u(a[0]))
        val b = map(64) { 100 }
        t.apply(b, 64, null, reset = false)
        assertEquals(100, u(b[0]))
    }

    @Test fun offKeepsEveryMapAsItIs() {
        val t = TemporalDepth(keep = 0f)
        t.apply(map(64) { 100 }, 64, still, reset = false)
        val m = map(64) { 104 }
        t.apply(m, 64, still, reset = false)
        assertEquals(104, u(m[0]))
    }

    @Test fun theChangeIsTheLargestOfTheNeighbourhood() {
        val w = 5; val h = 4
        val before = ByteArray(w * h) { 50 }
        val now = before.copyOf().also { it[2 * w + 2] = 90 } // one pixel brighter by 40
        val out = ByteArray(w * h)
        TemporalDepth.change(now, before, w, h, out, ByteArray(w * h))
        for (y in 0 until h) for (x in 0 until w) {
            val near = Math.abs(x - 2) <= 1 && Math.abs(y - 2) <= 1
            assertEquals("($x, $y)", if (near) 40 else 0, u(out[y * w + x]))
        }
        // Darker counts the same as brighter.
        TemporalDepth.change(before, now, w, h, out, ByteArray(w * h))
        assertEquals(40, u(out[2 * w + 2]))
    }
}
