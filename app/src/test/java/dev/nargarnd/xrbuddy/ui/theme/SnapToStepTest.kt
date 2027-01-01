package dev.nargarnd.xrbuddy.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Test

class SnapToStepTest {
    @Test fun `an unread tint accepts the first tap on clear without resending a known value`() {
        assertEquals(0f, sliderRelease(null, 0f, unread = true))
        assertEquals(null, sliderRelease(null, 0f, unread = false))
        assertEquals(2f, sliderRelease(2f, 0f, unread = true))
        assertEquals(1f, sliderRelease(1f, 2f, unread = false))
    }

    @Test fun `TalkBack can reach all three tint levels`() {
        assertEquals(0f, snapToStep(0.1f, 0f..2f, 1), 1e-4f)
        assertEquals(1f, snapToStep(0.9f, 0f..2f, 1), 1e-4f)
        assertEquals(2f, snapToStep(1.9f, 0f..2f, 1), 1e-4f)
    }

    @Test fun `a value from TalkBack lands on the nearest step of the slider`() {
        // Brightness: 0..8 with 7 steps between, so whole numbers.
        assertEquals(5f, snapToStep(5.4f, 0f..8f, 7), 1e-4f)
        assertEquals(6f, snapToStep(5.6f, 0f..8f, 7), 1e-4f)
        // Screen distance: 1..9 with 7 steps.
        assertEquals(4f, snapToStep(3.7f, 1f..9f, 7), 1e-4f)
    }

    @Test fun `TalkBack's swipe, the value plus one step, moves to the next step`() {
        // Compose's scroll forward sets the progress to the value plus (max - min) / (steps + 1).
        assertEquals(6f, snapToStep(5f + 8f / 8, 0f..8f, 7), 1e-4f)
        // A speed slider, 0.5..2 in 14 steps of about 0.1.
        val step = 1.5f / 15
        assertEquals(1.1f, snapToStep(1.0f + step, 0.5f..2f, 14), 1e-4f)
        assertEquals(0.9f, snapToStep(1.0f - step, 0.5f..2f, 14), 1e-4f)
    }

    @Test fun `a value past an end stays at that end, and a slider with no steps keeps the value`() {
        assertEquals(8f, snapToStep(9.5f, 0f..8f, 7), 1e-4f)
        assertEquals(0f, snapToStep(-1f, 0f..8f, 7), 1e-4f)
        assertEquals(0.37f, snapToStep(0.37f, 0f..1f, 0), 1e-4f)
    }
}
