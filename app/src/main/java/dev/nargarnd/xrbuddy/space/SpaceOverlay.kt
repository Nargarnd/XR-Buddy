package dev.nargarnd.xrbuddy.space

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.SurfaceHolder
import android.view.WindowManager
import dev.nargarnd.xrbuddy.space.render.SpaceView

/**
 * The host of XR Space where the glasses display can't host activities (Android 17+): an overlay
 * window on the glasses display, above the work display's [dev.nargarnd.xrbuddy.desktop.RendererOverlay]
 * and with the same window parameters. The work display keeps running under it, unseen.
 *
 * Touchable on purpose: Android caps non-touchable overlays at 80 % opacity. Input reaches XR
 * Space through the pointer, not through this window.
 */
internal class SpaceOverlay(
    context: Context,
    display: Display,
    newView: (Context, Display) -> SpaceView,
    private val onGone: () -> Unit,
) {
    private val windowContext = context.createDisplayContext(display)
        .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    private val wm = windowContext.getSystemService(WindowManager::class.java)
    private val view = newView(windowContext, display)
    private var shown = false

    init {
        // The surface also goes when the display does (a re-plug): the space lost its screen.
        view.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) = Unit
            override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
            override fun surfaceDestroyed(h: SurfaceHolder) {
                if (shown) Handler(Looper.getMainLooper()).post { if (shown) { hide(); onGone() } }
            }
        })
    }

    fun show() {
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.OPAQUE,
        ).apply { title = "XR Buddy XR Space" }
        wm.addView(view, params)
        shown = true
    }

    /** Removes the window; [onGone] is not called for a removal asked for here. Main thread. */
    fun hide() {
        if (!shown) return
        shown = false
        runCatching { wm.removeViewImmediate(view) }
    }
}
