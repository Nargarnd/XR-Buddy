package dev.nargarnd.xrbuddy.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Test

class ChoiceRowTest {
    // The five display modes, in px: one line wide, and broken at spaces ("3D Game" -> "Game").
    private val wide = listOf(90, 60, 42, 85, 58)
    private val narrow = listOf(90, 60, 42, 55, 58)
    private val gap = 4

    @Test fun `one row at the label widths when they fit`() {
        val (rows, base) = choiceRows(wide, narrow, 400, gap)
        assertEquals(listOf(listOf(0, 1, 2, 3, 4)), rows)
        assertEquals(wide, base)
    }

    @Test fun `one row with a label broken at its space when only that fits`() {
        // wide needs 335 + 16, narrow 305 + 16
        val (rows, base) = choiceRows(wide, narrow, 330, gap)
        assertEquals(listOf(listOf(0, 1, 2, 3, 4)), rows)
        assertEquals(narrow, base)
    }

    @Test fun `two rows, in order, when even the broken labels don't fit`() {
        val (rows, base) = choiceRows(wide, narrow, 240, gap)
        assertEquals(listOf(listOf(0, 1, 2), listOf(3, 4)), rows)
        assertEquals(wide, base)
    }

    @Test fun `a label wider than the row gets a row of its own`() {
        val (rows, _) = choiceRows(listOf(50, 300, 50), listOf(50, 300, 50), 200, gap)
        assertEquals(listOf(listOf(0), listOf(1), listOf(2)), rows)
    }
}
