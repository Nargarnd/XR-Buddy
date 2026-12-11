package dev.nargarnd.xrbuddy.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a shell service whose process died is bound again, and when it is left down. */
class RebindPolicyTest {
    private val policy = RebindPolicy(quickMs = 10_000, limit = 3)

    @Test fun aServiceThatDiesIsBoundAgain() {
        policy.binding(0)
        assertTrue(policy.died(60_000))
        assertEquals(0, policy.quickDeaths)
    }

    @Test fun aServiceThatKeepsDyingAtItsStartIsLeftDown() {
        policy.binding(0)
        assertTrue(policy.died(500))
        policy.binding(1_000)
        assertTrue(policy.died(1_500))
        policy.binding(2_000)
        assertFalse(policy.died(2_500))
        assertEquals(3, policy.quickDeaths)
        // A refresh by hand binds it once more; it dies at once again and stays down.
        policy.binding(60_000)
        assertFalse(policy.died(60_100))
    }

    @Test fun aServiceThatLivedForAWhileStartsTheCountAgain() {
        policy.binding(0)
        assertTrue(policy.died(500))
        policy.binding(1_000)
        assertTrue(policy.died(1_500))
        policy.binding(2_000)
        assertTrue(policy.died(2_000 + 10_000)) // lived the whole quick time: not a failure at the start
        assertEquals(0, policy.quickDeaths)
        policy.binding(13_000)
        assertTrue(policy.died(13_500))
        assertEquals(1, policy.quickDeaths)
    }

    @Test fun aDeathReportedTwiceCountsOnce() {
        policy.binding(0)
        assertTrue(policy.died(100))
        assertTrue(policy.died(100))
        assertTrue(policy.died(200))
        assertEquals(1, policy.quickDeaths)
    }

    @Test fun aServiceThatWasNeverBoundCountsForNothing() {
        assertTrue(policy.died(100))
        assertEquals(0, policy.quickDeaths)
    }
}
