package dev.nargarnd.xrbuddy.space

import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.view.Surface
import dev.nargarnd.xrbuddy.ui.theme.Xr
import androidx.compose.ui.graphics.toArgb

/**
 * A synthetic page of text for diag `space:text`: no personal data, the same every time, so that
 * captures at different window scales can be compared. Drawn straight into a window's surface:
 * it tests the renderer's sampling, without an app's own composition in between.
 */
object SpaceTextPage {
    private val sizesSp = listOf(10, 12, 14, 16, 20, 24)
    private const val SENTENCE = "The quick brown fox jumps over the lazy dog 0123456789 ilI1| rn m"

    /** Draws the page into [surface], [width] x [height] pixels at [density] (pixels per dp). */
    fun draw(surface: Surface, width: Int, height: Int, density: Float) {
        val canvas = runCatching { surface.lockHardwareCanvas() }.getOrNull() ?: return
        try {
            canvas.drawColor(Color.WHITE)
            val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(32, 33, 36) }
            val bar = Paint().apply { color = Xr.Surface.toArgb() }
            canvas.drawRect(0f, 0f, width.toFloat(), 56f * density / 1.5f, bar)
            ink.typeface = Typeface.DEFAULT_BOLD
            ink.textSize = 20f * density
            ink.color = Xr.Text.toArgb()
            canvas.drawText("XR Space text check", 24f, 26f * density, ink)
            ink.color = Color.rgb(32, 33, 36)
            var y = 56f * density / 1.5f + 24f * density
            for (sp in sizesSp) {
                ink.typeface = Typeface.DEFAULT
                ink.textSize = sp * density
                canvas.drawText("$sp sp  $SENTENCE", 24f, y, ink)
                y += sp * density * 1.6f
                ink.typeface = Typeface.DEFAULT_BOLD
                canvas.drawText("$sp sp  $SENTENCE", 24f, y, ink)
                y += sp * density * 1.9f
                if (y > height - 40f) break
            }
            // One-pixel stripes, each a whole pixel: they show resampling at once (grey where it blurs).
            val black = Paint().apply { color = Color.BLACK }
            val x0 = width - 220f; val y0 = height - 220f
            for (i in 0 until 20) canvas.drawRect(x0 + i * 2f, y0, x0 + i * 2f + 1f, y0 + 200f, black)
            for (i in 0 until 20) canvas.drawRect(x0 + 60f, y0 + i * 2f, x0 + 200f, y0 + i * 2f + 1f, black)
        } finally {
            surface.unlockCanvasAndPost(canvas)
        }
    }
}
