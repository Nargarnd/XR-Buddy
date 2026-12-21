package dev.nargarnd.xrbuddy.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Test

/** The part of a glasses screen seen without a turn of the head (#148). */
class GlassesViewTest {
    @Test fun `the Wide canvas is seen through its centre half`() {
        assertEquals(1920, glassesViewWidth(3840, 1200))
        // VITURE's 3840 x 1080 Wide variant: a 16:9 view, as its Standard picture.
        assertEquals(1920, glassesViewWidth(3840, 1080))
    }

    @Test fun `a screen exactly twice as wide as tall is seen whole`() = assertEquals(2400, glassesViewWidth(2400, 1200))

    @Test fun `the Standard canvas and a 3D desktop are seen whole`() {
        assertEquals(1920, glassesViewWidth(1920, 1200))
        assertEquals(1920, glassesViewWidth(1920, 1080))
    }

    @Test fun `an XR Space window is seen whole, also upright`() {
        assertEquals(1600, glassesViewWidth(1600, 900))
        assertEquals(900, glassesViewWidth(900, 1600))
    }
}
