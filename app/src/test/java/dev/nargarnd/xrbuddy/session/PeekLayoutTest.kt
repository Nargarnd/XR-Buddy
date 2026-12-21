package dev.nargarnd.xrbuddy.session

import dev.nargarnd.xrbuddy.session.PeekLayout.Box
import dev.nargarnd.xrbuddy.session.PeekLayout.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where camera peek's windows go on the glasses' canvases, and the JPEG decode size they need. */
class PeekLayoutTest {

    @Test fun standardCanvasGetsOneWindowInTheBottomRightCorner() {
        val boxes = PeekLayout.small(1920, 1200, stereo = false)
        assertEquals(listOf(Box(left = 1095, top = 711, width = 768, height = 432)), boxes)
    }

    @Test fun stereoCanvasGetsTheSameWindowInEachEye() {
        val (left, right) = PeekLayout.small(3840, 1200, stereo = true)
        assertEquals(Box(1095, 711, 768, 432), left)
        assertEquals(left.copy(left = left.left + 1920), right)
    }

    @Test fun ultraWideCanvasIsOneViewNotTwoEyes() {
        val boxes = PeekLayout.small(3840, 1200, stereo = false)
        assertEquals(1, boxes.size)
        // The glasses pan the 3840 px with the head: the window sits in the bottom right corner of
        // the centre 1920 px, where the user looks, at the Standard canvas's size (#148).
        assertEquals(Box(left = 960 + 1920 - 57 - 768, top = 1200 - 57 - 432, width = 768, height = 432), boxes[0])
    }

    @Test fun windowsStayInsideTheirEye() {
        for ((w, h, stereo) in listOf(Triple(1920, 1200, false), Triple(1920, 1080, false), Triple(3840, 1200, true), Triple(3840, 1080, true), Triple(3840, 1200, false))) {
            val eyeW = w / PeekLayout.eyes(stereo)
            PeekLayout.small(w, h, stereo).forEachIndexed { eye, b ->
                assertTrue("$w x $h eye $eye: $b", b.left >= eye * eyeW && b.left + b.width <= (eye + 1) * eyeW && b.top >= 0 && b.top + b.height <= h)
            }
        }
    }

    @Test fun smallWindowDecodesAtHalfSizeAndTheFullViewInFull() {
        val small = PeekLayout.drawnWidth(Size.Small, 3840, 1200, stereo = true)
        val full = PeekLayout.drawnWidth(Size.Full, 3840, 1200, stereo = true)
        assertEquals(768, small)
        assertEquals(1920, full)
        assertEquals(2, PeekLayout.sampleSize(jpegWidth = 1920, drawnWidth = small))
        assertEquals(1, PeekLayout.sampleSize(jpegWidth = 1920, drawnWidth = full))
        assertEquals(1, PeekLayout.sampleSize(jpegWidth = 1920, drawnWidth = PeekLayout.drawnWidth(Size.Full, 1920, 1200, stereo = false)))
    }

    @Test fun sampleSizeNeverDecodesSmallerThanDrawn() {
        assertEquals(4, PeekLayout.sampleSize(jpegWidth = 1920, drawnWidth = 480))
        assertEquals(2, PeekLayout.sampleSize(jpegWidth = 1920, drawnWidth = 481))
        assertEquals(2, PeekLayout.sampleSize(jpegWidth = 1920, drawnWidth = 960))
        assertEquals(1, PeekLayout.sampleSize(jpegWidth = 1920, drawnWidth = 961))
        assertEquals(1, PeekLayout.sampleSize(jpegWidth = 640, drawnWidth = 768))
        // Unknown sizes keep the half-size decode camera peek always used.
        assertEquals(2, PeekLayout.sampleSize(jpegWidth = 0, drawnWidth = 768))
        assertEquals(2, PeekLayout.sampleSize(jpegWidth = 1920, drawnWidth = 0))
    }
}
