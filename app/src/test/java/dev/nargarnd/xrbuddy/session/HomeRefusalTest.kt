package dev.nargarnd.xrbuddy.session

import dev.nargarnd.xrbuddy.session.HomeRefusal.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeRefusalTest {
    private val build = "samsung/b6qxeea/b6q:16/BP2A.250605.031.A3/F741BXXS4BYJ1:user/release-keys"

    /** A session with apps on glasses display 2, or on work display 7 (glasses display 2). */
    private fun verdict(
        asked: Int,
        landed: Int,
        work: Int? = 2,
        hostApps: Boolean = true,
        askedValid: Boolean = true,
        sameSession: Boolean = true,
        session: Int? = 2,
    ) = HomeRefusal.verdict(asked, landed, session, work, askedValid, sameSession, hostApps)

    @Test fun `a record reads back, damaged ones are dropped`() {
        val r = HomeRefusal(build, landed = 0)
        assertEquals(r, HomeRefusal.decode(r.encode()))
        assertEquals(HomeRefusal(build, HomeRefusal.NOWHERE), HomeRefusal.decode(HomeRefusal(build, HomeRefusal.NOWHERE).encode()))
        assertNull(HomeRefusal.decode(null))
        assertNull(HomeRefusal.decode(""))
        assertNull(HomeRefusal.decode("|0"))
        assertNull(HomeRefusal.decode("$build|phone"))
        assertNull(HomeRefusal.decode("$build|0|extra"))
    }

    @Test fun `a record holds only for the Android build it was made on`() {
        val r = HomeRefusal(build, landed = 0)
        assertTrue(r.appliesTo(build))
        assertFalse(r.appliesTo("$build.1"))
    }

    @Test fun `where it opened, in words`() {
        assertEquals("the phone's display", HomeRefusal.where(0))
        assertEquals("nowhere", HomeRefusal.where(HomeRefusal.NOWHERE))
        assertEquals("display 4", HomeRefusal.where(4))
    }

    @Test fun `home where it was asked for is fine`() {
        assertEquals(Verdict.Fine, verdict(asked = 2, landed = 2))
        assertEquals(Verdict.Fine, verdict(asked = 7, landed = 7, work = 7, hostApps = false))
    }

    @Test fun `home on the phone from a session on the glasses display falls back to the work display`() {
        assertEquals(Verdict.FallBack, verdict(asked = 2, landed = 0))
        assertEquals(Verdict.FallBack, verdict(asked = 2, landed = HomeRefusal.NOWHERE))
        // A cover screen, or any other display, is not the glasses display either.
        assertEquals(Verdict.FallBack, verdict(asked = 2, landed = 1))
    }

    @Test fun `home that leaves the work display too stops the session, no loop`() {
        assertEquals(Verdict.GiveUp, verdict(asked = 7, landed = 0, work = 7, hostApps = false))
        assertEquals(Verdict.GiveUp, verdict(asked = 7, landed = HomeRefusal.NOWHERE, work = 7, hostApps = false))
    }

    @Test fun `a launch that is not the running session's is left alone`() {
        // No session (it stopped meanwhile).
        assertEquals(Verdict.Ignore, verdict(asked = 2, landed = 0, work = null, session = null))
        // The display went away: tasks move to the phone after an unplug.
        assertEquals(Verdict.Ignore, verdict(asked = 2, landed = 0, askedValid = false))
        // A re-plug, or a session restart, since the report: HyperOS gives the display back its id.
        assertEquals(Verdict.Ignore, verdict(asked = 2, landed = 0, sameSession = false))
        assertEquals(Verdict.Ignore, verdict(asked = 7, landed = 0, work = 7, hostApps = false, sameSession = false))
        // An older launch, for a display the session no longer uses.
        assertEquals(Verdict.Ignore, verdict(asked = 5, landed = 0))
        // Asked for nothing known (an intent without the display).
        assertEquals(Verdict.Ignore, verdict(asked = HomeRefusal.NOWHERE, landed = 0))
    }
}
