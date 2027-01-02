package dev.nargarnd.xrbuddy.session

import dev.nargarnd.xrbuddy.session.DisplayEvents.Action
import dev.nargarnd.xrbuddy.session.DisplayEvents.Session
import dev.nargarnd.xrbuddy.session.DisplayEvents.Shown
import dev.nargarnd.xrbuddy.session.DisplayEvents.Why
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the session does for each event of the glasses display (#266). */
class DisplayEventsTest {
    private val standard = Shown(displayId = 2, plug = 1, width = 1920, height = 1200, hz = 120f)
    private val wide = standard.copy(width = 3840, hz = 60f)
    private fun running(on: Shown, now: Shown?) = DisplayEvents.action(now, Session.Active(on))

    // ---- The display goes ---------------------------------------------------------------------

    @Test fun aSessionStopsWhenItsDisplayGoes() {
        assertEquals(Action.Stop, running(standard, null))
        assertEquals(Action.Stop, DisplayEvents.action(null, Session.Starting))
    }

    @Test fun aDisplayThatGoesIsCountedOnlyWithTheGlassesStillOnUsb() {
        assertEquals(RestartGuard.Cause.Removed, DisplayEvents.countedAfterStop(onUsb = true))
        assertEquals(null, DisplayEvents.countedAfterStop(onUsb = false))
    }

    @Test fun anErrorIsCleanedUpWhenTheDisplayGoes() {
        assertEquals(Action.CleanUp, DisplayEvents.action(null, Session.Error))
    }

    @Test fun withNoSessionADisplayThatGoesChangesNothing() {
        assertEquals(Action.Nothing, DisplayEvents.action(null, Session.Idle))
        assertEquals(Action.Nothing, DisplayEvents.action(null, Session.Restoring))
    }

    // ---- The display is there, no session runs --------------------------------------------------

    @Test fun aDisplayThatComesStartsASession() {
        assertEquals(Action.Start(counted = null), DisplayEvents.action(standard, Session.Idle))
    }

    @Test fun aStartAfterAnErrorIsCounted() {
        assertEquals(Action.Start(RestartGuard.Cause.StartFailed), DisplayEvents.action(standard, Session.Error))
    }

    @Test fun aStartOrStopUnderWayIsLeftAlone() {
        assertEquals(Action.Nothing, DisplayEvents.action(standard, Session.Starting))
        assertEquals(Action.Nothing, DisplayEvents.action(standard, Session.Restoring))
    }

    // ---- The display changes under a session ------------------------------------------------------

    @Test fun theSameDisplayAgainChangesNothing() {
        assertEquals(Action.Nothing, running(standard, standard))
    }

    @Test fun samsungReplacesTheDisplayBetweenTwoWideCanvases() {
        // Wide -> 3D: another id, the same size, and no event that said the old one went.
        assertEquals(Action.Restart(Why.Replaced, RestartGuard.Cause.Replaced), running(wide, wide.copy(displayId = 3)))
    }

    @Test fun anotherDisplayInAnotherModeIsNotCounted() {
        assertEquals(Action.Restart(Why.Replaced, counted = null), running(standard, wide.copy(displayId = 3)))
    }

    @Test fun anotherDisplayCountsAsReplacedWhateverItsPlugAndSize() {
        // The plug counts for each id, so it can be equal or not by chance.
        assertEquals(Why.Replaced, (running(standard, standard.copy(displayId = 3, plug = 1)) as Action.Restart).why)
        assertEquals(Why.Replaced, (running(standard, wide.copy(displayId = 3, plug = 7)) as Action.Restart).why)
    }

    @Test fun aShortRePlugIntoTheSameModeIsCounted() {
        assertEquals(Action.Restart(Why.Replugged, RestartGuard.Cause.Replugged), running(standard, standard.copy(plug = 2)))
    }

    @Test fun aShortRePlugForACanvasOrRefreshChangeIsNotCounted() {
        // Android 17 with the Beast: each canvas or refresh change is such a re-plug.
        assertEquals(Action.Restart(Why.Replugged, counted = null), running(standard, wide.copy(plug = 2)))
        assertEquals(Action.Restart(Why.Replugged, counted = null), running(standard, standard.copy(plug = 2, hz = 60f)))
    }

    @Test fun aCanvasThatOnlyResizesTheDisplayRestartsToo() {
        assertEquals(Action.Restart(Why.Resized, counted = null), running(standard, wide))
        // The fallback of the wide canvases: only the height differs (#199).
        assertEquals(Action.Restart(Why.Resized, counted = null), running(wide, wide.copy(height = 1080)))
    }

    @Test fun anotherRefreshRateAloneDoesNotRestart() {
        assertEquals(Action.Nothing, running(standard, standard.copy(hz = 60f)))
    }

    // ---- The same mode ------------------------------------------------------------------------------

    @Test fun theSameModeAllowsForTheRateAPhoneReports() {
        assertTrue(standard.sameMode(standard.copy(displayId = 5, plug = 9, hz = 119.88f)))
        assertFalse(standard.sameMode(standard.copy(hz = 115f)))
        assertFalse(standard.sameMode(standard.copy(height = 1080)))
        assertFalse(standard.sameMode(standard.copy(width = 3840)))
    }
}
