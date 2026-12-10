package dev.nargarnd.xrbuddy.session

import dev.nargarnd.xrbuddy.glasses.Canvas
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whether the glasses already show a canvas when the app can't ask them (no USB control link). */
class CanvasShownTest {
    private fun shown(canvas: Canvas, width: Int?, current: Canvas? = null, wide: Canvas = Canvas.Sbs3D) =
        SessionManager.canvasShown(canvas, width, current, wide)

    @Test fun a1920WideDisplayIs2DWhateverTheLastCanvasSays() {
        // #26: the controller (or the setting) said 3D SBS while the glasses showed 1920x1080.
        assertTrue(shown(Canvas.Standard, 1920, current = Canvas.Sbs3D))
        assertFalse(shown(Canvas.Sbs3D, 1920, current = Canvas.Sbs3D))
        assertFalse(shown(Canvas.UltraWide, 1920, current = Canvas.UltraWide))
    }

    @Test fun a3840WideDisplayIsWhatTheControllerLastRead() {
        assertTrue(shown(Canvas.UltraWide, 3840, current = Canvas.UltraWide))
        assertFalse(shown(Canvas.Sbs3D, 3840, current = Canvas.UltraWide))
        assertFalse(shown(Canvas.Standard, 3840, current = Canvas.UltraWide))
    }

    @Test fun a3840WideDisplayWithNoReadingIsWhatWideMeansOnTheseGlasses() {
        // Switched to 3D with the glasses' own button while the permission was pending: not greyed.
        assertTrue(shown(Canvas.Sbs3D, 3840, current = null))
        assertTrue(shown(Canvas.Sbs3D, 3840, current = Canvas.Standard)) // a stale 2D reading
        assertTrue(shown(Canvas.UltraWide, 3840, current = null, wide = Canvas.UltraWide))
        assertFalse(shown(Canvas.Sbs3D, 3840, current = null, wide = Canvas.UltraWide))
    }

    @Test fun noDisplayTrustsTheController() {
        assertTrue(shown(Canvas.Sbs3D, null, current = Canvas.Sbs3D))
        assertFalse(shown(Canvas.Standard, null, current = null))
    }
}
