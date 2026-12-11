package dev.nargarnd.xrbuddy.session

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

    @Test fun notAJpeg() {
        assertFalse(JpegCheck.isIntact(ByteArray(0)))
        assertFalse(JpegCheck.isIntact(byteArrayOf(0x12, 0x34, 0x56, 0x78)))
        assertFalse(JpegCheck.isIntact(jpeg().copyOf(3)))
    }
}
