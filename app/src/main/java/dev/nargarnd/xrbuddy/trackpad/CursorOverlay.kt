package dev.nargarnd.xrbuddy.trackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import dev.nargarnd.xrbuddy.BuildConfig
import dev.nargarnd.xrbuddy.text.us
import dev.nargarnd.xrbuddy.util.AppLog

/** Debug switches for the cursor (diag `cursor:...`). */
object CursorDebug {
    enum class IdleWindow { Keep, Hide, Transparent }

    /**
     * What the idle cursor's window does (diag `cursor:idlewindow:<keep|hide|transparent>`):
     * - Transparent (default): alpha 0, so SurfaceFlinger composes no layer for it; the surface and
     *   its buffers stay, so the first move after idling is drawn as fast as before.
     * - Keep: draws nothing in it, and the full-screen translucent layer is still composed on every
     *   frame of the display (on Android 17's work display, by the GPU: about 1.7 points of GPU busy).
     * - Hide: the window is invisible and its buffers are freed, but the first move after idling
     *   takes about 4 ms more to reach SurfaceFlinger.
     */
    @Volatile var idleWindow = IdleWindow.Transparent
}

/**
 * Full-screen, non-touchable overlay window on the glasses display that draws the mouse cursor.
 * Injected events never move the system pointer, so we draw our own. Needs SYSTEM_ALERT_WINDOW.
 *
 * The arrow is a small view inside the full-screen window, moved by translation: a move redraws
 * only the old and the new cursor box instead of the whole window, and needs no new drawing.
 * While the cursor idles away the window goes transparent ([CursorDebug.idleWindow]), so the display
 * doesn't compose a full-screen layer that shows nothing.
 */
class CursorOverlay(context: Context, display: Display) {

