package dev.nargarnd.xrbuddy.glasses

import dev.nargarnd.xrbuddy.glasses.GlassesValue.Brightness
import dev.nargarnd.xrbuddy.glasses.GlassesValue.Film
import dev.nargarnd.xrbuddy.glasses.GlassesValue.Volume
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the glasses' values are read, and what a request with no reply leads to (#253). */
class ReadPlanTest {
    private val plan = ReadPlan(retryMs = 3_000).apply { opened(1) }

    @Test fun `a read waits for the display mode to settle`() {
        assertEquals(1_000, plan.due(1_000, settled = 0))
        assertEquals(4_000, plan.due(1_000, settled = 4_000))
        assertEquals(5_000, plan.due(5_000, settled = 4_000))
    }

    @Test fun `a read with no reply is followed by one that asks for everything, and nothing brings it forward`() {
        assertTrue(plan.done(1_000, silent = setOf(Volume), answered = setOf(Brightness)))
        assertEquals("a change meanwhile", 4_000, plan.due(1_500, settled = 0))
        assertFalse(plan.isSecond(1_500))
        assertTrue(plan.isSecond(4_000))
    }

    @Test fun `after the second read there is no third`() {
        plan.done(1_000, setOf(Volume), emptySet())
        assertFalse(plan.done(4_000, setOf(Volume, Film), emptySet()))
        assertEquals(4_100, plan.due(4_100, 0))
        assertTrue("glasses that answered nothing are only busy", plan.last.isEmpty())
    }

    @Test fun `a value with no reply twice, where others had one, is asked last and causes no more second reads`() {
        plan.done(1_000, setOf(Film), setOf(Brightness))
        plan.done(4_000, setOf(Film), setOf(Brightness, Volume))
        assertEquals(setOf(Film), plan.last)
        assertFalse(plan.done(5_000, setOf(Film), setOf(Brightness, Volume)))
        plan.opened(1)
        assertEquals("the same glasses again", setOf(Film), plan.last)
        plan.opened(2)
        assertTrue("another model", plan.last.isEmpty())
    }

    @Test fun `a value lost only in the second read, or answered again, is not one the glasses never give`() {
        plan.done(1_000, setOf(Film), setOf(Brightness))
        plan.done(4_000, setOf(Volume), setOf(Brightness, Film))
        assertTrue(plan.last.isEmpty())
        plan.done(5_000, setOf(Film), setOf(Brightness)); plan.done(8_000, setOf(Film), setOf(Brightness))
        plan.done(9_000, emptySet(), setOf(Brightness, Film))
        assertTrue(plan.last.isEmpty())
    }

    @Test fun `another read before the second one is due does not use it up`() {
        plan.done(1_000, setOf(Volume), emptySet())
        assertTrue(plan.done(2_000, setOf(Volume), emptySet()))
        assertEquals(5_000, plan.due(2_000, 0))
    }
}
