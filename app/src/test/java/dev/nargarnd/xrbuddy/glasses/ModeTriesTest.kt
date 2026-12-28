package dev.nargarnd.xrbuddy.glasses

import dev.nargarnd.xrbuddy.glasses.ModeTries.Next
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModeTriesTest {
    private val hz60 = Viture.NATIVE_DISPLAY_1920_1200_60
    private val hz120 = Viture.NATIVE_DISPLAY_1920_1200_120

    /** A session start as the controller does it; true when it sent the mode (the display re-plugs). */
    private fun ModeTries.start(current: Int, stale: Boolean = false): Boolean {
        if (next(hz120, current, stale) != Next.Send) return false
        if (stale) takeDetour(hz120)
        sent(hz120)
        return true
    }

    @Test
    fun aModeThePhoneDoesNotShowIsSentOncePerPlugIn() {
        // The glasses fall back to 60 Hz after each send: the first start sends, the ones its re-plug causes don't.
        val t = ModeTries()
        assertEquals(1, (1..10).count { t.start(current = hz60) })
        assertEquals(Next.NotShown, t.next(hz120, hz60, stale = false))
        t.forget()
        assertTrue(t.start(current = hz60))
    }

    @Test
    fun aStaleModeIsSentOncePerPlugIn() {
        // The glasses say 120 Hz, the display stays at 60.
        val t = ModeTries()
        assertEquals(1, (1..10).count { t.start(current = hz120, stale = true) })
        assertEquals(Next.NotShown, t.next(hz120, hz120, stale = true))
        // By hand the mode may go out again, but not its detour.
        t.askedByHand()
        assertEquals(Next.Stuck, t.next(hz120, hz120, stale = true))
        assertFalse(t.takeDetour(hz120))
    }

    @Test
    fun aModeThatWasShownIsSentAgainWhenTheGlassesLeaveIt() {
        val t = ModeTries()
        assertTrue(t.start(current = hz60))
        assertEquals(Next.Keep, t.next(hz120, hz120, stale = false))
        // A cable seated again within the unplug time: the glasses come back at 60 Hz.
        assertTrue(t.start(current = hz60))
    }

    @Test
    fun anotherModeIsNotHeldBack() {
        val t = ModeTries()
        assertTrue(t.start(current = hz60))
        assertEquals(Next.Send, t.next(hz60, hz120, stale = false))
    }

    @Test
    fun aModeNotShownIsReportedOncePerPlugIn() {
        val t = ModeTries()
        assertTrue(t.firstReport())
        assertFalse(t.firstReport())
        t.forget()
        assertTrue(t.firstReport())
    }
}
