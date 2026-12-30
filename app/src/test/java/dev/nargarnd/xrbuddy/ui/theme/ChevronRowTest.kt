package dev.nargarnd.xrbuddy.ui.theme

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChevronRowTest {
    // The row less its chevron: 300 px, with 16 px between the title and the hint.
    private fun stacks(title: Int, trailing: Int?) = chevronRowStacks(300, 16, title, trailing)

    @Test fun `on one line while both fit whole`() {
        assertFalse(stacks(80, 120))
        assertFalse(stacks(184, 100))
    }

    @Test fun `the hint goes under the title when one of them would be cut`() {
        assertTrue(stacks(185, 100))
        assertTrue(stacks(80, 400))
        assertTrue(stacks(500, 60))
    }

    @Test fun `a title with no hint never stacks`() = assertFalse(stacks(900, null))
}