    private val windowContext = context.createDisplayContext(display)
        .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    private val wm = windowContext.getSystemService(WindowManager::class.java)
    private val view = CursorView(windowContext, onIdle = ::idle, onBack = ::back)
    // Pinned to the top left: the translation is in screen pixels, whatever the layout direction
    // (TOP|START would put the view at the right edge in a right-to-left locale).
    private val root = FrameLayout(windowContext).apply {
        addView(view, FrameLayout.LayoutParams(CursorView.BOX, CursorView.BOX, Gravity.TOP or Gravity.LEFT))
    }
    private val main = Handler(Looper.getMainLooper())
    private var shown = false

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        title = "XR Buddy cursor"
        fitInsetsTypes = 0
    }

    /**
     * Sets the window's alpha. [params] keep it, so a window added again ([show]) gets it too; a
     * window WindowManager no longer has (it went with its display) is logged and left alone.
     */
    private fun setAlpha(alpha: Float) {
        params.alpha = alpha
        if (!shown) return
        try {
            wm.updateViewLayout(root, params)
        } catch (e: IllegalArgumentException) {
            Log.w(AppLog.TAG, "Cursor: window alpha $alpha not applied: ${e.message}")
        }
    }

    /** The cursor idled away: the window goes transparent or invisible ([CursorDebug.idleWindow]). */
    private fun idle() {
        when (CursorDebug.idleWindow) {
            CursorDebug.IdleWindow.Keep -> {}
            CursorDebug.IdleWindow.Hide -> root.visibility = View.INVISIBLE
            CursorDebug.IdleWindow.Transparent -> setAlpha(0f)
        }
    }

    /** The cursor is drawn again after idling: the window comes back first if it went. */
    private fun back() {
        val wasHidden = root.visibility != View.VISIBLE
        if (wasHidden) root.visibility = View.VISIBLE
        val wasTransparent = params.alpha == 0f
        if (wasTransparent) setAlpha(1f)
        if (!BuildConfig.DEBUG) return
        // How long the first move after idling takes to reach SurfaceFlinger, window kept or shown again.
        val t0 = SystemClock.uptimeNanos()
        root.viewTreeObserver.registerFrameCommitCallback {
            Log.i(AppLog.TAG, "Cursor: back after idle in %.1f ms (window %s)".us((SystemClock.uptimeNanos() - t0) / 1e6, when { wasHidden -> "shown again"; wasTransparent -> "opaque again"; else -> "kept" }))
        }
    }

    fun show() {
        if (shown) return
        wm.addView(root, params)
        shown = true
    }

    fun hide() {
        if (!shown) return
        runCatching { wm.removeViewImmediate(root) }
        shown = false
    }

    /** Overlay windows stack in creation order; call after adding another overlay on this display. */
    fun bringToFront() = main.post { hide(); runCatching { show() } }

    /**
     * Moves the cursor. From the main thread (the trackpad's touch events) it moves at once, so it is
     * drawn in the same frame as the touch that moved it; posting would leave it a frame behind.
     */
    fun setPosition(x: Float, y: Float) {
        if (Looper.myLooper() === main.looper) view.moveTo(x, y) else main.post { view.moveTo(x, y) }
    }
    fun setDragging(dragging: Boolean) = main.post { view.dragging = dragging; view.invalidate() }
    fun flash() = main.post { view.flash() }

    private class CursorView(context: Context, private val onIdle: () -> Unit, private val onBack: () -> Unit) : View(context) {
        var dragging = false
        private var visible = true
        private var flashUntil = 0L
        private val hideRunnable = Runnable { visible = false; invalidate(); onIdle() }

        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 2.5f
        }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(160, 124, 199, 255); style = Paint.Style.STROKE; strokeWidth = 3f
        }
        fun moveTo(x: Float, y: Float) {
            // The arrow's tip sits at (ORIGIN, ORIGIN) in this view; the translation puts it at (x, y).
            translationX = x - ORIGIN
            translationY = y - ORIGIN
            keepShown()
        }

        // The idle timer runs on the window's handler, which adding the window again (bringToFront)
        // replaces: a timer left on the old one could no longer be cancelled by a move, and would
        // idle the cursor away in the middle of one. It moves with the window instead.
        override fun onDetachedFromWindow() {
            removeCallbacks(hideRunnable)
            super.onDetachedFromWindow()
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (visible) postDelayed(hideRunnable, IDLE_HIDE_MS)
        }

        fun keepShown() {
            removeCallbacks(hideRunnable)
            postDelayed(hideRunnable, IDLE_HIDE_MS)
            if (!visible) { visible = true; invalidate(); onBack() }
        }

        /** Click ring. Also brings the cursor back if it idled away, so a click always shows where it landed. */
        fun flash() {
            flashUntil = System.currentTimeMillis() + 180
            if (!visible) onBack()
            visible = true
            removeCallbacks(hideRunnable)
            postDelayed(hideRunnable, IDLE_HIDE_MS)
            invalidate()
        }

        /** The arrow, with its tip at (ORIGIN, ORIGIN); built once. */
        private val arrow = Path().apply {
            val s = SIZE
            val o = ORIGIN
            moveTo(o, o)
            lineTo(o, o + s)
            lineTo(o + s * 0.28f, o + s * 0.76f)
            lineTo(o + s * 0.5f, o + s * 1.15f)
            lineTo(o + s * 0.66f, o + s * 1.05f)
            lineTo(o + s * 0.44f, o + s * 0.68f)
            lineTo(o + s * 0.78f, o + s * 0.68f)
            close()
        }

        override fun onDraw(canvas: Canvas) {
            if (!visible) return
            canvas.drawPath(arrow, stroke)
            fill.color = if (dragging) Color.rgb(124, 199, 255) else Color.WHITE
            canvas.drawPath(arrow, fill)
            if (System.currentTimeMillis() < flashUntil) {
                canvas.drawCircle(ORIGIN, ORIGIN, SIZE * 0.9f, ring)
                postInvalidateDelayed(40)
            }
        }

        companion object {
            const val SIZE = 22f
            const val IDLE_HIDE_MS = 3000L
            /** Where the tip is inside the view: room for the click ring (radius 0.9 x SIZE) around it. */
            const val ORIGIN = 24f
            /** Side of the view in px: the ring above and left of the tip, the arrow below and right. */
            const val BOX = 56
        }
    }

    companion object {
        /** Logical size of [display]. A plain display context reports the phone's metrics; a window context does not. */
        fun logicalSize(context: Context, display: Display): Pair<Int, Int> {
            val wctx = context.createDisplayContext(display)
                .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
            val b = wctx.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            if (b.width() > 0 && b.height() > 0) return b.width() to b.height()
            val m = display.mode
            return m.physicalWidth to m.physicalHeight
        }
    }
}
