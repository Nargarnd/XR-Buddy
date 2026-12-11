package dev.nargarnd.xrbuddy.session

import dev.nargarnd.xrbuddy.session.ShellReady.Action
import dev.nargarnd.xrbuddy.session.ShellReady.Before
import dev.nargarnd.xrbuddy.session.ShellReady.Session
import org.junit.Assert.assertEquals
import org.junit.Test

/** What the session does when the shell service becomes ready, first or again. */
class ShellReadyTest {
    private fun act(before: Before, session: Session, same: Boolean = false, on: Boolean = false) =
        ShellReady.action(before, sameService = same, sessionOnIt = on, session = session)

    @Test fun shizukuComingUpStartsAWaitingSession() {
        assertEquals(Action.AutoStart, act(Before.Start, Session.Idle))
        assertEquals(Action.AutoStart, act(Before.NoShizuku, Session.Idle))
        assertEquals(Action.AutoStart, act(Before.NoShizuku, Session.Error))
    }

    @Test fun aSessionOnADeadServiceRestarts() {
        assertEquals(Action.Restart, act(Before.Ready, Session.Active))
        // Shizuku itself went away and came back: the old service went with it.
        assertEquals(Action.Restart, act(Before.NoShizuku, Session.Active))
        assertEquals(Action.Restart, act(Before.Failed, Session.Active))
    }

    @Test fun aSessionAlreadyOnThisServiceStays() {
        assertEquals(Action.Nothing, act(Before.Start, Session.Active, on = true))
        assertEquals(Action.Nothing, act(Before.NoShizuku, Session.Active, on = true))
    }

    @Test fun theSameServiceReportedAgainDoesNothing() {
        for (s in Session.entries) assertEquals(Action.Nothing, act(Before.Ready, s, same = true))
    }

    @Test fun aStoppedSessionStaysStoppedWhenTheServiceIsBoundAgain() {
        assertEquals(Action.Nothing, act(Before.Ready, Session.Idle))
        // The service kept dying, then the user opened the app: Stop still holds.
        assertEquals(Action.Nothing, act(Before.Failed, Session.Idle))
    }

    @Test fun aFailedSessionStartsAgainOnANewService() {
        assertEquals(Action.AutoStart, act(Before.Ready, Session.Error))
        assertEquals(Action.AutoStart, act(Before.Failed, Session.Error))
    }

    @Test fun aStartOrStopUnderWayIsLeftAlone() {
        for (b in Before.entries) assertEquals(Action.Nothing, act(b, Session.Other))
    }
}
