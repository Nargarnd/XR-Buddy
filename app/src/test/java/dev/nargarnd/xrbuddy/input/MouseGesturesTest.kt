package dev.nargarnd.xrbuddy.input

import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MouseGesturesTest {
    private val calls = ArrayList<String>()
    private val g = MouseGestures(object : MouseGestures.Out {
        override fun move(dx: Float, dy: Float) { calls += "move ${dx.toInt()},${dy.toInt()}" }
        override fun click(button: Int) { calls += "click $button" }
        override fun dragStart() { calls += "dragStart" }
        override fun dragEnd() { calls += "dragEnd" }
    })
    private val left = MotionEvent.BUTTON_PRIMARY
    private val right = MotionEvent.BUTTON_SECONDARY
    private val middle = MotionEvent.BUTTON_TERTIARY

    @Test fun `movement with no button moves the pointer`() {
        g.onEvent(0, 10f, -4f, 0)
        assertEquals(listOf("move 10,-4"), calls)
    }

    @Test fun `a left press and release that do not move are a click`() {
        g.onEvent(left, 0f, 0f, 0)
        g.onEvent(0, 0f, 0f, 80)
        assertEquals(listOf("click $left"), calls)
    }

    @Test fun `a small movement under the slop stays a click, and the pointer then moves by it`() {
        g.onEvent(left, 0f, 0f, 0)
        g.onEvent(left, 2f, 1f, 20)
        g.onEvent(0, 0f, 0f, 60)
        assertEquals(listOf("click $left", "move 2,1"), calls)
    }

    @Test fun `a left press that moves past the slop is a drag that starts where the button went down`() {
        g.onEvent(left, 0f, 0f, 0)
        g.onEvent(left, 4f, 0f, 10)
        g.onEvent(left, 4f, 0f, 20)
        g.onEvent(left, 10f, 0f, 30)
        g.onEvent(0, 0f, 0f, 40)
        assertEquals(listOf("dragStart", "move 8,0", "move 10,0", "dragEnd"), calls)
    }

    @Test fun `a left press held still is a drag after the hold time`() {
        g.onEvent(left, 0f, 0f, 1000)
        assertFalse(g.tick(1000 + MouseGestures.HOLD_MS - 1))
        assertTrue(g.pending)
        assertTrue(g.tick(1000 + MouseGestures.HOLD_MS))
        assertFalse(g.pending)
        g.onEvent(0, 0f, 0f, 2000)
        assertEquals(listOf("dragStart", "dragEnd"), calls)
    }

    @Test fun `the right and middle buttons click when they come up, as secondary and tertiary`() {
        g.onEvent(right, 0f, 0f, 0)
        assertTrue(calls.isEmpty())
        g.onEvent(0, 0f, 0f, 50)
        g.onEvent(middle, 0f, 0f, 100)
        g.onEvent(0, 0f, 0f, 150)
        assertEquals(listOf("click $right", "click $middle"), calls)
    }

    @Test fun `the same button state twice changes nothing`() {
        g.onEvent(right, 0f, 0f, 0)
        g.onEvent(right, 0f, 0f, 10)
        g.onEvent(0, 0f, 0f, 20)
        g.onEvent(0, 0f, 0f, 30)
        assertEquals(listOf("click $right"), calls)
    }

    @Test fun `the side buttons do nothing here, they come as keys`() {
        g.onEvent(MotionEvent.BUTTON_BACK, 0f, 0f, 0)
        g.onEvent(0, 0f, 0f, 10)
        assertTrue(calls.isEmpty())
    }

    @Test fun `reset ends a drag and forgets the held buttons`() {
        g.onEvent(left, 20f, 0f, 0)
        g.reset()
        g.onEvent(0, 0f, 0f, 10) // the release after the reset is not a click
        assertEquals(listOf("dragStart", "move 20,0", "dragEnd"), calls)
    }

    @Test fun `reset of a pending press sends nothing`() {
        g.onEvent(left, 0f, 0f, 0)
        g.reset()
        assertFalse(g.tick(10_000))
        assertTrue(calls.isEmpty())
    }
}
