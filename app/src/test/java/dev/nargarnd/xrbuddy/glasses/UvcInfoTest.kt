package dev.nargarnd.xrbuddy.glasses

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UvcInfoTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    private fun le32(v: Int) = intArrayOf(v and 0xff, (v shr 8) and 0xff, (v shr 16) and 0xff, (v shr 24) and 0xff)

    /** An interface descriptor: number, alternate setting, class 0x0E (video), subclass. */
    private fun itf(number: Int, subclass: Int) = bytes(9, 0x04, number, 0, 0, 0x0E, subclass, 0, 0)

    /** A camera input terminal (type 0x0201) with id [id] and three bytes of bmControls. */
    private fun cameraTerminal(id: Int, controls: Int) =
        bytes(18, 0x24, 0x02, id, 0x01, 0x02, 0, 0, 0, 0, 0, 0, 0, 0, 3, controls and 0xff, (controls shr 8) and 0xff, (controls shr 16) and 0xff)

    /** A processing unit with id [id] and two bytes of bmControls. */
    private fun processingUnit(id: Int, controls: Int) = bytes(11, 0x24, 0x05, id, 1, 0, 0, 2, controls and 0xff, (controls shr 8) and 0xff, 0)

    /** An MJPEG frame descriptor with discrete [intervals] (100 ns units). */
    private fun mjpegFrame(index: Int, w: Int, h: Int, vararg intervals: Int): ByteArray {
        val head = intArrayOf(26 + 4 * intervals.size, 0x24, 0x07, index, 0, w and 0xff, w shr 8, h and 0xff, h shr 8) +
            IntArray(8) + le32(0) + le32(intervals.first()) + intArrayOf(intervals.size)
        return bytes(*(head + intervals.flatMap { le32(it).asList() }.toIntArray()))
    }

    private val beastLike = itf(0, 1) + cameraTerminal(1, 0x20000e) + processingUnit(2, 0x177f) +
        itf(1, 2) + bytes(11, 0x24, 0x06, 1, 2, 0, 0, 0, 0, 0, 0) +
        mjpegFrame(1, 1920, 1080, 333_333, 400_000, 666_666) + mjpegFrame(2, 1280, 720, 333_333)

    @Test fun formatsAndFrameRatesAreRead() {
        val d = UvcInfo.parse(beastLike)
        assertEquals(1, d.formats.size)
        assertEquals("MJPEG", d.formats[0].kind)
        assertEquals("1920x1080 @30/25/15 fps", d.formats[0].frames[0].toString())
        assertEquals("1280x720 @30 fps", d.formats[0].frames[1].toString())
    }

    @Test fun theControlEntitiesAreFound() {
        val e = UvcInfo.parse(beastLike).entities!!
        assertEquals(0, e.vcInterface)
        assertEquals(1, e.camera); assertEquals(0x20000e, e.cameraControls)
        assertEquals(2, e.processing); assertEquals(0x177f, e.processingControls)
        // The Beast's camera offers the auto-exposure priority (bit 2) and the gain (bit 9).
        assertTrue((e.cameraControls shr UvcInfo.Control.AePriority.bit) and 1 == 1)
        assertTrue((e.processingControls shr UvcInfo.Control.Gain.bit) and 1 == 1)
    }

    @Test fun noEntitiesWithoutAVideoControlInterface() {
        assertNull(UvcInfo.parse(itf(1, 2) + bytes(11, 0x24, 0x06, 1, 1, 0, 0, 0, 0, 0, 0)).entities)
        assertNull(UvcInfo.parse(ByteArray(0)).entities)
        // A truncated descriptor ends the walk; nothing is read past it.
        assertTrue(UvcInfo.parse(bytes(9, 0x04, 0)).formats.isEmpty())
    }

    @Test fun theGainValueIsAShareOfTheRange() {
        assertEquals(26, UvcInfo.Gain(2, 0, 0, 100).value(UvcInfo.SMOOTH_GAIN))
        assertEquals(74, UvcInfo.Gain(2, 0, 16, 240).value(UvcInfo.SMOOTH_GAIN))
        assertEquals(0, UvcInfo.Gain(2, 0, 0, 100).value(0f))
        assertEquals(100, UvcInfo.Gain(2, 0, 0, 100).value(1.5f))
        // A camera that reports its range backwards gets its minimum.
        assertEquals(10, UvcInfo.Gain(2, 0, 10, 0).value(0.5f))
    }

    private val most = UvcInfo.SMOOTH_GAIN

    @Test fun aDimPictureKeepsTheMostGain() {
        // The lit room of #53: luma 22 at the most gain, far under the target. No more gain than that.
        assertEquals(most, UvcInfo.nextGainShare(22f, most), 0f)
        // From no gain, a dim picture goes straight to the most.
        assertEquals(most, UvcInfo.nextGainShare(13f, 0f), 0f)
    }

    @Test fun aBrightPictureLosesItsGain() {
        // The bright scene of #53: luma 105-114 at the most gain. The gain comes down in steps.
        val first = UvcInfo.nextGainShare(110f, most)
        assertTrue(first < most)
        // With no gain the camera's own exposure holds the target: nothing to change.
        assertEquals(0f, UvcInfo.nextGainShare(80f, 0f), 0f)
        // Brighter than the target with no gain: there is nothing to take away.
        assertEquals(0f, UvcInfo.nextGainShare(130f, 0f), 0f)
    }

    @Test fun aPictureNearTheTargetKeepsItsGain() {
        assertEquals(0.1f, UvcInfo.nextGainShare(86f, 0.1f), 0f)
        assertEquals(0.1f, UvcInfo.nextGainShare(73f, 0.1f), 0f)
        // No picture measured (luma 0): leave the gain.
        assertEquals(0.2f, UvcInfo.nextGainShare(0f, 0.2f), 0f)
    }

    @Test fun inBetweenTheGainBringsThePictureToTheTarget() {
        // Luma 50 with no gain: the target needs a factor of 1.6, so (1.6 - 1) / GAIN_FACTOR of the range.
        assertEquals((80f / 50f - 1f) / UvcInfo.GAIN_FACTOR, UvcInfo.nextGainShare(50f, 0f), 1e-4f)
        // The same picture seen at that gain is at the target, and stays.
        val share = UvcInfo.nextGainShare(50f, 0f)
        assertEquals(share, UvcInfo.nextGainShare(50f * (1f + UvcInfo.GAIN_FACTOR * share), share), 0f)
    }
}
