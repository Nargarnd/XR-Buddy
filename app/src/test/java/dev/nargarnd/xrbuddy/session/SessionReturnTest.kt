package dev.nargarnd.xrbuddy.session

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whether a session comes back with the glasses' display after a re-plug (#215). */
class SessionReturnTest {
    private fun waits(was: Boolean = false, running: Boolean = true, user: Boolean = false, there: Boolean = true) =
        SessionReturn.waits(was, running, userRequested = user, glassesThere = there)

    @Test fun aModeSwitchBringsTheSessionBackWithAutoStartOff() {
        assertTrue(SessionReturn.starts(autoStart = false, waits = waits()))
    }

    @Test fun stopAndUnplugEndIt() {
        assertFalse(waits(user = true))
        assertFalse(waits(was = true, running = false, user = true))
        assertFalse(waits(there = false))
    }

    @Test fun aStartThatFailedDuringTheSwitchKeepsTheWait() {
        assertTrue(waits(was = true, running = false))
        assertFalse(waits(was = false, running = false))
    }

    @Test fun glassesPluggedInFollowTheSetting() {
        assertFalse(SessionReturn.starts(autoStart = false, waits = false))
        assertTrue(SessionReturn.starts(autoStart = true, waits = false))
    }
}
