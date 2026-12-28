package dev.nargarnd.xrbuddy.glasses

import dev.nargarnd.xrbuddy.glasses.GlassesController.Shown
import dev.nargarnd.xrbuddy.glasses.WideTries.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The 3840-wide modes on a phone that does not show them all (#199). */
class WideTriesTest {
    private val wide1200 = Viture.NATIVE_DISPLAY_ULTRAWIDE_3840_1200_60
    private val wide1080 = Viture.NATIVE_DISPLAY_ULTRAWIDE_3840_1080_60
    private val none = { _: Int -> false }

    @Test fun `1200 lines first, then 1080, then nothing`() {
        val t = WideTries()
        assertEquals(wide1200, t.pick(Canvas.UltraWide, none))
        t.failed(wide1200)
        assertEquals(wide1080, t.pick(Canvas.UltraWide, none))
        t.failed(wide1080)
        assertNull(t.pick(Canvas.UltraWide, none))
        // 3D SBS has modes of its own.
        assertEquals(Viture.NATIVE_DISPLAY_3D_SBS_3840_1200_60, t.pick(Canvas.Sbs3D, none))
    }

    @Test fun `a mode that failed is not picked again until the plug-in or a start by hand`() {
        val t = WideTries()
        t.failed(wide1200)
        repeat(3) { assertEquals(wide1080, t.pick(Canvas.UltraWide, none)) }
        t.forget()
        assertEquals(wide1200, t.pick(Canvas.UltraWide, none))
    }

    @Test fun `a remembered mode is skipped`() {
        assertEquals(wide1080, WideTries().pick(Canvas.UltraWide) { it == wide1200 })
        assertNull(WideTries().pick(Canvas.UltraWide) { true })
    }

    @Test fun `1080 is kept only while 1200 has failed or is remembered`() {
        val t = WideTries()
        // One missed switch, then a new plug-in: 1200 again.
        assertTrue(t.better(Canvas.UltraWide, wide1080, none))
        t.failed(wide1200)
        assertFalse(t.better(Canvas.UltraWide, wide1080, none))
        assertFalse(WideTries().better(Canvas.UltraWide, wide1080) { it == wide1200 })
        assertFalse(WideTries().better(Canvas.UltraWide, wide1200, none))
        assertFalse(WideTries().better(Canvas.Standard, Viture.NATIVE_DISPLAY_1920_1200_60, none))
    }

    @Test fun `Standard has no wide modes`() = assertTrue(Canvas.Standard.wideCodes.isEmpty())

    @Test fun `the size asked for is shown, at once`() {
        assertEquals(Verdict.Shown, WideTries.verdict(wide1200, Shown(3840, 60f, 1200), 0))
        assertEquals(Verdict.Shown, WideTries.verdict(wide1080, Shown(3840, 60f, 1080), 0))
    }

    @Test fun `another size gets the time of a switch`() {
        for (other in listOf(Shown(1920, 60f, 1200), Shown(3840, 60f, 1080), Shown(3840, 30f, 1200))) {
            assertEquals(Verdict.Wait, WideTries.verdict(wide1200, other, WideTries.SIZE_MS - 1))
            assertEquals(Verdict.NotShown, WideTries.verdict(wide1200, other, WideTries.SIZE_MS))
        }
    }

    @Test fun `a display that is away gets longer`() {
        assertEquals(Verdict.Wait, WideTries.verdict(wide1200, null, WideTries.GONE_MS - 1))
        assertEquals(Verdict.NotShown, WideTries.verdict(wide1200, null, WideTries.GONE_MS))
    }

    @Test fun `the height counts for the 3840-wide modes only`() {
        assertEquals(1080, Viture.nativeDisplayHeight(wide1080))
        assertEquals(1200, Viture.nativeDisplayHeight(wide1200))
        assertEquals(1080, Viture.nativeDisplayHeight(Viture.NATIVE_DISPLAY_3D_SBS_3840_1080_60))
        assertEquals(1200, Viture.nativeDisplayHeight(Viture.NATIVE_DISPLAY_1920_1200_120))
        assertEquals(-1, Viture.nativeDisplayHeight(0x30))
        assertFalse(GlassesController.fitsDisplay(wide1200, Shown(3840, 60f, 1080)))
        assertTrue(GlassesController.fitsDisplay(wide1200, Shown(3840, 60f)))
        assertTrue(GlassesController.fitsDisplay(Viture.NATIVE_DISPLAY_1920_1200_60, Shown(1920, 60f, 1080)))
    }
}
