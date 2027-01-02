package dev.nargarnd.xrbuddy.glasses

import dev.nargarnd.xrbuddy.glasses.XrealProtocol.Reply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OneSBrightnessMonitorTest {
    /** One scheduled read at most, on the same serial queue as connection and button changes. */
    private class Worker {
        var pending: Runnable? = null
        var delay: Long? = null
        var reads = 0
        var count = 14
        var level = 9
        var healthy = true
        var state = OneSBrightness()
        val monitor = OneSBrightnessMonitor(
            post = { task, after ->
                assertNull("overlapping reads", pending)
                pending = task
                delay = after
            },
            cancel = { task ->
                assertTrue(pending === task)
                pending = null
                delay = null
            },
            read = {
                assertNull(pending)
                reads++
                state = state.exchange(null, { id ->
                    if (!healthy) Reply.None else when (id) {
                        0x271A -> Reply.Number(count)
                        0x271B -> if (level == 0) Reply.Ok else Reply.Number(level)
                        else -> error("unexpected query")
                    }
                }) { error("automatic sync must never write") }
                healthy
            },
        )

        fun tick() {
            val task = checkNotNull(pending)
            pending = null
            delay = null
            task.run()
        }
    }

    @Test fun homeAndSheetShareOneReadAndPauseStopsIt() {
        val w = Worker()
        val home = Any()
        val sheet = Any()
        w.monitor.linkReady(true)
        assertNull(w.pending)
        w.monitor.attach(home)
        w.monitor.attach(sheet)
        assertEquals(0L, w.delay)
        w.tick()
        assertEquals(1, w.reads)
        w.monitor.detach(sheet)
        w.monitor.detach(sheet)
        assertTrue(w.monitor.observed)
        assertEquals(300L, w.delay)
        val stale = checkNotNull(w.pending)
        w.monitor.detach(home)
        assertFalse(w.monitor.observed)
        w.monitor.onKey()
        stale.run()
        assertNull(w.pending)
        assertEquals(1, w.reads)
        w.monitor.attach(home)
        assertEquals(0L, w.delay)
    }

    @Test fun buttonBurstsWakeOneReadAndModeChangesNeedNoButtonEvent() {
        val w = Worker()
        w.monitor.attach(Any())
        assertNull(w.pending)
        w.monitor.linkReady(true)
        w.tick()
        assertEquals(13, w.state.maxIndex)
        w.level = 11
        repeat(40) { w.monitor.onKey() }
        assertEquals(40L, w.delay)
        w.tick()
        assertEquals(2, w.reads)
        assertEquals(11, w.state.level)
        w.count = 10
        w.level = 5
        assertEquals(300L, w.delay)
        w.tick()
        assertEquals(9, w.state.maxIndex)
        assertEquals(5, w.state.level)
        w.count = 14
        w.level = 0
        w.tick()
        assertEquals(13, w.state.maxIndex)
        assertEquals(0, w.state.level)
        assertTrue(w.state.confirmed)
    }

    @Test fun disconnectedButtonsDoNotQueueAndReconnectionReadsImmediately() {
        val w = Worker()
        w.monitor.attach(Any())
        w.monitor.linkReady(true)
        w.tick()
        w.monitor.linkReady(false)
        repeat(50) { w.monitor.onKey() }
        assertNull(w.pending)
        w.level = 4
        w.monitor.linkReady(true)
        assertEquals(0L, w.delay)
        w.tick()
        assertEquals(4, w.state.level)
        assertEquals(2, w.reads)
    }

    @Test fun slowOrMissingRepliesBackOffThenReturnToNormal() {
        val w = Worker()
        w.monitor.linkReady(true)
        w.monitor.attach(Any())
        w.healthy = false
        for (after in listOf(600L, 1200L, 2400L, 2400L)) {
            w.tick()
            w.monitor.onKey()
            assertEquals(after, w.delay)
            assertFalse(w.state.confirmed)
        }
        w.healthy = true
        w.tick()
        assertEquals(300L, w.delay)
        assertTrue(w.state.confirmed)
    }
}
