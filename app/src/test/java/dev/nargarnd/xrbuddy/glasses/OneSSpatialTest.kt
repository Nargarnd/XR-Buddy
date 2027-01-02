package dev.nargarnd.xrbuddy.glasses

import dev.nargarnd.xrbuddy.glasses.XrealProtocol.Reply
import dev.nargarnd.xrbuddy.text.UiText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OneSSpatialTest {
    private val anchor = OneSChange.Mode(OneSMode.Anchor)
    private val follow = OneSChange.Mode(OneSMode.Follow)
    private val enable = OneSChange.Stabilizer(true)
    private val disable = OneSChange.Stabilizer(false)
    private val noWrite: (Int, Int) -> Boolean = { id, value -> error("Unexpected SET $id = $value") }

    /** Check the wire IDs independently. A GET sent to a setter can change the glasses. */
    private fun read(mode: Reply, stabilization: Reply? = null): OneSSpatial {
        val queries = mutableListOf<Int>()
        val state = OneSSpatial.read { id ->
            queries += id
            when (id) {
                0x28B5 -> mode
                0x28A6 -> checkNotNull(stabilization)
                else -> error("Unexpected GET $id")
            }
        }
        assertEquals(if (stabilization == null) listOf(0x28B5) else listOf(0x28B5, 0x28A6), queries)
        return state
    }

    @Test fun anchorRequiresFollowBeforeHostTracking() {
        for (reply in listOf(Reply.Ok, Reply.Number(0))) {
            assertEquals(UiText(R.string.xreal_tracking_follow), OneSSpatial.trackingUnavailable(OneSSpatial.modeOf(reply)))
        }
        assertNull(OneSSpatial.trackingUnavailable(OneSMode.Follow))
        assertNull(OneSSpatial.trackingUnavailable(OneSSpatial.modeOf(Reply.None)))
    }

    @Test fun anchorAndSideViewDoNotQueryTheFollowSetting() {
        for (reply in listOf(Reply.Ok, Reply.Number(0))) {
            val state = read(reply)
            assertEquals(OneSSpatial(OneSMode.Anchor), state)
            assertTrue(state.complete)
        }
        val side = read(Reply.Number(2))
        assertEquals(OneSSpatial(OneSMode.SideView), side)
        assertTrue(side.complete)
    }

    @Test fun followDistinguishesAnOmittedZeroFromAMissingReply() {
        for (off in listOf(Reply.Ok, Reply.Number(0))) {
            val state = read(Reply.Number(1), off)
            assertEquals(OneSSpatial(OneSMode.Follow, false), state)
            assertTrue(state.complete)
        }
        val on = read(Reply.Number(1), Reply.Number(1))
        assertEquals(OneSSpatial(OneSMode.Follow, true), on)
        assertTrue(on.complete)
    }

    @Test fun invalidRepliesNeverSelectAnchorOrDisableStabilization() {
        val bad = listOf(Reply.None, Reply.Refused(3), Reply.Odd(2), Reply.Text("x"), Reply.Number(-1), Reply.Number(3))
        for (reply in bad) {
            val unknown = read(reply)
            assertEquals(OneSSpatial(), unknown)
            assertFalse(unknown.complete)
            assertFalse(anchor.send(unknown, noWrite))
            assertFalse(follow.send(unknown, noWrite))
        }
        for (reply in bad + Reply.Number(2)) {
            val partial = read(Reply.Number(1), reply)
            assertEquals(OneSSpatial(OneSMode.Follow), partial)
            assertFalse(partial.complete)
            assertFalse(disable.matches(partial))
            assertFalse(enable.send(partial, noWrite))
            assertFalse(disable.send(partial, noWrite))
        }
    }

    @Test fun modeAndStabilizerUseDistinctSetterIdsAndOnlyBinaryValues() {
        val sent = mutableListOf<Pair<Int, Int>>()
        val set: (Int, Int) -> Boolean = { id, value -> sent.add(id to value) }
        assertTrue(follow.send(OneSSpatial(OneSMode.Anchor), set))
        assertTrue(enable.send(OneSSpatial(OneSMode.Follow, false), set))
        assertTrue(disable.send(OneSSpatial(OneSMode.Follow, true), set))
        assertTrue(anchor.send(OneSSpatial(OneSMode.Follow, false), set))
        assertEquals(listOf(0x282C to 1, 0x28A7 to 1, 0x28A7 to 0, 0x282C to 0), sent)
    }

    @Test fun matchingSettingsAreSuccessfulWithoutAnySetter() {
        assertTrue(anchor.send(OneSSpatial(OneSMode.Anchor), noWrite))
        assertTrue(follow.send(OneSSpatial(OneSMode.Follow, true), noWrite))
        assertTrue(enable.send(OneSSpatial(OneSMode.Follow, true), noWrite))
        assertTrue(disable.send(OneSSpatial(OneSMode.Follow, false), noWrite))
    }

    @Test fun aStaleFollowSwitchCannotPullTheGlassesOutOfAnotherMode() {
        val side = OneSChange.Mode(OneSMode.SideView)
        assertFalse(side.send(OneSSpatial(OneSMode.Follow, true), noWrite))
        for (mode in listOf(OneSMode.Anchor, OneSMode.SideView, null)) {
            val current = OneSSpatial(mode, stabilized = true)
            assertFalse(enable.matches(current))
            assertFalse(enable.send(current, noWrite))
            assertFalse(disable.send(current, noWrite))
        }
    }

    @Test fun trackingAndPendingCommandsBlockBothKindsOfWrite() {
        val before = OneSSpatial(OneSMode.Follow, false)
        for (busy in listOf(before.copy(tracking = true), before.copy(pending = true))) {
            assertFalse(anchor.send(busy, noWrite))
            assertFalse(enable.send(busy, noWrite))
        }
    }

    @Test fun aSuccessfulSendStillNeedsAMatchingReadback() {
        val before = read(Reply.Number(1), Reply.Ok)
        assertFalse(enable.send(before) { _, _ -> false })
        assertFalse(anchor.send(before) { _, _ -> false })
        assertTrue(enable.send(before) { _, _ -> true })
        assertFalse(enable.matches(read(Reply.Number(1), Reply.Ok)))
        assertTrue(enable.matches(read(Reply.Number(1), Reply.Number(1))))
        assertTrue(anchor.send(before) { _, _ -> true })
        assertFalse(anchor.matches(read(Reply.Number(1), Reply.Ok)))
        assertTrue(anchor.matches(read(Reply.Ok)))
    }
}
