package dev.nargarnd.xrbuddy.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

class JpegCheckTest {
    /** A baseline JPEG of a picture with detail, as the JDK writes it (one scan, no restarts). */
    private fun jpeg(w: Int = 160, h: Int = 96): ByteArray {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until h) for (x in 0 until w) img.setRGB(x, y, (x * 7 xor y * 13) * 0x010203 and 0xFFFFFF)
        return ByteArrayOutputStream().also { ImageIO.write(img, "jpg", it) }.toByteArray()
    }

    @Test fun aWholeFrameIsIntact() = assertTrue(JpegCheck.isIntact(jpeg()))

    @Test fun aFrameMissingDataIsNot() {
        val whole = jpeg()
        // Lost USB packets: a run of bytes from the middle of the scan is gone, SOI and EOI kept.
        val cut = whole.copyOfRange(0, whole.size / 2) + whole.copyOfRange(whole.size / 2 + 300, whole.size)
        assertFalse(JpegCheck.isIntact(cut))
    }

    // rowsBefore: what of a frame is whole above a lost packet (#54).

    @Test fun allRowsAreWholeWhenTheGapIsAtTheEnd() {
        val whole = jpeg()
        assertEquals(96, JpegCheck.rowsBefore(whole, whole.size))
    }

    @Test fun noRowIsWholeWhenTheGapIsInTheHeaders() {
        val whole = jpeg()
        assertEquals(0, JpegCheck.rowsBefore(whole, 100))
        assertEquals(0, JpegCheck.rowsBefore(whole, 0))
    }

    @Test fun theRowsGrowWithTheGapsPosition() {
        val whole = jpeg()
        var last = 0
        for (at in 0..whole.size step whole.size / 40) {
            val rows = JpegCheck.rowsBefore(whole, at)
            assertTrue("rows $rows at byte $at, after $last", rows >= last)
            // Whole rows of MCUs only: 8 or 16 pixels high.
            assertEquals(0, rows % 8)
            last = rows
        }
        assertTrue(JpegCheck.rowsBefore(whole, whole.size / 2) in 16..80)
    }

    @Test fun aFrameWithAGapCountsTheSameRowsAsTheWholeOneUpToThere() {
        val whole = jpeg()
        for (at in listOf(whole.size / 3, whole.size / 2, whole.size * 3 / 4)) {
            // What follows the gap is from further on in the picture: it must not add rows.
            val cut = whole.copyOfRange(0, at) + whole.copyOfRange(at + 300, whole.size)
            assertEquals(JpegCheck.rowsBefore(whole, at), JpegCheck.rowsBefore(cut, at))
            assertFalse(JpegCheck.isIntact(cut))
        }
    }

    @Test fun rowsOfSomethingThatIsNotAJpeg() {
        assertEquals(0, JpegCheck.rowsBefore(ByteArray(0), 0))
        assertEquals(0, JpegCheck.rowsBefore(byteArrayOf(0x12, 0x34, 0x56, 0x78), 4))
    }

    @Test fun notAJpeg() {
        assertFalse(JpegCheck.isIntact(ByteArray(0)))
        assertFalse(JpegCheck.isIntact(byteArrayOf(0x12, 0x34, 0x56, 0x78)))
        assertFalse(JpegCheck.isIntact(jpeg().copyOf(3)))
    }
}
