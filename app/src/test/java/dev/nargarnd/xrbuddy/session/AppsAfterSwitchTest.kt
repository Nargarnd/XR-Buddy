package dev.nargarnd.xrbuddy.session

import dev.nargarnd.xrbuddy.glasses.Canvas
import dev.nargarnd.xrbuddy.session.AppsAfterSwitch.AtLaunch
import dev.nargarnd.xrbuddy.session.AppsAfterSwitch.AtStart
import org.junit.Assert.assertEquals
import org.junit.Test

/** When the apps that were open before a mode switch open again (#266). */
class AppsAfterSwitchTest {
    private fun atStart(switching: Boolean = true, asked: Canvas? = null, width: Int = 1920, draws: Boolean = false, wants: Boolean = false) =
        AppsAfterSwitch.atStart(switching, asked, width, draws, wants)

    @Test fun aSwitchThatNeverRestartedTheSessionIsForgotten() {
        assertEquals(AtStart.Forget, atStart(switching = false))
        // Also in a session that is not in the mode asked for.
        assertEquals(AtStart.Forget, atStart(switching = false, asked = Canvas.UltraWide))
        assertEquals(AtStart.Forget, atStart(switching = false, wants = true))
    }

    @Test fun theAppsOpenInTheModeAskedFor() {
        assertEquals(AtStart.Reopen, atStart(draws = true, wants = true))
        assertEquals(AtStart.Reopen, atStart(draws = false, wants = false))
    }

    @Test fun aSessionThatStartsInTheMiddleOfTheSwitchLeavesThem() {
        assertEquals(AtStart.Wait, atStart(draws = false, wants = true))
        assertEquals(AtStart.Wait, atStart(draws = true, wants = false))
    }

    @Test fun aStandardOrWideSwitchWaitsForItsCanvas() {
        assertEquals(AtStart.Wait, atStart(asked = Canvas.UltraWide, width = 1920))
        assertEquals(AtStart.Reopen, atStart(asked = Canvas.UltraWide, width = 3840))
        assertEquals(AtStart.Wait, atStart(asked = Canvas.Standard, width = 3840))
        assertEquals(AtStart.Reopen, atStart(asked = Canvas.Standard, width = 1920))
    }

    @Test fun theRightCanvasIsNotEnoughInTheWrongMode() {
        assertEquals(AtStart.Wait, atStart(asked = Canvas.Standard, width = 1920, draws = false, wants = true))
    }

    @Test fun theLaunchFollowsTheSession() {
        assertEquals(AtLaunch.Launch, AppsAfterSwitch.atLaunch(sessionThere = true, newer = false))
        // Apps remembered meanwhile are for the next switch; these still belong here.
        assertEquals(AtLaunch.Launch, AppsAfterSwitch.atLaunch(sessionThere = true, newer = true))
        assertEquals(AtLaunch.LeaveToNext, AppsAfterSwitch.atLaunch(sessionThere = false, newer = false))
        assertEquals(AtLaunch.Drop, AppsAfterSwitch.atLaunch(sessionThere = false, newer = true))
    }
}
