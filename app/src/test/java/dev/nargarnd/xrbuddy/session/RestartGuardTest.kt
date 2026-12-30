package dev.nargarnd.xrbuddy.session

import dev.nargarnd.xrbuddy.glasses.GlassesController
import dev.nargarnd.xrbuddy.glasses.Viture
import dev.nargarnd.xrbuddy.session.RestartGuard.Cause
import dev.nargarnd.xrbuddy.text.UiText
import dev.nargarnd.xrbuddy.texts.EnglishTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class RestartGuardTest {
    /** The reasons are compared by their English text. */
    @Before fun english() = EnglishTexts.install()

    @Test
    fun fourRestartsInAMinuteAreAllowedTheFifthTrips() {
        val g = RestartGuard()
        repeat(4) { assertTrue(g.allow(Cause.Replugged, 1_000L + it * 5_000)) }
        assertNull(g.tripped)
        assertFalse(g.allow(Cause.Replugged, 30_000))
        assertNotNull(g.tripped)
        assertTrue(g.tripped.toString().contains("5 times in 60 s"))
        assertTrue(g.tripped.toString().contains(Cause.Replugged.label.toString()))
        assertTrue(g.tripped.toString().endsWith(RestartGuard.TRY_AGAIN.toString()))
    }

    @Test
    fun onceTrippedNothingIsAllowedUntilReset() {
        val g = RestartGuard(limit = 1)
        g.allow(Cause.Shell, 0)
        assertFalse(g.allow(Cause.Shell, 1))
        // Long after, still stopped: only an unplug, Start or Connect clears it.
        assertFalse(g.allow(Cause.Replugged, 10 * 60_000L))
        g.reset()
        assertNull(g.tripped)
        assertTrue(g.allow(Cause.Replugged, 10 * 60_000L))
    }

    @Test
    fun restartsOlderThanTheWindowAreNotCounted() {
        val g = RestartGuard()
        // One restart every 16 s never has five in 60 s.
        repeat(20) { assertTrue(g.allow(Cause.Removed, it * 16_000L)) }
        assertNull(g.tripped)
        assertEquals(4, g.count(19 * 16_000L))
    }

    @Test
    fun theReasonNamesTheCauseThatRepeatedMost() {
        val g = RestartGuard()
        g.allow(Cause.Shell, 0)
        repeat(3) { g.allow(Cause.Replaced, 1_000L + it) }
        assertFalse(g.allow(Cause.Replaced, 2_000))
        assertEquals(mapOf(Cause.Shell to 1, Cause.Replaced to 4), g.counts(2_000))
        assertTrue(g.tripped.toString().contains(Cause.Replaced.label.toString()))
        assertTrue(RestartGuard.describe(g.counts(2_000)).startsWith(Cause.Replaced.label.toString()))
    }

    @Test
    fun restartsAfterAModeWasAskedAreNotCounted() {
        val g = RestartGuard()
        g.excuse(0)
        // A film that starts and stops again and again: each canvas request excuses what follows.
        repeat(10) { assertTrue(g.allow(Cause.Replugged, 1_000L + it * 1_000)) }
        assertEquals(0, g.count(11_000))
        // Once the excuse ran out, restarts count again.
        repeat(4) { assertTrue(g.allow(Cause.Replugged, RestartGuard.EXCUSE_MS + it * 1_000)) }
        assertFalse(g.allow(Cause.Replugged, RestartGuard.EXCUSE_MS + 5_000))
    }

    @Test
    fun theDiagRestartIsAlwaysCounted() {
        val g = RestartGuard(limit = 1)
        g.excuse(0)
        assertTrue(g.allow(Cause.Diag, 1))
        assertFalse(g.allow(Cause.Diag, 2))
    }

    @Test
    fun aTripWithAReasonStopsWithIt() {
        val g = RestartGuard()
        g.trip(UiText.plain("The work display lost its picture"))
        assertFalse(g.allow(Cause.Renderer, 0))
        assertEquals(UiText.plain("The work display lost its picture"), g.tripped)
        assertTrue(g.summary(0).contains("stopped: The work display"))
    }

    @Test
    fun aRateTheDisplayDoesNotShowIsToldFromAnotherCanvas() {
        // 120 Hz sent, the phone shows the same width at 60 Hz: the phone's limit.
        assertTrue(GlassesController.rateDiffers(Viture.NATIVE_DISPLAY_1920_1200_120, GlassesController.Shown(1920, 60f)))
        // Shown at 120 Hz: nothing differs.
        assertFalse(GlassesController.rateDiffers(Viture.NATIVE_DISPLAY_1920_1200_120, GlassesController.Shown(1920, 120f)))
        // Another width is another canvas (a stale read-back), not a rate the phone can't drive.
        assertFalse(GlassesController.rateDiffers(Viture.NATIVE_DISPLAY_1920_1200_120, GlassesController.Shown(3840, 60f)))
        // An unknown rate tells nothing.
        assertFalse(GlassesController.rateDiffers(Viture.NATIVE_DISPLAY_1920_1200_120, GlassesController.Shown(1920, 0f)))
    }

    @Test
    fun anUnshownModeIsParsedBack() {
        assertEquals(2 to "60", UnshownModes.parse("2:60"))
        assertEquals(1 to "?", UnshownModes.parse("1"))
        assertNull(UnshownModes.parse("x"))
        assertNull(UnshownModes.parse(null))
        assertTrue(UnshownModes.reasonText("60").toString().startsWith("This phone showed the glasses at 60 Hz only."))
    }
}
