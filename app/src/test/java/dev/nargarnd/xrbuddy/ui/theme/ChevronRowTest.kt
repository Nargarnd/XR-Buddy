package dev.nargarnd.xrbuddy.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Test

class ChevronRowTest {
    // The row less its chevron: 300 px, with 16 px between the title and the hint.
    private fun widths(title: Int, trailing: Int?) = chevronRowWidths(300, 16, title, trailing)

    @Test fun `both show whole when they fit`() = assertEquals(80 to 120, widths(80, 120))

    @Test fun `a long hint shrinks first, and the title stays whole`() = assertEquals(80 to 204, widths(80, 400))

    @Test fun `a title and a hint that are both long, the title keeps 60 percent`() = assertEquals(180 to 104, widths(500, 400))

    @Test fun `a long title next to a short status keeps the status whole`() = assertEquals(224 to 60, widths(500, 60))

    @Test fun `with no hint the title takes the whole row`() {
        assertEquals(120 to 0, widths(120, null))
        assertEquals(300 to 0, widths(900, null))
    }

    @Test fun `a row with no room gives nothing, never a negative width`() =
        assertEquals(0 to 0, chevronRowWidths(0, 16, 100, 50))
}
