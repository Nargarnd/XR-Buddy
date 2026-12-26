package dev.nargarnd.xrbuddy.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PicturePathTest {
    @Test fun `auto keeps the platform rule for apps on the glasses display`() {
        assertTrue(PicturePath.Auto.hostsApps(sdk = 35, mirrorBuiltIn = 1))
        assertTrue(PicturePath.Auto.hostsApps(sdk = 36, mirrorBuiltIn = 1))
        assertTrue(PicturePath.Auto.hostsApps(sdk = 37, mirrorBuiltIn = 0))
        assertFalse(PicturePath.Auto.hostsApps(sdk = 37, mirrorBuiltIn = 1))
        assertFalse(PicturePath.Auto.hostsApps(sdk = 38, mirrorBuiltIn = 1))
    }

    @Test fun `work display and mirror never put apps on the glasses display`() {
        for (sdk in listOf(35, 36, 37, 38)) for (m in listOf(0, 1)) for (refused in listOf(false, true)) {
            assertFalse(PicturePath.Composed.hostsApps(sdk, m, refused))
            assertFalse(PicturePath.Mirror.hostsApps(sdk, m, refused))
        }
    }

    @Test fun `auto uses the work display where the glasses display refused Glasses Home`() {
        for (sdk in listOf(35, 36, 37, 38)) for (m in listOf(0, 1)) {
            assertFalse(PicturePath.Auto.hostsApps(sdk, m, refused = true))
        }
        assertTrue(PicturePath.Auto.hostsApps(sdk = 36, mirrorBuiltIn = 0, refused = false))
    }

    @Test fun `auto and mirror show the work display as a mirror, the composed path doesn't`() {
        assertTrue(PicturePath.Auto.mirrors)
        assertTrue(PicturePath.Mirror.mirrors)
        assertFalse(PicturePath.Composed.mirrors)
        // An unknown saved key is Auto, so an older or newer app's choice mirrors too.
        assertTrue(PicturePath.of("next-year").mirrors)
    }

    @Test fun `saved paths read back, unknown or missing ones are auto`() {
        for (p in PicturePath.entries) assertEquals(p, PicturePath.of(p.key))
        assertEquals(PicturePath.Auto, PicturePath.of(null))
        assertEquals(PicturePath.Auto, PicturePath.of(""))
        assertEquals(PicturePath.Auto, PicturePath.of("Mirror"))
        assertEquals(PicturePath.Auto, PicturePath.of("host"))
    }

    @Test fun `keys stay stable, they are saved in the preferences`() {
        assertEquals(listOf("auto", "composed", "mirror"), PicturePath.entries.map { it.key })
    }

    @Test fun `mirror of a glasses-sized work display is pixel exact`() {
        assertEquals(1f to 1f, PicturePath.mirrorScale(1920, 1200, 1920, 1200))
        assertEquals(1f to 1f, PicturePath.mirrorScale(3840, 1200, 3840, 1200))
    }

    @Test fun `mirror of another size is stretched like the composed picture`() {
        assertEquals(2f to 1f, PicturePath.mirrorScale(3840, 1200, 1920, 1200))
        assertEquals(0.5f to 0.5f, PicturePath.mirrorScale(960, 600, 1920, 1200))
    }

    @Test fun `unknown sizes leave the mirror 1 to 1`() {
        assertEquals(1f to 1f, PicturePath.mirrorScale(0, 0, 1920, 1200))
        assertEquals(1f to 1f, PicturePath.mirrorScale(1920, 1200, 0, 1200))
        assertEquals(1f to 1f, PicturePath.mirrorScale(-1, 1200, 1920, 1200))
    }
}
