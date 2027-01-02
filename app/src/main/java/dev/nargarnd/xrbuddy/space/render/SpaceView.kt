package dev.nargarnd.xrbuddy.space.render

import android.annotation.SuppressLint
import android.content.Context
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.os.SystemClock
import dev.nargarnd.xrbuddy.session.Unseen
import dev.nargarnd.xrbuddy.space.SpaceRules
import dev.nargarnd.xrbuddy.BuildConfig
import dev.nargarnd.xrbuddy.space.tracking.HeadTracker
import dev.nargarnd.xrbuddy.space.tracking.Quat
import dev.nargarnd.xrbuddy.ui.theme.Xr
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLContext
import javax.microedition.khronos.egl.EGLDisplay
import javax.microedition.khronos.opengles.GL10
import kotlin.math.roundToInt

/**
 * What the glasses show while XR Space is open, drawn at the display's rate and turned by the head
 * pose predicted for the moment the frame is shown: the windows of [scene] (their textures from
 * [surfaces]), the controls of mockup 2A ([SpaceChromeAtlas]: dock, handle bars, status line), the
 * cursor, and the grid and the hint when there is no window (or diag `space:fov` asks for the grid).
 *
 * [tracker] is read on every frame (null while head tracking is not running: the view holds still).
 * [refreshHz] is the display's rate, for the prediction.
 */
