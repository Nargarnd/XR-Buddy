package dev.nargarnd.xrbuddy.ui.theme

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TourCardPlaceTest {
    private val margin = 16
    private val gap = 10
    private val cardW = 340
    private val cardH = 120

    @Test fun `the card goes under a control near the top`() {
        val at = tourCardPlace(Rect(300f, 20f, 344f, 64f), cardW, cardH, 400, 869, margin, gap)
        assertEquals(TourCardSide.Below, at.side)
        assertEquals(74, at.y)
    }

    @Test fun `the card goes over a control near the bottom`() {
        val at = tourCardPlace(Rect(20f, 760f, 380f, 860f), cardW, cardH, 400, 869, margin, gap)
        assertEquals(TourCardSide.Above, at.side)
        assertEquals(760 - gap - cardH, at.y)
    }

    @Test fun `the card goes beside a column as high as the screen, not over it`() {
        // The wide remotes' right column: Back, the main action and the list.
        val hole = Rect(757f, 8f, 859f, 390f)
        val at = tourCardPlace(hole, cardW, cardH, 869, 400, margin, gap)
        assertEquals(TourCardSide.Beside, at.side)
        assertTrue("the card ends before the column", at.x + cardW <= hole.left - gap)
        assertTrue("the card is inside the screen", at.y >= margin && at.y + cardH <= 400 - margin)
    }

    @Test fun `the card goes to the right of a high column on the left`() {
        val hole = Rect(10f, 8f, 110f, 390f)
        val at = tourCardPlace(hole, cardW, cardH, 869, 400, margin, gap)
        assertEquals(TourCardSide.Beside, at.side)
        assertEquals(120, at.x)
    }

    @Test fun `the card goes beside a control in the middle of a low screen`() {
        // The wide remotes' main button on a screen 360 high: no room under or over it.
        val hole = Rect(770f, 130f, 850f, 230f)
        val at = tourCardPlace(hole, cardW, cardH, 780, 360, margin, gap)
        assertEquals(TourCardSide.Beside, at.side)
        assertTrue(at.x + cardW <= hole.left - gap)
    }

    @Test fun `the card is in the middle for a control that fills the screen`() {
        val at = tourCardPlace(Rect(8f, 60f, 392f, 800f), cardW, cardH, 400, 869, margin, gap)
        assertEquals(TourCardSide.Middle, at.side)
        assertEquals((869 - cardH) / 2, at.y)
    }
}
