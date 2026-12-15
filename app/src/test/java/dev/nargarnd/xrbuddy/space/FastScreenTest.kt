package dev.nargarnd.xrbuddy.space

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FastScreenTest {
    private val tab = listOf(
        FastScreen.Mode(1, 1600, 2560, 120f), FastScreen.Mode(2, 1600, 2560, 96f),
        FastScreen.Mode(3, 1600, 2560, 60f), FastScreen.Mode(4, 1600, 2560, 48f),
    )

    @Test fun `the Tab S8 at 60 Hz asks for its 120 Hz mode`() = assertEquals(1, FastScreen.fastest(tab, 3))

    @Test fun `a mode of another size is never picked`() {
        val modes = listOf(FastScreen.Mode(1, 1080, 2400, 60f), FastScreen.Mode(2, 1440, 3200, 120f), FastScreen.Mode(3, 1080, 2400, 90f))
        assertEquals(3, FastScreen.fastest(modes, 1))
    }

    @Test fun `one mode only asks for nothing`() = assertNull(FastScreen.fastest(listOf(FastScreen.Mode(1, 1080, 2400, 60f)), 1))
}
