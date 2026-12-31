package dev.nargarnd.xrbuddy.glasses

import org.junit.Assert.assertEquals
import org.junit.Test

/** Commands that waited for the glasses run soon or not at all (#254). */
class WaitingCommandsTest {
    private var now = 1_000L
    private val log = mutableListOf<String>()
    private val waiting = WaitingCommands(maxAgeMs = 10_000) { now }
    private fun add(name: String) = waiting.add({ log += "$name dropped" }) { log += name }
    private fun connect() = waiting.take().forEach { it() }

    @Test fun `what waits runs once, in the order asked`() {
        add("mode"); add("recenter")
        connect(); connect()
        assertEquals(listOf("mode", "recenter"), log)
    }

    @Test fun `a command from much earlier is dropped, a new one runs`() {
        add("brightness")
        now += 10_001
        add("mode")
        assertEquals(1, waiting.dropOld())
        connect()
        assertEquals(listOf("brightness dropped", "mode"), log)
    }

    @Test fun `a try again within the time keeps the commands`() {
        add("mode")
        now += 10_000
        assertEquals(0, waiting.dropOld())
        connect()
        assertEquals(listOf("mode"), log)
    }

    @Test fun `after an unplug or a refusal nothing is left`() {
        add("a"); add("b")
        assertEquals(2, waiting.clear())
        connect()
        assertEquals(listOf("a dropped", "b dropped"), log)
    }
}
