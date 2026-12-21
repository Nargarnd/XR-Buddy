package dev.nargarnd.xrbuddy.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The columns of XR Space's app picker for its window's sizes (#150). The grid is the window less 2 x 32 dp. */
class PickerColumnsTest {
    // A window is 1600 x 900 px, or 900 x 1600 rotated; its density is the Text size setting, 160 to 280 dpi.
    private fun grid(px: Int, dpi: Int) = px * 160f / dpi - 64f
    private fun tile(widthDp: Float) = (widthDp - 12f * (pickerColumns(widthDp) - 1)) / pickerColumns(widthDp)

    @Test fun `the default Text size gives tiles of the minimum width or more`() {
        assertEquals(9, pickerColumns(grid(1600, 200)))
        assertTrue(tile(grid(1600, 200)) >= PICKER_TILE_DP)
    }

    @Test fun `every Text size and both turns keep tiles at the minimum width`() {
        for (px in listOf(1600, 900)) for (dpi in listOf(160, 200, 240, 280)) {
            val w = grid(px, dpi)
            assertTrue("$px px at $dpi dpi: ${tile(w)} dp", tile(w) >= PICKER_TILE_DP)
        }
    }

    @Test fun `a very narrow window still has two columns`() = assertEquals(2, pickerColumns(100f))
}