@SuppressLint("ViewConstructor")
class SpaceView(
    context: Context,
    private val scene: SpaceScene,
    private val surfaces: SpaceSurfaces,
    private val perf: SpacePerf,
    private val tracker: () -> HeadTracker?,
    private val fovDiagonalDeg: Float,
    refreshHz: Float,
    private val log: (String) -> Unit,
    /**
     * Called (GL thread) when the renderer could not start, with why: a shader the phone's compiler
     * refuses. The view stays black meanwhile; the space should close with that reason.
     */
    private val onFailed: (String) -> Unit = {},
) : GLSurfaceView(context), Unseen.Drawer {

    /** Frames drawn since the view was made (any thread may read it). */
    @Volatile var frames = 0L
        private set

    /**
     * How far ahead of the draw the pose is predicted, unless diag `space:lead` sets it: what a
     * frame takes from its drawing to the display at this rate ([SpaceRules.leadNs]).
     */
    private val defaultLeadNs = SpaceRules.leadNs(refreshHz)
    private val leadNs: Long get() = scene.predictMs?.let { (it * 1e6f).toLong() } ?: defaultLeadNs

    private val renderer = Renderer()

    init {
        // Before the config chooser: it then asks only for configs that can render ES 3.
        setEGLContextClientVersion(3)
        // The windows' textures must leave the context before it goes: its factory detaches them.
        setEGLContextFactory(ContextFactory())
        // Opaque: black is see-through on the glasses, and nothing behind needs to show.
        setEGLConfigChooser(8, 8, 8, 0, 0, 0)
        setRenderer(renderer)
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    /** Nobody sees the picture (#259): a frame now and then takes what the windows' displays drew, no more. */
    private val restDraw = object : Runnable { override fun run() { requestRender(); postDelayed(this, Unseen.DRAW_MS) } }
    @Volatile private var woken = false

    override fun onAttachedToWindow() { super.onAttachedToWindow(); Unseen.join(this) }
    override fun onDetachedFromWindow() { Unseen.leave(this); wake(); super.onDetachedFromWindow() }
    override val canDraw get() = holder.surface.isValid

    override fun rest() { renderMode = RENDERMODE_WHEN_DIRTY; removeCallbacks(restDraw); restDraw.run() }
    override fun wake() { removeCallbacks(restDraw); woken = true; renderMode = RENDERMODE_CONTINUOUSLY }

    private inner class ContextFactory : EGLContextFactory {
        private var config: EGLConfig? = null

        override fun createContext(egl: EGL10, display: EGLDisplay, config: EGLConfig): EGLContext {
            this.config = config
            return egl.eglCreateContext(display, config, EGL10.EGL_NO_CONTEXT, intArrayOf(EGL_CONTEXT_CLIENT_VERSION, 3, EGL10.EGL_NONE))
        }

        override fun destroyContext(egl: EGL10, display: EGLDisplay, context: EGLContext) {
            // The context is no longer current here: make it current to detach, without a surface
            // where the driver allows it, else on a 1x1 pbuffer.
            var pbuffer: javax.microedition.khronos.egl.EGLSurface? = null
            var current = egl.eglMakeCurrent(display, EGL10.EGL_NO_SURFACE, EGL10.EGL_NO_SURFACE, context)
            if (!current) config?.let { c ->
                pbuffer = egl.eglCreatePbufferSurface(display, c, intArrayOf(EGL10.EGL_WIDTH, 1, EGL10.EGL_HEIGHT, 1, EGL10.EGL_NONE))
                    ?.takeIf { it != EGL10.EGL_NO_SURFACE }
                current = pbuffer?.let { egl.eglMakeCurrent(display, it, it, context) } ?: false
            }
            if (current) {
                runCatching { surfaces.glDetachAll(renderer) }.onFailure { log("XR Space: the textures could not be detached ($it)") }
                egl.eglMakeCurrent(display, EGL10.EGL_NO_SURFACE, EGL10.EGL_NO_SURFACE, EGL10.EGL_NO_CONTEXT)
            } else {
                log("XR Space: the GL context could not be made current to detach the textures (EGL error ${egl.eglGetError()})")
            }
            pbuffer?.let { egl.eglDestroySurface(display, it) }
            egl.eglDestroyContext(display, context)
        }
    }

    private inner class Renderer : GLSurfaceView.Renderer {
        private val camera = SpaceCamera()
        private val q = FloatArray(4).also { Quat.identity(it) }
        private val lastQ = FloatArray(4).also { Quat.identity(it) }
        private val step = FloatArray(4)
        private val m = FloatArray(16)
        // A window's or the dock's matrix for a test on the picture, not for drawing (#151).
        private val box = FloatArray(16)
        // The windows out of view this frame and the last one whose markers were placed (#151):
        // while they stay the same, the markers are not placed again.
        private val offView = ArrayList<SpaceMarkers.Off>(SpaceChromeAtlas.MARKERS.size)
        private val lastOff = ArrayList<SpaceMarkers.Off>(SpaceChromeAtlas.MARKERS.size)
        private val p2 = FloatArray(2)
        private val uv = FloatArray(4)
        private val dir = FloatArray(3)

        private var line = 0; private var lineMvp = 0; private var lineColor = 0
        private lateinit var oes: WindowProgram
        private lateinit var flat: WindowProgram
        private var copy = 0; private var copyTexMatrix = 0
        private var cursor = 0; private var cursorCenter = 0; private var cursorView = 0; private var cursorRadius = 0
        private var cursorFill = 0; private var cursorRim = 0
        private var gridVbo = 0; private var quadVbo = 0
        private lateinit var lines: SpaceGrid.Lines
        private var fovNow = 0f
        private var viewW = 1; private var viewH = 1

        /** Since when the head has turned slower than [STILL_DEG_S]; 0 while it turns faster. */
        private var stillSinceNs = 0L
        private var lastFrameNs = 0L
        private var snapped = false

        /** The dead zone: the pose drawn, pulled along by the head; whether it stayed put this frame. */
        private val held = FloatArray(4).also { Quat.identity(it) }
        private var holding = false

        private val identity = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }

        /** The windows in drawing order (the focused one last), sorted again only when they change. */
        private var windowsSeen: List<SpaceScene.Window>? = null
        private var windowsSorted: List<SpaceScene.Window> = emptyList()

        private fun sortedWindows(): List<SpaceScene.Window> {
            val now = scene.windows
            if (now !== windowsSeen) { windowsSeen = now; windowsSorted = now.sortedWith(compareBy({ it.focused }, { it.order })) }
            return windowsSorted
        }
        /** Only diagnostics read what the frames cost ([perf]): a release build does not measure it. */
        private val timer = if (BuildConfig.DEBUG) GpuTimer() else null

        /** The programs could not be built: nothing is drawn but black (a throw here would end the app). */
        private var broken = false

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            broken = false
            try {
                build()
            } catch (e: RuntimeException) {
                broken = true
                log("XR Space: the renderer could not start: ${e.message}")
                onFailed("the renderer could not start on this phone's GPU (${e.message?.lineSequence()?.firstOrNull()})")
            }
        }

        private fun build() {
            line = link(SpaceShaders.LINE_VERTEX, SpaceShaders.LINE_FRAGMENT, "aPos")
            lineMvp = GLES30.glGetUniformLocation(line, "uMvp")
            lineColor = GLES30.glGetUniformLocation(line, "uColor")
            oes = WindowProgram(link(SpaceShaders.WINDOW_VERTEX, SpaceShaders.windowFragment(external = true), "aPos"))
            flat = WindowProgram(link(SpaceShaders.WINDOW_VERTEX, SpaceShaders.windowFragment(external = false), "aPos"))
            copy = link(SpaceShaders.COPY_VERTEX, SpaceShaders.COPY_FRAGMENT, "aPos")
            copyTexMatrix = GLES30.glGetUniformLocation(copy, "uTexMatrix")
            cursor = link(SpaceShaders.CURSOR_VERTEX, SpaceShaders.CURSOR_FRAGMENT, "aPos")
            cursorCenter = GLES30.glGetUniformLocation(cursor, "uCenter")
            cursorView = GLES30.glGetUniformLocation(cursor, "uView")
            cursorRadius = GLES30.glGetUniformLocation(cursor, "uRadius")
            cursorFill = GLES30.glGetUniformLocation(cursor, "uFill")
            cursorRim = GLES30.glGetUniformLocation(cursor, "uRim")
            lines = SpaceGrid.build()
            gridVbo = buffer(lines.vertices)
            quadVbo = buffer(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glDisable(GLES30.GL_DEPTH_TEST)
            timer?.init(perf)
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            viewW = width; viewH = height
            GLES30.glViewport(0, 0, width, height)
            fovNow = 0f
        }

        override fun onDrawFrame(gl: GL10?) {
            val first = woken
            if (first) woken = false
            draw()
            if (first) Unseen.fresh(this@SpaceView)
        }

        private fun draw() {
            if (broken) { GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT); return }
            val t0 = if (BuildConfig.DEBUG) System.nanoTime() else 0L
            timer?.begin()
            val fov = scene.fovOverrideDeg ?: fovDiagonalDeg
            if (fov != fovNow) { camera.setLens(fov, viewW, viewH); fovNow = fov }
            val now = SystemClock.elapsedRealtimeNanos()
            val t = tracker()
            // Paused: the pose the last frame drew stays, unless a recenter asks for the new one once.
            if (!scene.paused || scene.takeRepose()) {
                if (t == null || !t.predictedPose(now + leadNs, q, step)) Quat.identity(q)
                deadZone()
            }
            camera.setShift(0f, 0f)
            camera.setPose(q, scene.pitchOffsetDeg, scene.rollOffsetDeg)
            val windows = sortedWindows()
            snap(windows.lastOrNull()?.takeIf { it.focused }, now)
            scene.drawn.set(q, camera.shiftX, camera.shiftY)

            val latched = surfaces.glUpdate(this)
            // The copies of windows drawn small, before this frame's drawing starts: a switch of
            // render target in the middle of it would store and reload the whole picture.
            // Only of those in the picture (#260): the others stay stale until they come into view,
            // and are copied in that same frame.
            var copied = 0
            for (w in windows) {
                val e = surfaces.mine(w.id, this) ?: continue
                if (w.scale >= SpaceScene.MIPMAP_BELOW) { if (e.mipTexture != 0) freeMipmaps(e) }
                else if (inPicture(w) && updateMipmaps(e)) copied++
            }
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            if (windows.isEmpty() || scene.fovOverrideDeg != null) drawGrid()
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            // The controls (2A), once their display drew a frame: the dock under everything, a
            // handle bar with each window, the status line over them.
            val chrome = surfaces.mine(SpaceChromeAtlas.ID, this)?.takeIf { it.framed && scene.chrome }
            // Paused, the dock is on the picture (#136), over the windows as the pointer finds it; it
            // gives way to an open close menu, which can be where it is (the menu takes the clicks).
            val paused = scene.paused
            if (!paused) chrome?.let { drawDock(it) }
            windows.forEach { drawWindow(it, chrome) }
            if (paused && scene.closeMenu == null) chrome?.let { drawPausedDock(it) }
            // An empty space says how to open a window (#151); the hint goes with the first one.
            // It gives way to the dock when the head looks down at it.
            val hint = chrome != null && windows.isEmpty() && scene.fovOverrideDeg == null && !(!paused && hintOverDock())
            if (hint) drawHint(chrome!!)
            // A marker at the edge for each window out of view (#151); not while paused, when the
            // picture holds still as on a plain display.
            val markers = if (chrome != null && !paused) markers(windows) else emptyList()
            if (markers.isNotEmpty()) markers.forEach { drawMarker(chrome!!, it) }
            scene.markers = markers
            val faded = chrome != null && !scene.statusNotice && statusOverWindow(windows)
            chrome?.let { drawStatus(it, faded) }
            scene.hintDrawn = hint; scene.statusFaded = faded
            scene.cursor?.let { drawCursor(it) }
            GLES30.glDisable(GLES30.GL_BLEND)
            timer?.end()
            frames++
            val interval = if (lastFrameNs == 0L) 0L else now - lastFrameNs
            lastFrameNs = now
            if (BuildConfig.DEBUG) {
                perf.frame(System.nanoTime() - t0, interval, latched, windows.size, holding, snapped, copied)
                perf.leadNs = leadNs
                // For motion to photon (diag space:mtp): the sample this frame's pose came from.
                val age = t?.poseAgeNs(now) ?: -1L
                if (age >= 0) perf.pose(now - age, SystemClock.elapsedRealtimeNanos())
            }
        }

        /**
         * While the head is still, puts the focused window at scale 1 on whole pixels: a shift of
         * less than a pixel of the whole picture, so that one pixel of the app is one of the
         * glasses. Turning, the picture moves freely.
         */
        private fun snap(w: SpaceScene.Window?, now: Long) {
            val dt = (now - lastFrameNs).coerceAtLeast(1L) / 1e9f
            val degS = SpaceCamera.angleDeg(q, lastQ) / dt
            System.arraycopy(q, 0, lastQ, 0, 4)
            stillSinceNs = if (degS < STILL_DEG_S) (if (stillSinceNs == 0L) now else stillSinceNs) else 0L
            snapped = false
            if (w == null || w.scale != 1f || !scene.pixelSnap || stillSinceNs == 0L || now - stillSinceNs < STILL_NS) return
            SpaceGrid.direction(w.yawDeg, w.pitchDeg, dir)
            if (!camera.project(dir[0], dir[1], dir[2], p2)) return
            // The window's top-left corner, in pixels from the top-left of the picture.
            val left = (p2[0] + 1f) / 2f * viewW - w.width / 2f
            val top = (1f - p2[1]) / 2f * viewH - w.height / 2f
            camera.setShift(left.roundToInt() - left, top.roundToInt() - top)
            snapped = true
        }

        /**
         * A head held still still trembles, and each tremble moves the picture: fine lines flicker.
         * The view draws a pose that the head pulls along on a short lead: while the head is less
         * than [SpaceScene.holdPx] pixels of the picture away from it, it does not move at all;
         * beyond, it follows just enough to stay that close, so it never jumps. Replaces [q].
         */
        private fun deadZone() {
            val limitPx = scene.holdPx
            if (limitPx <= 0f) { System.arraycopy(q, 0, held, 0, 4); holding = false; return }
            val awayPx = Math.toRadians(SpaceCamera.angleDeg(q, held).toDouble()).toFloat() * camera.pxPerRad
            holding = awayPx <= limitPx
            if (!holding) {
                // Toward the head until it is limitPx away (a normalised blend: exact enough at these angles).
                val t = 1f - limitPx / awayPx
                val sign = if (held[0] * q[0] + held[1] * q[1] + held[2] * q[2] + held[3] * q[3] < 0f) -1f else 1f
                for (i in 0 until 4) held[i] = held[i] * (1f - t) + sign * q[i] * t
                Quat.normalize(held)
            }
            System.arraycopy(held, 0, q, 0, 4)
        }

        private fun drawGrid() {
            GLES30.glUseProgram(line)
            GLES30.glUniformMatrix4fv(lineMvp, 1, false, camera.mvp, 0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, gridVbo)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 12, 0)
            color(GRID); GLES30.glDrawArrays(GLES30.GL_LINES, 0, lines.gridCount)
            color(ACCENT); GLES30.glDrawArrays(GLES30.GL_LINES, lines.accentFirst, lines.accentCount)
        }

        private fun drawWindow(w: SpaceScene.Window, chrome: SpaceSurfaces.Entry?) {
            val e = surfaces.mine(w.id, this) ?: return
            val small = w.scale < SpaceScene.MIPMAP_BELOW && e.mipTexture != 0
            val prog = if (small) flat else oes
            val opacity = if (w.focused || scene.windows.size == 1) 1f else UNFOCUSED_OPACITY
            // A window whose app left still holds the app's last picture: faint, so it does not look alive.
            val content = if (w.left) opacity * LEFT_OPACITY else opacity
            camera.windowMatrix(w.yawDeg, w.pitchDeg, w.width * w.scale, w.height * w.scale, m)
            GLES30.glUseProgram(prog.id)
            GLES30.glUniformMatrix4fv(prog.mvp, 1, false, m, 0)
            GLES30.glUniformMatrix4fv(prog.texMatrix, 1, false, if (small) identity else e.transform, 0)
            GLES30.glUniform4f(prog.uvRect, 0f, 0f, 1f, 1f)
            GLES30.glUniform2f(prog.size, w.width.toFloat(), w.height.toFloat())
            GLES30.glUniform2f(prog.texel, 1f / w.width, 1f / w.height)
            // In the window's own pixels: the border is 2 pixels of the glasses whatever the scale.
            GLES30.glUniform1f(prog.radius, CORNER_PX)
            GLES30.glUniform1f(prog.border, if (w.focused) FOCUS_BORDER_PX / w.scale else 0f)
            GLES30.glUniform3f(prog.borderColor, ACCENT.red, ACCENT.green, ACCENT.blue)
            GLES30.glUniform1f(prog.opacity, content)
            GLES30.glUniform1f(prog.sharpen, if (!small && w.scale >= 1f) scene.sharpen else 0f)
            GLES30.glUniform1f(prog.texAlpha, 0f)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            if (small) GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, e.mipTexture)
            else GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, e.glTexture)
            GLES30.glUniform1i(prog.tex, 0)
            drawQuad()
            if (chrome == null) return
            // The handle bar, in the window's plane, under it; scaled with it (the plan, 4.2).
            val bar = SpaceChromeAtlas.barFor(w.width, w.height, w.left)
            val below = (w.height / 2f + SpaceChromeAtlas.BAR_GAP_PX + bar.height / 2f) * w.scale
            camera.windowMatrix(w.yawDeg, w.pitchDeg, bar.width * w.scale, bar.height * w.scale, m, offsetYPx = -below)
            drawPart(chrome, bar, m, opacity)
            val hover = scene.hover?.takeIf { it.windowId == w.id }
            // The handle under the cursor, larger (the plan, 6.2).
            hover?.handle?.let { h ->
                val part = SpaceChromeAtlas.handlePart(bar, h)
                val x = (SpaceChromeAtlas.handleX(h, bar.width) - bar.width / 2f) * w.scale
                val size = SpaceChromeAtlas.HANDLE_PX * HOVER_GROW * w.scale
                camera.windowMatrix(w.yawDeg, w.pitchDeg, size, size, m, offsetXPx = x, offsetYPx = -below)
                // Round: the circle without the bar around it.
                drawPart(chrome, part, m, 1f, radiusPx = SpaceChromeAtlas.HANDLE_PX / 2f)
            }
            // The resize marker on the corner under the cursor, mirrored to fit it.
            hover?.corner?.let { c ->
                val sx = if (c % 2 == 1) 1f else -1f; val sy = if (c >= 2) -1f else 1f
                val r = SpaceChromeAtlas.RESIZE
                val x = sx * (w.width * w.scale / 2f - r.width / 2f); val y = sy * (w.height * w.scale / 2f - r.height / 2f)
                camera.windowMatrix(w.yawDeg, w.pitchDeg, sx * r.width, -sy * r.height, m, offsetXPx = x, offsetYPx = y)
                drawPart(chrome, r, m, 1f)
            }
            // The close menu, under the bar's right end.
            if (scene.closeMenu == w.id) {
                val menu = SpaceChromeAtlas.CLOSE_MENU
                val x = (bar.width - menu.width) / 2f * w.scale
                val y = below + (bar.height / 2f + SpaceChromeAtlas.CLOSE_MENU_GAP_PX + menu.height / 2f) * w.scale
                camera.windowMatrix(w.yawDeg, w.pitchDeg, menu.width * w.scale, menu.height * w.scale, m, offsetXPx = x, offsetYPx = -y)
                drawPart(chrome, menu, m, 1f)
            }
        }

        /** The dock: straight ahead, below the horizon, tilted back (2A). */
        private fun drawDock(chrome: SpaceSurfaces.Entry) {
            val p = SpaceChromeAtlas.DOCK
            camera.windowMatrix(0f, scene.dockPitchDeg, p.width.toFloat(), p.height.toFloat(), m, tiltDeg = SpaceChromeAtlas.DOCK_TILT_DEG)
            drawPart(chrome, p, m, 1f)
        }

        /** The dock while tracking is paused: fixed on the picture, at its bottom edge, smaller (#136). */
        private fun drawPausedDock(chrome: SpaceSurfaces.Entry) {
            val p = SpaceChromeAtlas.DOCK
            val s = SpaceChromeAtlas.PAUSED_DOCK_SCALE
            val w = p.width * s; val h = p.height * s
            camera.screenMatrix(SpaceChromeAtlas.pausedDockX(viewW) - w / 2f, SpaceChromeAtlas.pausedDockY(viewH) - h / 2f, w, h, m)
            drawPart(chrome, p, m, 1f)
        }

        /**
         * The status line, fixed on the picture: it does not move with the head (2A). Faint while a
         * window lies under it ([covering]), so that it does not cover the window's content (#151).
         */
        private fun drawStatus(chrome: SpaceSurfaces.Entry, covering: Boolean) {
            val p = SpaceChromeAtlas.STATUS
            camera.screenMatrix(SpaceChromeAtlas.STATUS_LEFT_PX, SpaceChromeAtlas.STATUS_TOP_PX, p.width.toFloat(), p.height.toFloat(), m)
            drawPart(chrome, p, m, if (covering) SpaceChromeAtlas.STATUS_OVER_WINDOW_OPACITY else 1f)
        }

        /** The hint of an empty space, fixed on the picture above its middle (#151), on whole pixels. */
        private fun drawHint(chrome: SpaceSurfaces.Entry) {
            val p = SpaceChromeAtlas.HINT
            camera.screenMatrix(hintLeft(), hintTop(), p.width.toFloat(), p.height.toFloat(), m)
            drawPart(chrome, p, m, 1f)
        }

        private fun hintLeft() = ((viewW - SpaceChromeAtlas.HINT.width) / 2f).roundToInt().toFloat()
        private fun hintTop() = (viewH * SpaceChromeAtlas.HINT_Y_SHARE - SpaceChromeAtlas.HINT.height / 2f).roundToInt().toFloat()

        /**
         * The markers of the windows whose picture is off the view now (#151), placed at the edge
         * toward each. The window's centre through the camera (its matrix's last column) gives the
         * way to turn, also for a window behind the wearer.
         */
        private fun markers(windows: List<SpaceScene.Window>): List<SpaceScene.Marker> {
            val slots = scene.markerSlots
            offView.clear()
            for (w in windows) {
                if (w.id !in slots) continue
                if (inPicture(w)) continue
                offView += SpaceMarkers.off(w.id, box, viewW, viewH)
            }
            if (offView.isEmpty()) return emptyList()
            // The same windows in the same places as the last frame: its markers stand.
            val last = scene.markers
            if (offView == lastOff && last.size == offView.size) return last
            lastOff.clear(); lastOff.addAll(offView)
            return SpaceMarkers.place(offView, viewW, viewH)
        }

        /** Whether part of the window [w] is in the picture; its matrix is in [box] afterwards. */
        private fun inPicture(w: SpaceScene.Window): Boolean {
            camera.windowMatrix(w.yawDeg, w.pitchDeg, w.width * w.scale, w.height * w.scale, box)
            return onPicture(box, 0f, 0f, viewW.toFloat(), viewH.toFloat())
        }

        /** A window's marker: its app's icon in a circle, and the arrow beside it toward the window. */
        private fun drawMarker(chrome: SpaceSurfaces.Entry, mk: SpaceScene.Marker) {
            val slot = scene.markerSlots[mk.windowId] ?: return
            val p = SpaceChromeAtlas.MARKERS.getOrNull(slot) ?: return
            val s = SpaceMarkers.SIZE_PX.toFloat()
            camera.screenMatrix((mk.x - s / 2f).roundToInt().toFloat(), (mk.y - s / 2f).roundToInt().toFloat(), s, s, m)
            drawPart(chrome, p, m, 1f)
            val a = SpaceChromeAtlas.ARROW
            val d = SpaceMarkers.ARROW_OFFSET_PX
            camera.screenMatrixTurned(
                mk.x + kotlin.math.cos(mk.angleRad) * d, mk.y - kotlin.math.sin(mk.angleRad) * d,
                a.width.toFloat(), a.height.toFloat(), mk.angleRad, m,
            )
            drawPart(chrome, a, m, 1f)
        }

        /** Whether the dock comes up into the hint's place on the picture: the head looks down at it. */
        private fun hintOverDock(): Boolean {
            val p = SpaceChromeAtlas.DOCK
            camera.windowMatrix(0f, scene.dockPitchDeg, p.width.toFloat(), p.height.toFloat(), box, tiltDeg = SpaceChromeAtlas.DOCK_TILT_DEG)
            return onPicture(box, hintLeft(), hintTop(), hintLeft() + SpaceChromeAtlas.HINT.width, hintTop() + SpaceChromeAtlas.HINT.height)
        }

        /** Whether a window's picture lies under the status line's pill now (#151). */
        private fun statusOverWindow(windows: List<SpaceScene.Window>): Boolean {
            val left = SpaceChromeAtlas.STATUS_LEFT_PX
            val top = SpaceChromeAtlas.STATUS_TOP_PX
            val right = left + scene.statusWidthPx
            val bottom = top + SpaceChromeAtlas.STATUS.height
            for (w in windows) {
                camera.windowMatrix(w.yawDeg, w.pitchDeg, w.width * w.scale, w.height * w.scale, box)
                if (onPicture(box, left, top, right, bottom)) return true
            }
            return false
        }

        /**
         * Whether the square drawn through [matrix] covers part of the picture's rectangle
         * ([left], [top]) to ([right], [bottom]), in pixels, as projected: a window turned away
         * from the middle of the view or with the head tilted is tested at its real place.
         */
        private fun onPicture(matrix: FloatArray, left: Float, top: Float, right: Float, bottom: Float): Boolean =
            SpaceCamera.quadOverlaps(matrix, viewW, viewH, left, top, right, bottom)

        /** [part] of the chrome's texture through [matrix], with the texture's own alpha. */
        private fun drawPart(chrome: SpaceSurfaces.Entry, part: SpaceChromeAtlas.Part, matrix: FloatArray, opacity: Float, radiusPx: Float = 0f) {
            part.uvRect(uv)
            GLES30.glUseProgram(oes.id)
            GLES30.glUniformMatrix4fv(oes.mvp, 1, false, matrix, 0)
            GLES30.glUniformMatrix4fv(oes.texMatrix, 1, false, chrome.transform, 0)
            GLES30.glUniform4f(oes.uvRect, uv[0], uv[1], uv[2], uv[3])
            GLES30.glUniform2f(oes.size, part.width.toFloat(), part.height.toFloat())
            GLES30.glUniform2f(oes.texel, 1f / SpaceChromeAtlas.WIDTH, 1f / SpaceChromeAtlas.HEIGHT)
            GLES30.glUniform1f(oes.radius, radiusPx)
            GLES30.glUniform1f(oes.border, 0f)
            GLES30.glUniform1f(oes.opacity, opacity)
            GLES30.glUniform1f(oes.sharpen, 0f)
            GLES30.glUniform1f(oes.texAlpha, 1f)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, chrome.glTexture)
            GLES30.glUniform1i(oes.tex, 0)
            drawQuad()
        }

        private fun drawQuad() {
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadVbo)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        }

        /** A window drawn small: its frame copied into a 2D texture with mipmaps, when it changed (true then). */
        private fun updateMipmaps(e: SpaceSurfaces.Entry): Boolean {
            // Turned (Rotate): a copy of the old size goes.
            if (e.mipTexture != 0 && (e.mipWidth != e.width || e.mipHeight != e.height)) freeMipmaps(e)
            if (e.mipTexture == 0) {
                val ids = IntArray(1)
                e.mipWidth = e.width; e.mipHeight = e.height
                GLES30.glGenTextures(1, ids, 0)
                e.mipTexture = ids[0]
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, e.mipTexture)
                val levels = 1 + (Math.log(maxOf(e.width, e.height).toDouble()) / Math.log(2.0)).toInt()
                GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, levels, GLES30.GL_RGBA8, e.width, e.height)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
                GLES30.glGenFramebuffers(1, ids, 0)
                e.mipFramebuffer = ids[0]
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, e.mipFramebuffer)
                GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, e.mipTexture, 0)
                e.mipStale = true
            }
            if (!e.mipStale) return false
            e.mipStale = false
            GLES30.glDisable(GLES30.GL_BLEND)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, e.mipFramebuffer)
            GLES30.glViewport(0, 0, e.width, e.height)
            GLES30.glUseProgram(copy)
            GLES30.glUniformMatrix4fv(copyTexMatrix, 1, false, e.transform, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, e.glTexture)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadVbo)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, e.mipTexture)
            GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glViewport(0, 0, viewW, viewH)
            GLES30.glEnable(GLES30.GL_BLEND)
            return true
        }

        private fun freeMipmaps(e: SpaceSurfaces.Entry) {
            GLES30.glDeleteTextures(1, intArrayOf(e.mipTexture), 0)
            GLES30.glDeleteFramebuffers(1, intArrayOf(e.mipFramebuffer), 0)
            e.mipTexture = 0; e.mipFramebuffer = 0
        }

        private fun drawCursor(c: SpaceScene.Cursor) {
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            GLES30.glUseProgram(cursor)
            GLES30.glUniform2f(cursorCenter, c.x, c.y)
            GLES30.glUniform2f(cursorView, viewW.toFloat(), viewH.toFloat())
            GLES30.glUniform1f(cursorRadius, CURSOR_RADIUS_PX * c.kind.size)
            GLES30.glUniform3f(cursorFill, Xr.Text.red, Xr.Text.green, Xr.Text.blue)
            GLES30.glUniform3f(cursorRim, Xr.Surface.red, Xr.Surface.green, Xr.Surface.blue)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadVbo)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        }

        private fun color(c: androidx.compose.ui.graphics.Color) = GLES30.glUniform4f(lineColor, c.red, c.green, c.blue, 1f)
    }

    /** A window program's uniforms. */
    private class WindowProgram(val id: Int) {
        val mvp = GLES30.glGetUniformLocation(id, "uMvp")
        val texMatrix = GLES30.glGetUniformLocation(id, "uTexMatrix")
        val tex = GLES30.glGetUniformLocation(id, "uTex")
        val size = GLES30.glGetUniformLocation(id, "uSize")
        val texel = GLES30.glGetUniformLocation(id, "uTexel")
        val radius = GLES30.glGetUniformLocation(id, "uRadius")
        val border = GLES30.glGetUniformLocation(id, "uBorder")
        val borderColor = GLES30.glGetUniformLocation(id, "uBorderColor")
        val opacity = GLES30.glGetUniformLocation(id, "uOpacity")
        val sharpen = GLES30.glGetUniformLocation(id, "uSharpen")
        val uvRect = GLES30.glGetUniformLocation(id, "uUvRect")
        val texAlpha = GLES30.glGetUniformLocation(id, "uTexAlpha")
    }

    /**
     * GPU time per frame through `GL_EXT_disjoint_timer_query`, read a few frames later so that the
     * GPU is never waited for. Where the phone lacks it, nothing is timed.
     */
    private class GpuTimer {
        private var ids = IntArray(0)
        private var next = 0
        private var inFlight = 0
        private lateinit var perf: SpacePerf

        fun init(perf: SpacePerf) {
            this.perf = perf
            val ok = GLES30.glGetString(GLES30.GL_EXTENSIONS)?.contains("GL_EXT_disjoint_timer_query") == true
            perf.gpuTimed = ok
            if (!ok) return
            ids = IntArray(RING)
            GLES30.glGenQueries(RING, ids, 0)
            next = 0; inFlight = 0
        }

        fun begin() {
            if (ids.isEmpty()) return
            collect()
            if (inFlight == RING) return
            GLES30.glBeginQuery(TIME_ELAPSED, ids[next])
        }

        fun end() {
            if (ids.isEmpty() || inFlight == RING) return
            GLES30.glEndQuery(TIME_ELAPSED)
            next = (next + 1) % RING
            inFlight++
        }

        private val v = IntArray(1)
        private val disjoint = IntArray(1)

        private fun collect() {
            while (inFlight > 0) {
                val oldest = ids[(next - inFlight + RING) % RING]
                GLES30.glGetQueryObjectuiv(oldest, GLES30.GL_QUERY_RESULT_AVAILABLE, v, 0)
                if (v[0] == 0) return
                GLES30.glGetQueryObjectuiv(oldest, GLES30.GL_QUERY_RESULT, v, 0)
                inFlight--
                // A disjoint event (frequency change, preemption) makes the result meaningless.
                GLES30.glGetIntegerv(GPU_DISJOINT, disjoint, 0)
                if (disjoint[0] == 0) perf.gpu(v[0].toLong() and 0xffffffffL)
            }
        }

        companion object {
            const val RING = 6
            const val TIME_ELAPSED = 0x88BF
            const val GPU_DISJOINT = 0x8FBB
        }
    }

    private fun buffer(data: FloatArray): Int {
        val buf = ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        buf.put(data).position(0)
        val ids = IntArray(1)
        GLES30.glGenBuffers(1, ids, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ids[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, data.size * 4, buf, GLES30.GL_STATIC_DRAW)
        return ids[0]
    }

    private fun link(vs: String, fs: String, attribute: String): Int {
        fun compile(type: Int, src: String) = GLES30.glCreateShader(type).also { s ->
            GLES30.glShaderSource(s, src)
            GLES30.glCompileShader(s)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "XR Space shader: ${GLES30.glGetShaderInfoLog(s)}" }
        }
        return GLES30.glCreateProgram().also { p ->
            GLES30.glAttachShader(p, compile(GLES30.GL_VERTEX_SHADER, vs))
            GLES30.glAttachShader(p, compile(GLES30.GL_FRAGMENT_SHADER, fs))
            GLES30.glBindAttribLocation(p, 0, attribute)
            GLES30.glLinkProgram(p)
            val ok = IntArray(1)
            GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
            check(ok[0] != 0) { "XR Space program: ${GLES30.glGetProgramInfoLog(p)}" }
        }
    }

    private companion object {
        const val EGL_CONTEXT_CLIENT_VERSION = 0x3098
        /** (ref) Corner radius of a window, in its own pixels. */
        const val CORNER_PX = 16f
        /** The focused window's border, in pixels of the glasses. */
        const val FOCUS_BORDER_PX = 2f
        /** Windows without focus (2A). */
        const val UNFOCUSED_OPACITY = 0.8f
        /** (ref) A handle under the cursor is drawn this much larger. */
        const val HOVER_GROW = 1.35f
        /** A window whose app left it (its handle bar says so). */
        const val LEFT_OPACITY = 0.35f
        /** (ref) The cursor's radius at size 1, in view pixels. */
        const val CURSOR_RADIUS_PX = 10f
        /** The head counts as still below this rate, after [STILL_NS] (the plan, 4.2). */
        const val STILL_DEG_S = 0.5f
        const val STILL_NS = 300_000_000L
        val GRID = Xr.TextFaint
        val ACCENT = Xr.Accent
    }
}
