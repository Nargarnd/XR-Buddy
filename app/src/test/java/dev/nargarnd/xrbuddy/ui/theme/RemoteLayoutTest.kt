package dev.nargarnd.xrbuddy.ui.theme

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteLayoutTest {
    @Test fun `a phone held upright keeps the upright layout`() {
        assertFalse(RemoteLayout.isWide(400f, 869f))
        assertFalse(RemoteLayout.isWide(360f, 640f))
    }

    @Test fun `a phone held sideways gets the wide layout`() {
        assertTrue(RemoteLayout.isWide(869f, 400f))
        assertTrue(RemoteLayout.isWide(640f, 360f))
    }

    @Test fun `a handheld console with a 16 to 9 screen gets the wide layout`() {
        assertTrue(RemoteLayout.isWide(731f, 411f))
        assertTrue(RemoteLayout.isWide(960f, 540f))
    }

    @Test fun `a tablet is high enough for the upright layout, also held sideways`() {
        assertFalse(RemoteLayout.isWide(1280f, 800f))
        assertFalse(RemoteLayout.isWide(800f, 1280f))
    }

    @Test fun `a square window keeps the upright layout`() {
        assertFalse(RemoteLayout.isWide(500f, 500f))
    }

    @Test fun `a window too narrow for the two columns keeps the upright layout`() {
        // Half of a split screen on a phone held sideways, a square cover screen.
        assertFalse(RemoteLayout.isWide(430f, 400f))
        assertFalse(RemoteLayout.isWide(599f, 400f))
        assertTrue(RemoteLayout.isWide(600f, 400f))
    }
}
