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

    /** A read that begins and ends at [now]. */
    private fun done(now: Long, silent: Set<GlassesValue>, answered: Set<GlassesValue>) = plan.done(now, plan.isSecond(now), silent, answered)

    @Test fun `a read waits for the display mode to settle`() {
        assertEquals(1_000, plan.due(1_000, settled = 0))
        assertEquals(4_000, plan.due(1_000, settled = 4_000))
        assertEquals(5_000, plan.due(5_000, settled = 4_000))
    }

    @Test fun `a read with no reply is followed by one that asks for everything, and nothing brings it forward`() {
        assertTrue(done(1_000, silent = setOf(Volume), answered = setOf(Brightness)))
        assertEquals("a change meanwhile", 4_000, plan.due(1_500, settled = 0))
        assertFalse(plan.isSecond(1_500))
        assertTrue(plan.isSecond(4_000))
    }

    @Test fun `after the second read there is no third`() {
        done(1_000, setOf(Volume), emptySet())
        assertFalse(done(4_000, setOf(Volume, Film), emptySet()))
        assertEquals(4_100, plan.due(4_100, 0))
        assertTrue("glasses that answered nothing are only busy", plan.last.isEmpty())
    }

    @Test fun `a value with no reply twice, where others had one, is asked last and causes no more second reads`() {
        done(1_000, setOf(Film), setOf(Brightness))
        done(4_000, setOf(Film), setOf(Brightness, Volume))
        assertEquals(setOf(Film), plan.last)
        assertFalse(done(5_000, setOf(Film), setOf(Brightness, Volume)))
        plan.opened(1)
        assertEquals("the same glasses again", setOf(Film), plan.last)
        plan.opened(2)
        assertTrue("another model", plan.last.isEmpty())
    }

    @Test fun `a value lost only in the second read, or answered again, is not one the glasses never give`() {
        done(1_000, setOf(Film), setOf(Brightness))
        done(4_000, setOf(Volume), setOf(Brightness, Film))
        assertTrue(plan.last.isEmpty())
        done(5_000, setOf(Film), setOf(Brightness)); done(8_000, setOf(Film), setOf(Brightness))
        done(9_000, emptySet(), setOf(Brightness, Film))
        assertTrue(plan.last.isEmpty())
    }

    @Test fun `another read before the second one is due does not use it up`() {
        done(1_000, setOf(Volume), emptySet())
        assertTrue(done(2_000, setOf(Volume), emptySet()))
        assertEquals(5_000, plan.due(2_000, 0))
    }

    @Test fun `a read that begins before the second one is due and ends after it is not the second one`() {
        done(1_000, setOf(Film), setOf(Brightness))
        val second = plan.isSecond(3_500)
        assertTrue(plan.done(4_500, second, setOf(Film), setOf(Brightness)))
        assertTrue(plan.last.isEmpty())
        assertEquals(7_500, plan.due(4_500, 0))
    }
}
