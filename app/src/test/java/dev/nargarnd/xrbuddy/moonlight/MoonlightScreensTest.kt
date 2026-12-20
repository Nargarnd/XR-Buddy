package dev.nargarnd.xrbuddy.moonlight

import dev.nargarnd.xrbuddy.moonlight.MoonlightScreens.End
import org.junit.Assert.assertEquals
import org.junit.Test

/** #132: what the end of a Moonlight library instance means for its window in XR Space. */
class MoonlightScreensTest {
    @Test fun `a library that Android destroys under a stream keeps its window`() {
        // "Don't keep activities", low memory, a configuration change: not finishing, made again later.
        assertEquals(End.Stays, MoonlightScreens.ended(forWindow = true, finishing = false, asked = false))
        assertEquals(End.Stays, MoonlightScreens.ended(forWindow = true, finishing = false, asked = true))
    }

    @Test fun `a window's library that closes by itself takes its window with it`() {
        assertEquals(End.Gone, MoonlightScreens.ended(forWindow = true, finishing = true, asked = false))
    }

    @Test fun `a close the space asked for is not reported back to it`() {
        assertEquals(End.Closed, MoonlightScreens.ended(forWindow = true, finishing = true, asked = true))
    }

    @Test fun `Moonlight from Glasses Home is no window's`() {
        assertEquals(End.Stays, MoonlightScreens.ended(forWindow = false, finishing = true, asked = false))
        assertEquals(End.Stays, MoonlightScreens.ended(forWindow = false, finishing = true, asked = true))
    }
}
