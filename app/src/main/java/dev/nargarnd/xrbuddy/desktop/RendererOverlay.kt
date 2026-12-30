package dev.nargarnd.xrbuddy.desktop

import android.content.Context
import android.graphics.PixelFormat
import android.util.Size
import android.view.Display
import android.view.Surface
import android.view.SurfaceControl
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import dev.nargarnd.xrbuddy.media.StereoView
import dev.nargarnd.xrbuddy.session.PicturePath

/**
 * The glasses side of the work display on Android 17+, where the glasses display can't host tasks
 * (it mirrors the phone unless something is drawn on it): an overlay window instead of an activity.
 * Apps run on the virtual display; this window shows it.
 *
 * Two kinds of view:
 *  - [plain]: a SurfaceView the virtual display renders into directly (Standard canvas, SBS player),
 *    no copy at all;
 *  - otherwise a [StereoView] (3D desktop, 3D Game, HUD), as in [Desktop3DActivity].
 *
 * A plain view can also show a mirror of the work display's windows on top ([setMirror]): the
 * glasses then compose the apps' own layers, without the virtual display's composition first.
 *
 * Touchable on purpose: Android caps non-touchable overlays at 80 % opacity. Input reaches the
 * virtual display through the pointer, not through this window.
 */
class RendererOverlay(
    context: Context,
    display: Display,
    private val plain: Boolean,
    private val bufferSize: Size,
    private val onSurface: (Surface) -> Unit,
    private val onGone: () -> Unit,
) {
    private val windowContext = context.createDisplayContext(display)
        .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    private val wm = windowContext.getSystemService(WindowManager::class.java)

    /** The stereo / HUD renderer, null for a plain overlay. */
    var stereo: StereoView? = null
        private set

    private val view: View = if (plain) {
        SurfaceView(windowContext).apply {
            holder.setFixedSize(bufferSize.width, bufferSize.height)
            holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(h: SurfaceHolder) = onSurface(h.surface)
                override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                override fun surfaceDestroyed(h: SurfaceHolder) { if (shown) onGone() }
            })
        }
    } else {
        StereoView(windowContext).apply {
            this.bufferSize = this@RendererOverlay.bufferSize
            onSurface = this@RendererOverlay.onSurface
        }.also { stereo = it }
    }

    private var shown = false

    fun show() {
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.OPAQUE,
        ).apply { title = "XR Buddy work display" }
        wm.addView(view, params)
        this.params = params
        shown = true
    }

    private var params: WindowManager.LayoutParams? = null

    /** What the glasses show, as a view to copy from. */
    val picture: SurfaceView get() = view as SurfaceView

    /** Moves the whole picture by [dx], [dy] pixels (the pixel shift against burn-in, #235). Main thread. */
    fun shift(dx: Int, dy: Int) {
        val p = params ?: return
        if (!shown || (p.x == dx && p.y == dy)) return
        p.x = dx; p.y = dy
        runCatching { wm.updateViewLayout(view, p) }
    }

    /** The work display's mirror on top of the plain view, or null. Main thread. */
    private var mirror: SurfaceControl? = null

    /**
     * An opaque black layer between the plain view and the mirror. Where no window of the work display
     * draws (or one is translucent), the mirror is see-through, and the composed picture below, a frame
     * or more behind, would show through as a ghost; the backdrop hides it, and lets SurfaceFlinger
     * skip the composed picture as fully covered.
     */
    private var backdrop: SurfaceControl? = null

    /**
     * Shows [sc], a mirror of the work display ([Desktop3D.setMirror]) of size [work], on top of the
     * plain view. Null takes it away. False if it couldn't be attached. Main thread.
     */
    fun setMirror(sc: SurfaceControl?, work: Size): Boolean {
        val t = SurfaceControl.Transaction()
        mirror?.let { t.reparent(it, null) }
        backdrop?.let { t.reparent(it, null) }
        runCatching { t.apply() }
        mirror?.release(); backdrop?.release()
        mirror = null; backdrop = null
        if (sc == null) return true
        val root = view.rootSurfaceControl
        val attach = if (shown && plain && root != null) root.buildReparentTransaction(sc) else null
        if (attach == null) { sc.release(); return false }
        val (sx, sy) = PicturePath.mirrorScale(view.width, view.height, work.width, work.height)
        val black = blackLayer()
        if (black != null) {
            root!!.buildReparentTransaction(black)?.let { attach.merge(it) }
            attach.setLayer(black, Int.MAX_VALUE - 1).setPosition(black, 0f, 0f)
                .setScale(black, view.width.coerceAtLeast(1).toFloat(), view.height.coerceAtLeast(1).toFloat())
        }
        attach.setLayer(sc, Int.MAX_VALUE).setPosition(sc, 0f, 0f).setScale(sc, sx, sy).apply()
        mirror = sc
        backdrop = black
        return true
    }

    /** A 1x1 opaque black buffer layer, scaled to the window by [setMirror]; null if it can't be made. */
    private fun blackLayer(): SurfaceControl? = runCatching {
        val sc = SurfaceControl.Builder().setName("XR Buddy mirror backdrop").setBufferSize(1, 1).setOpaque(true).build()
        val surface = Surface(sc)
        try {
            surface.lockCanvas(null).also { it.drawColor(android.graphics.Color.BLACK); surface.unlockCanvasAndPost(it) }
        } finally {
            surface.release()
        }
        sc
    }.getOrNull()

    /** Removes the window; [onGone] is not called for a removal asked for here. */
    fun hide() {
        if (!shown) return
        setMirror(null, bufferSize)
        shown = false
        stereo?.release()
        runCatching { wm.removeViewImmediate(view) }
    }
}
