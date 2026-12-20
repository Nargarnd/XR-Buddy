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

    @Test fun `a window's library is misplaced anywhere but on its window's display`() {
        assertEquals(false, MoonlightScreens.misplaced(windowDisplayId = 41, displayId = 41))
        // Its display went: Android put it on the phone.
        assertEquals(true, MoonlightScreens.misplaced(windowDisplayId = 41, displayId = 0))
        // Its task outlived the process and Glasses Home brought it to the glasses' own display.
        assertEquals(true, MoonlightScreens.misplaced(windowDisplayId = 41, displayId = 12))
        // From Glasses Home: no window, never misplaced.
        assertEquals(false, MoonlightScreens.misplaced(windowDisplayId = -1, displayId = 12))
        assertEquals(false, MoonlightScreens.misplaced(windowDisplayId = -1, displayId = 0))
    }

    @Test fun `a report closes the Moonlight window it was started for, not a newer one`() {
        val app = dev.nargarnd.xrbuddy.space.windows.SpaceWindows.Content.Home
        val moonlight = dev.nargarnd.xrbuddy.space.windows.SpaceWindows.Content.Moonlight
        val on = dev.nargarnd.xrbuddy.space.windows.SpaceWindows::moonlightWindowOn
        // Window 3 is Moonlight on display 52 (opened again after window 1 on display 41 closed).
        val windows = listOf(Triple(2, app, 41 + 5), Triple(3, moonlight, 52))
        assertEquals(3, on(52, windows))
        // A late report about the old window's display: nothing closes.
        assertEquals(null, on(41, windows))
        // Another window on that display (the app picker) is no Moonlight window.
        assertEquals(null, on(46, windows))
    }

    @Test fun `Moonlight from Glasses Home is no window's`() {
        assertEquals(End.Stays, MoonlightScreens.ended(forWindow = false, finishing = true, asked = false))
        assertEquals(End.Stays, MoonlightScreens.ended(forWindow = false, finishing = true, asked = true))
    }
}
