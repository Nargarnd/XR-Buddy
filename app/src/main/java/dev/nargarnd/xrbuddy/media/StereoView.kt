package dev.nargarnd.xrbuddy.media

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.view.Surface
import dev.nargarnd.xrbuddy.media.depth.DepthEngine
import dev.nargarnd.xrbuddy.session.Unseen
import dev.nargarnd.xrbuddy.text.us
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference
import javax.microedition.khronos.egl.EGLConfig
import dev.nargarnd.xrbuddy.util.AppLog
import javax.microedition.khronos.opengles.GL10

/** Debug switches for comparing Immersive 3D variants (DiagReceiver `sbs:guide:<0|1>`). */
object StereoDebug {
    /** Refine the depth map against the picture; off = plain bilinear upsampling. */
    @Volatile var guide = true

    /** Screen pixels between crossing-search taps (diag `sbs:tapstep:<px>`); more = cheaper, coarser. */
    @Volatile var tapStep = 1.5f

    /** Minimum time between depth inferences (diag `sbs:depthinterval:<ms>`); 0 = as fast as the model allows. */
    @Volatile var depthIntervalMs = 0L

    /** Pin static overlays in every Immersive 3D view, not just the game profile (diag `sbs:pin:1`). */
    @Volatile var forcePin = false

    /** Debug (diag `sbs:pinview:<0-4>`): show the pin signals instead of depth: 1 still, 2 overlay edges, 3 pin weight, 4 horizontal motion, 5 depth over the picture. */
    @Volatile var pinView = 0

    /** Move the depth map by the picture's motion since its frame (diag `sbs:warp:<auto|0|1>`); null = the frame decides. */
    @Volatile var warp: Boolean? = null

    /** Prepare the depth model's input on the GPU where it can (diag `sbs:gpuprep:<0|1>`). */
    @Volatile var gpuPrep = true

    /**
     * Redraw the whole frame for every new depth map, as before 0.4.0 (diag `sbs:depthredraw:<0|1>`).
     * Off: the map is uploaded at once and shows with the next picture frame.
     */
    @Volatile var depthRedraw = false
}

/** How the two eye views are packed in the source frame. */
enum class EyeLayout { SideBySide, TopBottom, Mono }

/** Transfer function of the decoded frames; anything but [None] is tone mapped to SDR in the shader. */
enum class HdrTransfer(val label: String) { None("SDR"), Pq("HDR10"), Hlg("HLG") }

/**
 * Everything the renderer needs to place one frame: the packing, the true aspect ratio of one eye's
 * picture (after unsqueezing half-SBS/TB and applying the pixel aspect), the user zoom, HDR, and for
 * Immersive 3D the per-eye shift (fraction of the picture width a nearest/farthest point moves;
 * 0 = off, which is also what a [EyeLayout.Mono] frame shows until the first depth map arrives).
 */
data class StereoFrame(
    val layout: EyeLayout,
    val eyeAspect: Float,
    val zoom: Float = 1f,
    val hdr: HdrTransfer = HdrTransfer.None,
    val peakNits: Float = 1000f,
    val immersive: Float = 0f,
    /** Debug: show the depth map (white = near) instead of the picture while Immersive 3D runs. */
    val showDepth: Boolean = false,
    /** HUD mode: one full-screen view (no eyes) drawn as neon outlines; overrides layout and immersive. */
    val hud: HudStyle? = null,
    /** Immersive 3D: keep what stays still while the scene moves (a game's HUD) on the screen plane. */
    /** Immersive 3D: refine depth edges against the picture (off in 3D Game: about 0.6 ms a frame there). */
    val refine: Boolean = true,
    val pinStatic: Boolean = false,
    /**
     * Immersive 3D: move the depth map along with the picture's motion since the frame it was
     * computed from, so fast-moving near objects don't tear away from their depth (game profile).
     */
    val warpDepth: Boolean = false,
)

/**
 * The HUD look: everything in one [color], large shapes reduced to glowing outlines, thin detail
 * (text) kept solid, fills down to a faint tint. On the see-through glasses black is transparent,
 * so whatever is not outline or text lets the real world through.
 */
data class HudStyle(
    /** ARGB; alpha is ignored. */
    val color: Int,
    /** How much of the original brightness survives as a tint, 0..1. Large light areas (white pages) get none. */
    val fill: Float = 0.06f,
    /** Strength of the soft halo around outlines and text, 0..1. */
    val glow: Float = 0.40f,
    /**
     * Opacity of the fill inside wide neutral strokes (headlines, big digits, but also thick icon
     * glyphs and rings), 0..1. 0 leaves them as outlines; 1 fills them solid.
     */
    val stroke: Float = 0.25f,
    /** Debug: show the foreground/background polarity map instead of the HUD. */
    val debugPolarity: Boolean = false,
)

/**
 * The glasses-side video surface. ExoPlayer decodes into a [SurfaceTexture] (an external OES
 * texture) and every frame is drawn twice, once into each half of the 3D SBS canvas: the left eye's
 * part of the source into the left viewport, the right eye's into the right one, each letterboxed to
 * its own aspect ratio. Mono sources get the same full frame in both eyes. Rendering only happens
 * when the decoder delivers a frame or [frame] changes; a new depth map is uploaded at once and
 * shows with the next frame, or is drawn on its own when no frame follows ([onDepthResult]).
 *
 * Immersive 3D (2D → stereo): whenever [depth] is idle, the current frame is drawn small into an
 * offscreen buffer at the model's input size, read back and handed to it. Each finished depth map
 * is uploaded as a texture, and each eye is drawn by a view-synthesis shader that, for every output
 * pixel, finds which picture column lands there once every column is shifted by its depth, and
 * keeps the nearest one where several do (that is what makes foreground occlude background).
 * See docs/SPACEWALKER-3D-NOTES.md for where the approach comes from.
 */
class StereoView(context: Context) : GLSurfaceView(context), Unseen.Drawer {

    /** Called on the main thread with the decoder's surface once GL is up, and again if the context is recreated. */
    var onSurface: ((Surface) -> Unit)? = null

    /**
     * Buffer size of the input surface, for producers that don't set one themselves (a virtual
     * display renders at whatever size its surface has). Set before the view is attached.
     */
    var bufferSize: android.util.Size? = null

    /** What to draw; null draws black (size not known yet). */
    @Volatile var frame: StereoFrame? = null
        set(value) {
            if (field == value) return
            field = value
            requestRender()
        }

    /** Depth source for Immersive 3D; owned by the session, may change or go null at any time. */
    @Volatile var depth: DepthEngine? = null
        set(value) {
            if (field === value) return
            field = value
            value?.onResult = ::onDepthResult
            value?.onIdle = ::onDepthIdle
            requestRender()
        }

    /**
     * A new depth map, on a depth thread. It used to redraw the whole frame: with a
     * 30 fps clip and depth at ~24 maps/s, that is ~54 draws/s instead of 30, and every extra one
     * runs the guide and both eye passes again on the GPU the model also uses. Now the GL thread
     * only uploads the map and offers the model its next input; the next picture frame shows the
     * map. Only if no picture frame is drawn within about one frame interval (a still desktop) is
     * the frame redrawn for it.
     */
    private fun onDepthResult() {
        if (StereoDebug.depthRedraw) { requestRender(); return }
        queueEvent {
            if (!renderer.depthArrived()) { requestRender(); return@queueEvent }
            val drawn = renderer.draws
            pollTimer.postDelayed({ if (renderer.draws == drawn) requestRender() }, renderer.redrawDelayMs())
        }
    }

    /**
     * The engine can take a new input before its last map is published: offer the
     * current picture at once, as a draw would (not while a newer one waits; its draw offers it).
     */
    private fun onDepthIdle() {
        queueEvent { renderer.depthArrived() }
    }

    private val renderer = Renderer()

    /**
     * One eye's width/height on the physical panel. Usually equal to the surface's, but after a
     * display re-plug HyperOS has been seen composing the 3840x1200 glasses at 3840x2160 and
     * scaling the result, which would squash every picture; letterboxing against the panel's own
     * mode keeps the aspect right either way. 0 = unknown, fall back to the surface.
     */
    @Volatile private var panelEyeAspect = 0f

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        panelEyeAspect = display?.mode?.let { it.physicalWidth / 2f / it.physicalHeight } ?: 0f
    }

    /** Width/height of the whole panel, for single-view (HUD) drawing. */
    private val panelAspect get() = panelEyeAspect * 2f

    init {
        setEGLContextClientVersion(3)
        // RGB888 like the default config, without its 16-bit depth buffer: nothing here depth-tests,
        // and at 3840x1200 that buffer is 9 MB the GPU would allocate and clear for nothing.
        setEGLConfigChooser(8, 8, 8, 0, 0, 0)
        preserveEGLContextOnPause = true
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    /** Nobody sees the picture (#259): no depth, and a virtual display's frames are drawn seldom. */
    @Volatile private var resting = false

    override fun onAttachedToWindow() { super.onAttachedToWindow(); Unseen.join(this) }
    override fun onDetachedFromWindow() { Unseen.leave(this); resting = false; super.onDetachedFromWindow() }
    override val canDraw get() = holder.surface.isValid

    override fun rest() { resting = true }
    override fun wake() { renderer.woken = true; resting = false; requestRender() }

    /**
     * A frame came in. At rest, a virtual display's are taken now and then only. A film's all are: its
     * decoder waits for the surface, and the film would stop.
     */
    private fun onPicture() {
        if (!resting || bufferSize == null) requestRender()
        else if (restDraw.compareAndSet(false, true)) pollTimer.postDelayed({ restDraw.set(false); requestRender() }, Unseen.DRAW_MS)
    }
    private val restDraw = java.util.concurrent.atomic.AtomicBoolean()

    /**
     * Main thread, when the view goes away: frees the decoder surface and the depth engine, if a
     * readback still holds it (the engine may go on to another view). The GL objects die with the context.
     * The view is not used again afterwards: it would hand back every input it takes.
     */
    fun release(): Surface? {
        renderer.abandonPending()
        return renderer.releaseSurface()
    }

    /** Attribute and uniform handles of one linked program. */
    private class Program(vs: String, fs: String) {
        val id = linkProgram(vs, fs)
        val aPos = GLES20.glGetAttribLocation(id, "aPos")
        val uScale = GLES20.glGetUniformLocation(id, "uScale")
        val uCrop = GLES20.glGetUniformLocation(id, "uCrop")
        val uSt = GLES20.glGetUniformLocation(id, "uSt")
        val uHdr = GLES20.glGetUniformLocation(id, "uHdr")
        val uPeak = GLES20.glGetUniformLocation(id, "uPeakNits")
        val uDepth = GLES20.glGetUniformLocation(id, "uDepth")
        val uShift = GLES20.glGetUniformLocation(id, "uShift")
        val uShowDepth = GLES20.glGetUniformLocation(id, "uShowDepth")
        val uTaps = GLES20.glGetUniformLocation(id, "uTaps")
        val uTexel = GLES20.glGetUniformLocation(id, "uTexel")
        val uInk = GLES20.glGetUniformLocation(id, "uInk")
        val uColor = GLES20.glGetUniformLocation(id, "uColor")
        val uFill = GLES20.glGetUniformLocation(id, "uFill")
        val uGlow = GLES20.glGetUniformLocation(id, "uGlow")
        val uStroke = GLES20.glGetUniformLocation(id, "uStroke")
        val uBg = GLES20.glGetUniformLocation(id, "uBg")
        val uOutSize = GLES20.glGetUniformLocation(id, "uOutSize")
        val uDebug = GLES20.glGetUniformLocation(id, "uDebug")
        val uPol = GLES20.glGetUniformLocation(id, "uPol")
        val uLocal = GLES20.glGetUniformLocation(id, "uLocal")
        val uSrc = GLES20.glGetUniformLocation(id, "uSrc")
        val uCur = GLES20.glGetUniformLocation(id, "uCur")
        val uPrev = GLES20.glGetUniformLocation(id, "uPrev")
        val uMotion = GLES20.glGetUniformLocation(id, "uMotion")
        val uPin = GLES20.glGetUniformLocation(id, "uPin")
        val uPinView = GLES20.glGetUniformLocation(id, "uPinView")
        val uKey = GLES20.glGetUniformLocation(id, "uKey")
        val uFlow = GLES20.glGetUniformLocation(id, "uFlow")
        val uWarp = GLES20.glGetUniformLocation(id, "uWarp")
        val uFlowRange = GLES20.glGetUniformLocation(id, "uFlowRange")
    }

    private inner class Renderer : GLSurfaceView.Renderer {
        @Volatile private var texture: SurfaceTexture? = null
        @Volatile private var surface: Surface? = null
        private val stMatrix = FloatArray(16)
        private var width = 0
        private var height = 0
        private lateinit var plain: Program
        private lateinit var immersive: Program
        private lateinit var depthGuide: Program
        private lateinit var motionPass: Program
        private lateinit var pinMaskPass: Program
        private lateinit var flowPass: Program
        private lateinit var hudInk: Program
        private lateinit var hudComposite: Program
        private lateinit var hudPolarity: Program
        private lateinit var hudSmall: Program
        private lateinit var hudLocal: Program
        private lateinit var hudCopy: Program

        // HUD state, GL-thread only: the ink pass renders into this offscreen buffer at output size,
        // after a small copy of the picture (1/8 size, mipmapped) gives the background brightness
        // and, in two more buffers of that size, which side is foreground where.
        private var inkFbo = 0
        private var inkTex = 0
        private var inkW = 0
        private var inkH = 0
        private var bgFbo = 0
        private var bgTex = 0
        private var bgW = 0
        private var bgH = 0
        private var polFbo = 0
        private var polTex = 0
        private var localFbo = 0
        private var localTex = 0
        // Issue #3: the picture copied once per frame into a 2D texture at its own size, with its
        // luma in A, so the ink pass's 49 reads per pixel are plain 2D reads.
        private var srcFbo = 0
        private var srcTex = 0
        private var srcW = 0
        private var srcH = 0
        private val quad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }

        // Immersive 3D state, all GL-thread only.
        private var fbo = 0
        private var fboTex = 0
        private var fboW = 0
        private var fboH = 0
        private var depthTex = 0
        private var depthW = 0
        private var depthH = 0
        private var hasDepth = false
        // Static-overlay detection for the game profile: picture thumbnails and a motion map, each a
        // ping-pong pair at MOTION_W x MOTION_H.
        private val motion = MotionMaps()
        private var lastMotionFrame = -1L
        private var lastFlowKey = -1L

        // The depth map refined against the picture at (up to) 1280 wide, redrawn every frame.
        private var guideFbo = 0
        private var guideTex = 0
        private var guideW = 0
        private var guideH = 0
        private var lastEngine: DepthEngine? = null
        private var lastOfferedFrame = -1L
        // Asynchronous readback of the depth input: glReadPixels into a pixel buffer object returns
        // at once; a fence tells a later frame when the copy is done, and only then is it mapped.
        // A synchronous glReadPixels stalled the GPU and cost a 60 fps picture ~10 fps.
        private var pbo = 0
        private var pboSize = 0
        // A readback holds its engine (acquireInput set it busy) until it is handed over with submit()
        // or cancel(): whoever drops one must cancel it, or the engine takes no input again. Set and
        // collected on the GL thread; release() may take it on the main thread, so whoever takes it
        // out of here first settles it.
        private val pending = AtomicReference<Pending?>(null)
        @Volatile private var released = false
        // The model's input prepared on the GPU (FRAGMENT_PREP into a float target), so
        // the depth thread copies it in one go instead of normalising every pixel. Null until this
        // context has been checked; false where float targets don't work (the RGBA path stays).
        private var prepOk: Boolean? = null
        private var prepProgram = 0
        /** FRAGMENT_PREP's uniforms (uSrc, uSize, uRowTexels, uPlanar, uMean, uInvStd) and aPos, looked up once per context. */
        private val prepLoc = IntArray(7)
        private var prepFbo = 0
        private var prepTex = 0
        private var prepW = 0
        private var prepH = 0
        private val lag = LagStats()

        /** The sets built in this context, and whether they can be used. GL thread. */
        private val shaders = java.util.EnumMap<ShaderSet, Boolean>(ShaderSet::class.java)

        /** Whether the programs of [set] can be used; builds them the first time. GL thread. */
        private fun ready(set: ShaderSet): Boolean = shaders[set] ?: build(set).also { shaders[set] = it }

        private fun build(set: ShaderSet): Boolean {
            val t = System.nanoTime()
            var programs = 0
            fun program(vs: String, fs: String): Program { programs++; return Program(vs, if (ShaderSets.failing == set) FRAGMENT_BROKEN else fs) }
            val log = (context.applicationContext as? dev.nargarnd.xrbuddy.XrBuddyApp)?.log
            return try {
                when (set) {
                    ShaderSet.Plain -> plain = program(VERTEX, FRAGMENT_PLAIN)
                    ShaderSet.Depth -> {
                        immersive = program(VERTEX_PICTURE, FRAGMENT_IMMERSIVE)
                        depthGuide = program(VERTEX_PICTURE, FRAGMENT_DEPTH_GUIDE)
                        motionPass = program(VERTEX_SCREEN, FRAGMENT_MOTION)
                        pinMaskPass = program(VERTEX_SCREEN, FRAGMENT_PIN_MASK)
                        flowPass = program(VERTEX_SCREEN, FRAGMENT_FLOW)
                    }
                    ShaderSet.Hud -> {
                        hudInk = program(VERTEX_PICTURE, FRAGMENT_HUD_INK)
                        hudComposite = program(VERTEX_SCREEN, FRAGMENT_HUD_COMPOSITE)
                        hudPolarity = program(VERTEX_SCREEN, FRAGMENT_HUD_POLARITY)
                        hudSmall = program(VERTEX, FRAGMENT_HUD_SMALL)
                        hudLocal = program(VERTEX_SCREEN, FRAGMENT_HUD_LOCAL)
                        hudCopy = program(VERTEX_PICTURE, FRAGMENT_HUD_COPY)
                    }
                }
                log?.log("shaders: " + ShaderSets.built(set, programs, System.nanoTime() - t))
                true
            } catch (e: IllegalStateException) { // compile or link failed (linkProgram's checks)
                log?.log("shaders: " + ShaderSets.failed(set, programs, e.message) + if (set == ShaderSet.Plain) "; the picture stays black" else "; the plain picture shows instead")
                false
            }
        }

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            // For the device report (#196): the GPU and its driver, which the depth model runs on too.
            if (dev.nargarnd.xrbuddy.media.depth.DepthPerf.glRenderer == null) {
                dev.nargarnd.xrbuddy.media.depth.DepthPerf.glRenderer = "${GLES20.glGetString(GLES20.GL_RENDERER)}, ${GLES20.glGetString(GLES20.GL_VERSION)}"
            }
            // Only what this view shows: a mode chosen later builds its programs at its first frame (#262).
            shaders.clear()
            ready(ShaderSet.Plain)
            frame?.let { if (it.hud != null) ready(ShaderSet.Hud) else if (it.immersive > 0f) ready(ShaderSet.Depth) }

            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, ids[0])
            linearClamp(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)

            // GL objects of a previous context are gone; recreate lazily.
            fbo = 0; fboTex = 0; fboW = 0; fboH = 0
            // A readback of the old context never completes: free its engine (its fence died with that context).
            pending.getAndSet(null)?.let { freeEngine(it, "the GL context was recreated") }
            pbo = 0; pboSize = 0
            prepOk = null; prepProgram = 0; prepFbo = 0; prepTex = 0; prepW = 0; prepH = 0
            depthTex = 0; depthW = 0; depthH = 0; hasDepth = false
            guideFbo = 0; guideTex = 0; guideW = 0; guideH = 0
            motion.reset()
            inkFbo = 0; inkTex = 0; inkW = 0; inkH = 0
            bgFbo = 0; bgTex = 0; bgW = 0; bgH = 0
            polFbo = 0; polTex = 0
            localFbo = 0; localTex = 0
            srcFbo = 0; srcTex = 0; srcW = 0; srcH = 0

            // A new context (first start, or the old one was lost) needs a new decoder surface.
            releaseSurface()
            val st = SurfaceTexture(ids[0]).apply {
                // On the poll thread, not the main one: a busy phone UI there would set the flag late
                // (depthArrived would offer an older picture) and hold back the draw.
                setOnFrameAvailableListener({ pictureWaiting = true; onPicture() }, pollTimer)
                bufferSize?.let { setDefaultBufferSize(it.width, it.height) }
            }
            val s = Surface(st)
            texture = st
            surface = s
            post { if (surface === s) onSurface?.invoke(s) }
        }

        override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
            width = w
            height = h
        }

        /** Frames drawn so far; read off the GL thread by [onDepthResult]'s fallback. */
        @Volatile var draws = 0L
            private set

        /** The picture's last frame interval (ns, from its timestamps), 0 until two frames came. */
        @Volatile private var frameIntervalNs = 0L
        private var lastPictureTime = 0L

        /** How long a new depth map waits for the next picture frame before it is drawn on its own. */
        fun redrawDelayMs(): Long = (frameIntervalNs * 5 / 4 / 1_000_000L).coerceIn(MIN_REDRAW_DELAY_MS, MAX_REDRAW_DELAY_MS)

        /**
         * GL thread, for [onDepthResult]: uploads the new map and, as a draw would, offers the engine
         * the current picture, without drawing. Not while a newer picture waits: the draw it asked
         * for comes in a moment and offers that one (offering the older one made depth a frame
         * staler). False when the next draw has to sort things out itself (no picture yet, or the
         * engine changed since the last draw).
         */
        fun depthArrived(): Boolean {
            // Queued events also run while the surface is gone, with no context current: every GL
            // call is then a no-op, and an offer would leave a fence of 0 that never signals. The
            // map stays in the engine for the first draw after the surface returns.
            if (EGL14.eglGetCurrentContext() == EGL14.EGL_NO_CONTEXT) return false
            val st = texture ?: return false
            val f = frame ?: return false
            val engine = depth?.takeIf { f.immersive > 0f && shaders[ShaderSet.Depth] == true } ?: return false
            if (engine !== lastEngine) return false
            feedDepth(engine, f, st.timestamp, offer = !pictureWaiting)
            return true
        }

        /** A picture frame has come and isn't latched yet (set by the SurfaceTexture's listener). */
        @Volatile var pictureWaiting = false

        /** The view rested and draws again: what the depth model knew is from another picture. */
        @Volatile var woken = false
        /** GL thread: since [woken], no picture was drawn that is all new. */
        private var stale = false

        override fun onDrawFrame(gl: GL10?) {
            if (woken) {
                woken = false; stale = true
                hasDepth = false; lastOfferedFrame = -1L; motion.keyCur = -1
                lastEngine?.reset()
            }
            draw()
            // With AI 3D, the picture is whole with its first depth map.
            if (stale && (lastEngine?.ready != true || hasDepth)) { stale = false; Unseen.fresh(this@StereoView) }
        }

        /** Takes the next frame; after a rest, the frames that waited too, so that the newest is the one shown. */
        private fun latch(st: SurfaceTexture) {
            var left = if (resting || stale) MAX_WAITING else 1
            do { val before = st.timestamp; st.updateTexImage() } while (--left > 0 && st.timestamp != before)
        }

        private fun draw() {
            val st = texture ?: return
            // Throws once release() has run on the main thread; the view is going away then anyway.
            pictureWaiting = false
            if (runCatching { latch(st); st.getTransformMatrix(stMatrix) }.isFailure) return
            draws++
            if (st.timestamp != lastPictureTime) {
                if (lastPictureTime != 0L && st.timestamp > lastPictureTime) frameIntervalNs = st.timestamp - lastPictureTime
                lastPictureTime = st.timestamp
            }
            val f = frame
            // Without its programs the model has nothing to work for: the picture stays flat.
            val engine = depth?.takeIf { f != null && f.hud == null && f.immersive > 0f && ready(ShaderSet.Plain) && ready(ShaderSet.Depth) }
            if (engine !== lastEngine) { lastEngine = engine; hasDepth = false; lastOfferedFrame = -1L; dropPending(); motion.keyCur = -1 }
            if (engine != null && f != null) feedDepth(engine, f, st.timestamp)
            if (f != null) lag.frame(st.timestamp, depthOn = engine != null && hasDepth)?.let { android.util.Log.i(AppLog.TAG, it) }

            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glViewport(0, 0, width, height)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            if (f == null || width <= 1 || height <= 0 || f.eyeAspect <= 0f) return
            if (!ready(ShaderSet.Plain)) return
            f.hud?.let { if (ready(ShaderSet.Hud)) drawHud(f, it) else drawWhole(f); return }

            // Not told by comparing programs: a view without AI 3D never builds that one.
            val deep = engine != null && hasDepth
            val p = if (deep) immersive else plain
            if (deep) {
                val pin = f.pinStatic || StereoDebug.forcePin
                val newFrame = st.timestamp != lastMotionFrame
                if ((pin || warps(f)) && newFrame) { updateMotion(f, mask = pin); lastMotionFrame = st.timestamp }
                // Again for a new depth map too: the flow runs from its frame.
                val key = if (motion.keyCur >= 0) motion.keyTime[motion.keyCur] else -1L
                if (warps(f) && key >= 0 && (newFrame || key != lastFlowKey)) { updateFlow(); lastFlowKey = key }
                guideDepth(f)
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                GLES20.glViewport(0, 0, width, height)
            }
            use(p, f)
            if (deep) {
                GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, guideTex)
                GLES20.glUniform1i(p.uDepth, 1)
                GLES20.glUniform1i(p.uShowDepth, if (f.showDepth) 1 else 0)
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            }

            // Letterbox one eye's picture into one eye's viewport, then zoom (the clip space crops the overflow).
            val eyeW = width / 2
            val viewAspect = panelEyeAspect.takeIf { it > 0f } ?: (eyeW.toFloat() / height)
            val sx = if (f.eyeAspect > viewAspect) 1f else f.eyeAspect / viewAspect
            val sy = if (f.eyeAspect > viewAspect) viewAspect / f.eyeAspect else 1f
            GLES20.glUniform2f(p.uScale, sx * f.zoom, sy * f.zoom)

            for (eye in 0..1) {
                // Source rect in texture space (origin bottom-left): u0, v0, du, dv.
                when (f.layout) {
                    EyeLayout.SideBySide -> GLES20.glUniform4f(p.uCrop, 0.5f * eye, 0f, 0.5f, 1f)
                    EyeLayout.TopBottom -> GLES20.glUniform4f(p.uCrop, 0f, 0.5f - 0.5f * eye, 1f, 0.5f) // top half = left eye
                    EyeLayout.Mono -> GLES20.glUniform4f(p.uCrop, 0f, 0f, 1f, 1f)
                }
                // Left eye: near points move right, right eye: left; crossed disparity puts them in front of the screen.
                if (deep) {
                    GLES20.glUniform1f(p.uShift, if (eye == 0) f.immersive else -f.immersive)
                    // One tap per tapStep screen pixels across the ±shift window: the full 32 only
                    // at Strong; fewer taps at weaker settings cost the GPU (and the depth model) less.
                    val reachPx = f.immersive * eyeW * sx * f.zoom
                    GLES20.glUniform1i(p.uTaps, (2f * reachPx / StereoDebug.tapStep + 1f).toInt().coerceIn(8, MAX_TAPS))
                }
                GLES20.glViewport(eye * eyeW, 0, eyeW, height)
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            }
            GLES20.glDisableVertexAttribArray(p.aPos)
        }

        /** The plain picture in one view over the whole surface, letterboxed to the panel: HUD without its programs. */
        private fun drawWhole(f: StereoFrame) {
            val viewAspect = panelAspect.takeIf { it > 0f } ?: (width.toFloat() / height)
            use(plain, f)
            GLES20.glUniform2f(plain.uScale, (if (f.eyeAspect > viewAspect) 1f else f.eyeAspect / viewAspect) * f.zoom, (if (f.eyeAspect > viewAspect) viewAspect / f.eyeAspect else 1f) * f.zoom)
            GLES20.glUniform4f(plain.uCrop, 0f, 0f, 1f, 1f)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(plain.aPos)
        }

        private fun use(p: Program, f: StereoFrame) {
            GLES20.glUseProgram(p.id)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glUniformMatrix4fv(p.uSt, 1, false, stMatrix, 0)
            GLES20.glUniform1i(p.uHdr, f.hdr.ordinal)
            GLES20.glUniform1f(p.uPeak, f.peakNits)
            GLES20.glEnableVertexAttribArray(p.aPos)
            GLES20.glVertexAttribPointer(p.aPos, 2, GLES20.GL_FLOAT, false, 0, quad)
        }

        /**
         * HUD: one view over the whole surface, letterboxed to the panel. Pass 1 writes "ink" (how
         * much each pixel stands out from its surroundings) plus its brightness into an offscreen
         * buffer; pass 2 turns that into neon: ink as solid colour, a blurred copy of it as glow,
         * and the brightness as a faint tint.
         */
        private fun drawHud(f: StereoFrame, style: HudStyle) {
            val viewAspect = panelAspect.takeIf { it > 0f } ?: (width.toFloat() / height)
            val sx = if (f.eyeAspect > viewAspect) 1f else f.eyeAspect / viewAspect
            val sy = if (f.eyeAspect > viewAspect) viewAspect / f.eyeAspect else 1f

            // Pass 0: the picture at 1/8 size, same placement, mipmapped, with the mean brightness
            // of each 8 px square in its alpha. Passes 0a and 0b read it to tell what the
            // background around each point is.
            val src = bufferSize
            ensureBgFbo(maxOf(1, width / 8), maxOf(1, height / 8))
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, bgFbo)
            GLES20.glViewport(0, 0, bgW, bgH)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            use(hudSmall, f)
            GLES20.glUniform2f(hudSmall.uScale, sx * f.zoom, sy * f.zoom)
            GLES20.glUniform4f(hudSmall.uCrop, 0f, 0f, 1f, 1f)
            GLES20.glUniform2f(hudSmall.uTexel, 1f / (src?.width ?: width), 1f / (src?.height ?: height))
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(hudSmall.aPos)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, bgTex)
            GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)

            // Pass 0a, at the same small size: lines of text on a filled shape (a button's label),
            // where the shape and not the page around it is the background.
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, localFbo)
            GLES20.glViewport(0, 0, bgW, bgH)
            GLES20.glUseProgram(hudLocal.id)
            GLES20.glUniform1i(hudLocal.uBg, 0)
            GLES20.glUniform2f(hudLocal.uTexel, 1f / bgW, 1f / bgH)
            GLES20.glEnableVertexAttribArray(hudLocal.aPos)
            GLES20.glVertexAttribPointer(hudLocal.aPos, 2, GLES20.GL_FLOAT, false, 0, quad)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(hudLocal.aPos)

            // Pass 0b, at the same small size: foreground polarity by majority vote, where a large
            // light area (a white page) is the background, which gets no tint, and the labels of
            // pass 0a spread to their full extent.
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, polFbo)
            GLES20.glViewport(0, 0, bgW, bgH)
            GLES20.glUseProgram(hudPolarity.id)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, localTex)
            GLES20.glUniform1i(hudPolarity.uLocal, 1)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, bgTex)
            GLES20.glUniform1i(hudPolarity.uBg, 0)
            GLES20.glUniform2f(hudPolarity.uTexel, 1f / bgW, 1f / bgH)
            GLES20.glEnableVertexAttribArray(hudPolarity.aPos)
            GLES20.glVertexAttribPointer(hudPolarity.aPos, 2, GLES20.GL_FLOAT, false, 0, quad)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(hudPolarity.aPos)

            // Pass 0c: the picture, once, into a 2D texture at its own size with its luma in A.
            val sw = src?.width ?: width
            val sh = src?.height ?: height
            ensureSrcFbo(sw, sh)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, srcFbo)
            GLES20.glViewport(0, 0, sw, sh)
            // Every texel is drawn: the last frame's copy needn't be loaded into tile memory.
            GLES30.glInvalidateFramebuffer(GLES20.GL_FRAMEBUFFER, 1, intArrayOf(GLES20.GL_COLOR_ATTACHMENT0), 0)
            use(hudCopy, f)
            GLES20.glUniform2f(hudCopy.uScale, 1f, 1f)
            GLES20.glUniform4f(hudCopy.uCrop, 0f, 0f, 1f, 1f)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(hudCopy.aPos)

            // Pass 1: ink, from that copy.
            ensureInkFbo(width, height)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, inkFbo)
            GLES20.glViewport(0, 0, width, height)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            use(hudInk, f)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, polTex)
            GLES20.glUniform1i(hudInk.uPol, 1)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, srcTex)
            GLES20.glUniform1i(hudInk.uSrc, 2)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glUniform2f(hudInk.uOutSize, width.toFloat(), height.toFloat())
            GLES20.glUniform2f(hudInk.uScale, sx * f.zoom, sy * f.zoom)
            GLES20.glUniform4f(hudInk.uCrop, 0f, 0f, 1f, 1f)
            GLES20.glUniform2f(hudInk.uTexel, 1f / (src?.width ?: width), 1f / (src?.height ?: height))
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(hudInk.aPos)

            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glViewport(0, 0, width, height)
            GLES20.glUseProgram(hudComposite.id)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, inkTex)
            // The glow reads blurred ink from the mip levels.
            GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
            GLES20.glUniform1i(hudComposite.uInk, 0)
            val c = style.color
            GLES20.glUniform3f(hudComposite.uColor, ((c shr 16) and 0xff) / 255f, ((c shr 8) and 0xff) / 255f, (c and 0xff) / 255f)
            GLES20.glUniform1f(hudComposite.uFill, style.fill)
            GLES20.glUniform1f(hudComposite.uGlow, style.glow)
            GLES20.glUniform1f(hudComposite.uStroke, style.stroke)
            GLES20.glUniform2f(hudComposite.uTexel, 1f / width, 1f / height)
            GLES20.glUniform1i(hudComposite.uDebug, if (style.debugPolarity) 1 else 0)
            GLES20.glEnableVertexAttribArray(hudComposite.aPos)
            GLES20.glVertexAttribPointer(hudComposite.aPos, 2, GLES20.GL_FLOAT, false, 0, quad)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(hudComposite.aPos)
        }

        private fun ensureBgFbo(w: Int, h: Int) {
            if (bgFbo != 0 && w == bgW && h == bgH) return
            if (bgTex == 0) {
                bgTex = genTexture2D()
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR)
            }
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, bgTex)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            if (bgFbo == 0) bgFbo = IntArray(1).also { GLES20.glGenFramebuffers(1, it, 0) }[0]
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, bgFbo)
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, bgTex, 0)
            // The polarity map has the same size; plain linear filtering, read smoothly by the ink pass.
            if (polTex == 0) polTex = genTexture2D()
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, polTex)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            if (polFbo == 0) polFbo = IntArray(1).also { GLES20.glGenFramebuffers(1, it, 0) }[0]
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, polFbo)
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, polTex, 0)
            // So has the map of labels that the polarity pass reads.
            if (localTex == 0) localTex = genTexture2D()
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, localTex)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            if (localFbo == 0) localFbo = IntArray(1).also { GLES20.glGenFramebuffers(1, it, 0) }[0]
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, localFbo)
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, localTex, 0)
            bgW = w; bgH = h
        }

        private fun ensureSrcFbo(w: Int, h: Int) {
            if (srcFbo != 0 && w == srcW && h == srcH) return
            if (srcTex == 0) srcTex = genTexture2D()
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, srcTex)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            if (srcFbo == 0) srcFbo = IntArray(1).also { GLES20.glGenFramebuffers(1, it, 0) }[0]
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, srcFbo)
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, srcTex, 0)
            srcW = w; srcH = h
        }

        private fun ensureInkFbo(w: Int, h: Int) {
            if (inkFbo != 0 && w == inkW && h == inkH) return
            if (inkTex == 0) {
                inkTex = genTexture2D()
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR)
            }
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, inkTex)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            if (inkFbo == 0) inkFbo = IntArray(1).also { GLES20.glGenFramebuffers(1, it, 0) }[0]
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, inkFbo)
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, inkTex, 0)
            inkW = w; inkH = h
        }

        /** Renders the model's depth map, upsampled against the current picture, into [guideTex]. */
        private fun guideDepth(f: StereoFrame) {
            // The decoder's size is not known here for video; the picture's aspect is enough.
            val w = minOf(bufferSize?.width ?: 1280, 1280)
            ensureGuideFbo(w, maxOf(1, (w / f.eyeAspect).toInt()))
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, guideFbo)
            GLES20.glViewport(0, 0, guideW, guideH)
            use(depthGuide, f)
            GLES20.glUniform2f(depthGuide.uScale, 1f, 1f)
            GLES20.glUniform4f(depthGuide.uCrop, 0f, 0f, 1f, 1f)
            GLES20.glUniform2f(depthGuide.uTexel, 1f / depthW, 1f / depthH)
            GLES20.glUniform1i(depthGuide.uDebug, if (StereoDebug.guide && f.refine) 0 else 1)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, depthTex)
            GLES20.glUniform1i(depthGuide.uDepth, 1)
            val pin = (f.pinStatic || StereoDebug.forcePin) && motion.ready
            GLES20.glUniform1i(depthGuide.uPin, if (pin) 1 else 0)
            GLES20.glUniform1i(depthGuide.uPinView, StereoDebug.pinView)
            // Always a 2D texture on unit 2: left at its default, uMotion would share unit 0 with the
            // external video sampler, and two sampler types on one unit fail the whole draw.
            GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, if (pin) motion.maskTex else depthTex)
            GLES20.glUniform1i(depthGuide.uMotion, 2)
            // Same for the flow on unit 3.
            val warp = warps(f) && motion.keyCur >= 0 && motion.flowFbo != 0
            GLES20.glUniform1i(depthGuide.uWarp, if (warp) 1 else 0)
            GLES20.glUniform2f(depthGuide.uFlowRange, FLOW_RX.toFloat() / MOTION_W, FLOW_RY.toFloat() / MOTION_H)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE3)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, if (warp) motion.flowTex else depthTex)
            GLES20.glUniform1i(depthGuide.uFlow, 3)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(depthGuide.aPos)
        }

        private fun warps(f: StereoFrame) = StereoDebug.warp ?: f.warpDepth

        /** Draws the current picture into a MOTION_W x MOTION_H thumbnail target. */
        private fun drawThumb(f: StereoFrame, target: Int) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, target)
            GLES20.glViewport(0, 0, MOTION_W, MOTION_H)
            use(plain, f)
            GLES20.glUniform2f(plain.uScale, 1f, 1f)
            GLES20.glUniform4f(plain.uCrop, 0f, 0f, 1f, 1f)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(plain.aPos)
        }

        /**
         * New picture frame, game profile: draw a thumbnail, then fold |thumbnail - previous| into the
         * motion map's running average (mipmapped: its top level is the whole picture's motion), and
         * with [mask] update the pin mask.
         */
        private fun updateMotion(f: StereoFrame, mask: Boolean) {
            motion.ensure()
            val next = 1 - motion.cur
            drawThumb(f, motion.thumbFbo[next])

            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, motion.motionFbo[next])
            GLES20.glUseProgram(motionPass.id)
            GLES20.glUniform2f(motionPass.uTexel, 1f / MOTION_W, 1f / MOTION_H)
            val units = listOf(motionPass.uCur to motion.thumbTex[next], motionPass.uPrev to motion.thumbTex[motion.cur], motionPass.uMotion to motion.motionTex[motion.cur])
            units.forEachIndexed { i, (loc, tex) ->
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + i)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
                GLES20.glUniform1i(loc, i)
            }
            GLES20.glEnableVertexAttribArray(motionPass.aPos)
            GLES20.glVertexAttribPointer(motionPass.aPos, 2, GLES20.GL_FLOAT, false, 0, quad)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(motionPass.aPos)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, motion.motionTex[next])
            GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
            motion.cur = next
            motion.frames++
            if (!mask) return

            // Pin mask: an overlay's still, detailed edges plus the still area they enclose.
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, motion.maskFbo)
            GLES20.glUseProgram(pinMaskPass.id)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, motion.motionTex[next])
            GLES20.glUniform1i(pinMaskPass.uMotion, 0)
            GLES20.glUniform2f(pinMaskPass.uTexel, 1f / MOTION_W, 1f / MOTION_H)
            GLES20.glEnableVertexAttribArray(pinMaskPass.aPos)
            GLES20.glVertexAttribPointer(pinMaskPass.aPos, 2, GLES20.GL_FLOAT, false, 0, quad)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(pinMaskPass.aPos)
        }

        /** Block motion from the thumbnail of the depth map's frame to the current one (FRAGMENT_FLOW). */
        private fun updateFlow() {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, motion.flowFbo)
            GLES20.glViewport(0, 0, FLOW_W, FLOW_H)
            GLES20.glUseProgram(flowPass.id)
            GLES20.glUniform2f(flowPass.uTexel, 1f / MOTION_W, 1f / MOTION_H)
            val units = listOf(flowPass.uCur to motion.thumbTex[motion.cur], flowPass.uKey to motion.keyTex[motion.keyCur])
            units.forEachIndexed { i, (loc, tex) ->
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + i)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
                GLES20.glUniform1i(loc, i)
            }
            GLES20.glEnableVertexAttribArray(flowPass.aPos)
            GLES20.glVertexAttribPointer(flowPass.aPos, 2, GLES20.GL_FLOAT, false, 0, quad)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(flowPass.aPos)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        }

        private fun ensureGuideFbo(w: Int, h: Int) {
            if (guideFbo != 0 && w == guideW && h == guideH) return
            if (guideTex == 0) guideTex = genTexture2D()
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, guideTex)
            GLES30.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES30.GL_R8, w, h, 0, GLES30.GL_RED, GLES20.GL_UNSIGNED_BYTE, null)
            if (guideFbo == 0) guideFbo = IntArray(1).also { GLES20.glGenFramebuffers(1, it, 0) }[0]
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, guideFbo)
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, guideTex, 0)
            guideW = w; guideH = h
        }

        /**
         * Uploads a finished depth map, and hands the engine the current frame if it is idle and the
         * frame is new. Without [offer], only the upload (and a finished readback).
         */
        private fun feedDepth(engine: DepthEngine, f: StereoFrame, frameTime: Long, offer: Boolean = true) {
            engine.poll()?.let { m ->
                if (depthTex == 0) depthTex = genTexture2D()
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, depthTex)
                GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
                if (m.width != depthW || m.height != depthH) {
                    GLES30.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES30.GL_R8, m.width, m.height, 0, GLES30.GL_RED, GLES20.GL_UNSIGNED_BYTE, m.bytes)
                    depthW = m.width; depthH = m.height
                } else {
                    GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, m.width, m.height, GLES30.GL_RED, GLES20.GL_UNSIGNED_BYTE, m.bytes)
                }
                // GL has copied the bytes: the buffer goes back to the engine's pool.
                engine.recycle(m)
                hasDepth = true
                lag.depth(m.sourceTime)
                motion.keyCur = motion.keyTime.indexOf(m.sourceTime).takeIf { motion.keyTex[0] != 0 } ?: -1
            }
            if (!collectPending() || !offer || resting) return
            if (frameTime == lastOfferedFrame || !engine.ready) return
            if (frameTime - lastOfferedFrame < StereoDebug.depthIntervalMs * 1_000_000L) return
            val layout = engine.floatLayout
            val floats = layout != null && StereoDebug.gpuPrep && prepAvailable(engine)
            val buf = engine.acquireInput(floats) ?: return
            lastOfferedFrame = frameTime
            if (warps(f)) {
                // Keep this frame's thumbnail: once its depth arrives, the flow measures from it.
                motion.ensure()
                val slot = (1..motion.keyTex.size).map { (motion.keyNext + it) % motion.keyTex.size }.first { it != motion.keyCur }
                drawThumb(f, motion.keyFbo[slot])
                motion.keyTime[slot] = frameTime
                motion.keyNext = slot
            }
            val w = engine.inputWidth
            val h = engine.inputHeight
            ensureFbo(w, h)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
            GLES20.glViewport(0, 0, w, h)
            use(plain, f)
            GLES20.glUniform2f(plain.uScale, 1f, 1f)
            // The whole picture, upside down so that glReadPixels' first row is the picture's top row.
            GLES20.glUniform4f(plain.uCrop, 0f, 1f, 1f, -1f)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(plain.aPos)
            // Float path: one more pass turns that picture into the model's input tensor.
            if (floats && !drawPrep(w, h, layout!!)) {
                prepOk = false
                engine.note("Depth: GPU preprocessing unavailable (float target incomplete); preparing on the CPU")
                engine.cancel()
                return
            }
            val (readW, readH) = if (floats) prepW to prepH else w to h
            val bytes = readW * readH * if (floats) 16 else 4
            if (pbo == 0) pbo = IntArray(1).also { GLES30.glGenBuffers(1, it, 0) }[0]
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pbo)
            if (pboSize != bytes) {
                GLES30.glBufferData(GLES30.GL_PIXEL_PACK_BUFFER, bytes, null, GLES30.GL_STREAM_READ)
                pboSize = bytes
            }
            if (floats) GLES30.glReadPixels(0, 0, readW, readH, GLES20.GL_RGBA, GLES20.GL_FLOAT, 0)
            else GLES30.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, 0)
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            val fence = GLES30.glFenceSync(GLES30.GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
            // 0: no fence (no context current). Waiting on it would hold the engine busy for good.
            if (fence == 0L) { engine.cancel(); return }
            val p = Pending(fence, buf, bytes, frameTime, engine)
            pending.set(p)
            // The view was released while this frame was drawn: release() may have looked already, and
            // freed the engine if it took this readback. The fence is this thread's to delete either way.
            if (released) {
                if (pending.compareAndSet(p, null)) freeEngine(p, "the view was released")
                GLES30.glDeleteSync(fence)
                return
            }
            GLES20.glFlush()
            pollPending(engine)
        }

        /**
         * Hands a finished readback to its engine. False while the copy is still in flight. Called on
         * every draw, when a depth map arrives and, so as not to wait for the next video frame, every
         * 2 ms on the GL thread.
         */
        private fun collectPending(): Boolean {
            val p = pending.get() ?: return true
            val status = GLES30.glClientWaitSync(p.fence, 0, 0L)
            if (status != GLES30.GL_ALREADY_SIGNALED && status != GLES30.GL_CONDITION_SATISFIED) return false
            GLES30.glDeleteSync(p.fence)
            // release() took it meanwhile and freed the engine: the buffer may already be another view's.
            if (!pending.compareAndSet(p, null)) return true
            val engine = p.engine
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pbo)
            val mapped = GLES30.glMapBufferRange(GLES30.GL_PIXEL_PACK_BUFFER, 0, p.bytes, GLES30.GL_MAP_READ_BIT) as? java.nio.ByteBuffer
            if (mapped != null) {
                p.target.put(mapped.order(java.nio.ByteOrder.nativeOrder()))
                GLES30.glUnmapBuffer(GLES30.GL_PIXEL_PACK_BUFFER)
            }
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            if (mapped != null) engine.submit(p.frameTime) else engine.cancel()
            return true
        }

        /**
         * Looks again in 2 ms. The timer runs on a background thread, not the main one: the phone's UI
         * (the trackpad) runs there, and a busy frame would hold back the depth model's next input.
         */
        private fun pollPending(engine: DepthEngine) {
            pollTimer.postDelayed({
                queueEvent {
                    // No context (the surface is gone): stop; the first draw after it returns collects it.
                    if (EGL14.eglGetCurrentContext() == EGL14.EGL_NO_CONTEXT) return@queueEvent
                    if (pending.get() != null && lastEngine === engine && !collectPending()) pollPending(engine)
                }
            }, 2)
        }

        /** GL thread, when the renderer leaves an engine: the readback in flight is dropped and its engine freed. */
        private fun dropPending() {
            val p = pending.getAndSet(null) ?: return
            GLES30.glDeleteSync(p.fence)
            freeEngine(p, "the renderer left the engine")
        }

        /** Main thread, from [release]: the GL thread won't collect a readback any more. */
        fun abandonPending() {
            released = true
            pending.getAndSet(null)?.let { freeEngine(it, "the view was released") }
        }

        /**
         * The readback's input buffer was never filled (that happens on collecting it), so the
         * engine can take a new input at once, from this renderer or another view's.
         */
        private fun freeEngine(p: Pending, why: String) {
            p.engine.cancel()
            // A closed engine (the session stopped first) takes nothing again; don't say it does.
            p.engine.note("Depth: a readback in flight was dropped ($why)" + if (p.engine.ready) "; the engine takes input again" else "")
        }

        private fun ensureFbo(w: Int, h: Int) {
            if (fbo != 0 && w == fboW && h == fboH) return
            if (fboTex == 0) fboTex = genTexture2D()
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTex)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            if (fbo == 0) fbo = IntArray(1).also { GLES20.glGenFramebuffers(1, it, 0) }[0]
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, fboTex, 0)
            fboW = w; fboH = h
        }

        /**
         * Whether this context can render the model's input as floats: OpenGL ES 3.2, or 3.0/3.1 with
         * EXT_color_buffer_float, and FRAGMENT_PREP compiles. Checked once per context.
         */
        private fun prepAvailable(engine: DepthEngine): Boolean {
            prepOk?.let { return it }
            val version = GLES20.glGetString(GLES20.GL_VERSION).orEmpty()
            val extensions = GLES20.glGetString(GLES20.GL_EXTENSIONS).orEmpty()
            val es32 = Regex("OpenGL ES (\\d+)\\.(\\d+)").find(version)?.destructured?.let { (a, b) -> a.toInt() * 10 + b.toInt() >= 32 } ?: false
            val ok = (es32 || "GL_EXT_color_buffer_float" in extensions) &&
                try {
                    prepProgram = linkProgram(VERTEX_PREP, FRAGMENT_PREP)
                    listOf("uSrc", "uSize", "uRowTexels", "uPlanar", "uMean", "uInvStd").forEachIndexed { i, n ->
                        prepLoc[i] = GLES20.glGetUniformLocation(prepProgram, n)
                    }
                    prepLoc[6] = GLES20.glGetAttribLocation(prepProgram, "aPos")
                    true
                } catch (e: IllegalStateException) { // compile or link failed (linkProgram's checks)
                    engine.note("Depth: GPU preprocessing shader failed: ${e.message}")
                    false
                }
            if (!ok) engine.note("Depth: GPU preprocessing unavailable on '$version'; preparing on the CPU")
            prepOk = ok
            return ok
        }

        /**
         * Renders the model's input tensor from the w x h picture in [fboTex] (row 0 = top) into the
         * RGBA32F target [prepFbo]: each texel holds four consecutive floats of the tensor, so a
         * glReadPixels of it is the tensor itself. False if the float target isn't complete.
         */
        private fun drawPrep(w: Int, h: Int, layout: DepthEngine.FloatLayout): Boolean {
            val (tw, th) = DepthEngine.floatTarget(w, h)
            if (prepFbo == 0 || tw != prepW || th != prepH) {
                if (prepTex == 0) prepTex = IntArray(1).also { GLES20.glGenTextures(1, it, 0) }[0]
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, prepTex)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
                // Mutable storage (not glTexStorage2D): the size changes when another model is opened
                // on the same context (video 546x231 texels, game 392x168).
                GLES30.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES30.GL_RGBA32F, tw, th, 0, GLES20.GL_RGBA, GLES20.GL_FLOAT, null)
                if (prepFbo == 0) prepFbo = IntArray(1).also { GLES20.glGenFramebuffers(1, it, 0) }[0]
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, prepFbo)
                GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, prepTex, 0)
                if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) return false
                prepW = tw; prepH = th
            }
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, prepFbo)
            GLES20.glViewport(0, 0, tw, th)
            GLES20.glUseProgram(prepProgram)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTex)
            GLES20.glUniform1i(prepLoc[0], 0)
            GLES20.glUniform2i(prepLoc[1], w, h)
            GLES20.glUniform1i(prepLoc[2], tw)
            GLES20.glUniform1i(prepLoc[3], if (layout.planar) 1 else 0)
            GLES20.glUniform3f(prepLoc[4], layout.mean[0], layout.mean[1], layout.mean[2])
            GLES20.glUniform3f(prepLoc[5], 1f / layout.std[0], 1f / layout.std[1], 1f / layout.std[2])
            val aPos = prepLoc[6]
            GLES20.glEnableVertexAttribArray(aPos)
            GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, quad)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(aPos)
            return true
        }

        fun releaseSurface(): Surface? {
            val s = surface
            surface = null
            texture?.release()
            texture = null
            s?.release()
            return s
        }
    }

    /** Thumbnails and motion maps for static-overlay pinning; GL thread only, rebuilt with the context. */
    private class MotionMaps {
        val thumbTex = IntArray(2)
        val thumbFbo = IntArray(2)
        val motionTex = IntArray(2)
        val motionFbo = IntArray(2)
        var maskTex = 0
        var maskFbo = 0
        // Thumbnails of the frames handed to the depth model (by frame time); keyCur = the one the
        // current depth map came from, -1 = none. Flow: FLOW_W x FLOW_H block motion from it to now.
        val keyTex = IntArray(3)
        val keyFbo = IntArray(3)
        val keyTime = LongArray(3) { -1L }
        var keyNext = 0
        var keyCur = -1
        var flowTex = 0
        var flowFbo = 0
        var cur = 0
        var frames = 0
        /** A couple of seconds of history before anything gets pinned. */
        val ready get() = frames > 60

        fun reset() {
            thumbTex.fill(0); thumbFbo.fill(0); motionTex.fill(0); motionFbo.fill(0); maskTex = 0; maskFbo = 0; cur = 0; frames = 0
            keyTex.fill(0); keyFbo.fill(0); keyTime.fill(-1L); keyNext = 0; keyCur = -1; flowTex = 0; flowFbo = 0
        }

        fun ensure() {
            if (thumbFbo[0] != 0) return
            for (i in 0..1) {
                thumbTex[i] = target(thumbFbo, i, mipmap = false)
                motionTex[i] = target(motionFbo, i, mipmap = true)
            }
            val one = IntArray(1)
            maskTex = target(one, 0, mipmap = false)
            maskFbo = one[0]
            for (i in keyTex.indices) keyTex[i] = target(keyFbo, i, mipmap = false)
            flowTex = target(one, 0, mipmap = false, w = FLOW_W, h = FLOW_H)
            flowFbo = one[0]
        }

        private fun target(fbos: IntArray, i: Int, mipmap: Boolean, w: Int = MOTION_W, h: Int = MOTION_H): Int {
            val tex = genTexture2D()
            if (mipmap) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            if (mipmap) GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
            fbos[i] = IntArray(1).also { GLES20.glGenFramebuffers(1, it, 0) }[0]
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbos[i])
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, tex, 0)
            return tex
        }
    }

    /** A depth-input readback in flight for [engine]: [fence] signals when the PBO holds the frame shown at [frameTime]. */
    private class Pending(val fence: Long, val target: java.nio.ByteBuffer, val bytes: Int, val frameTime: Long, val engine: DepthEngine)

    /**
     * Frame rate drawn, and how stale the depth is: for every new picture frame drawn with depth, the
     * time between that frame and the one the depth map was computed from. Reports every 5 s to
     * logcat, GL thread only.
     */
    private class LagStats {
        private var depthSource = 0L
        private var lastFrame = 0L
        private var since = 0L
        private var frames = 0
        private var maps = 0
        private var ageSum = 0L
        private var ageMax = 0L
        private var intervalSum = 0L

        fun depth(sourceTime: Long) { depthSource = sourceTime; maps++ }

        /** A redraw of the same picture (e.g. on a new depth map) is not a new frame. Returns a report, or null. */
        private var aged = 0

        private var draws = 0

        fun frame(time: Long, depthOn: Boolean): String? {
            draws++
            if (time == lastFrame) return null
            if (lastFrame != 0L) intervalSum += time - lastFrame
            lastFrame = time
            frames++
            val age = time - depthSource
            if (depthOn && depthSource != 0L && age >= 0) { ageSum += age; ageMax = maxOf(ageMax, age); aged++ }
            // The window runs on the system clock: frame timestamps come from the producer (a virtual
            // display stamps them differently from the decoder).
            val now = android.os.SystemClock.uptimeNanos()
            if (since == 0L) since = now
            val span = now - since
            if (span < 5_000_000_000L) return null
            val secs = span / 1e9
            val report = if (aged == 0) "Frames: content %.0f fps, %.0f draws/s, %.1f ms between stamps (no depth)".us(frames / secs, draws / secs, intervalSum / 1e6 / frames)
            else "Depth lag: content %.0f fps (%.0f draws/s, %.1f ms between stamps), depth %.0f fps, age %.0f ms avg / %.0f max = %.1f frames behind".us(
                frames / secs, draws / secs, intervalSum / 1e6 / frames, maps / secs, ageSum / 1e6 / aged, ageMax / 1e6, ageSum.toDouble() / aged / (intervalSum.toDouble() / frames),
            )
            since = now; frames = 0; draws = 0; maps = 0; ageSum = 0; ageMax = 0; intervalSum = 0; aged = 0
            return report
        }
    }

    private companion object {
        /** Times the readback polls of [Renderer.pollPending]; a quiet thread for the app's lifetime. */
        val pollTimer: android.os.Handler by lazy {
            android.os.Handler(android.os.HandlerThread("stereo-poll").apply { start() }.looper)
        }
        const val MAX_TAPS = 32
        /** Bounds of [Renderer.redrawDelayMs]: a 120 Hz desktop up to a 24 fps film, with slack. */
        const val MIN_REDRAW_DELAY_MS = 10L
        const val MAX_REDRAW_DELAY_MS = 60L

        /** The most frames taken at once after a rest; the queue behind the view holds fewer. */
        const val MAX_WAITING = 8
        /** Motion-map size: coarse on purpose, HUD elements are tens of pixels wide. */
        const val MOTION_W = 256
        const val MOTION_H = 144

        // Depth warp: one motion vector per 8x8 thumbnail texels, searched up to FLOW_RX / FLOW_RY
        // thumbnail texels each way (~6 % of the picture width, ~2 % of its height). The GPU is
        // shared with the model: a full search at this range made depth ~30 % staler, hence the
        // coarse-then-fine search in FRAGMENT_FLOW.
        const val FLOW_W = 32
        const val FLOW_H = 18
        const val FLOW_RX = 16
        const val FLOW_RY = 3

        fun genTexture2D(): Int {
            val id = IntArray(1).also { GLES20.glGenTextures(1, it, 0) }[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id)
            linearClamp(GLES20.GL_TEXTURE_2D)
            return id
        }

        fun linearClamp(target: Int) {
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        }

        fun linkProgram(vs: String, fs: String): Int {
            val v = compile(GLES20.GL_VERTEX_SHADER, vs)
            val f = try { compile(GLES20.GL_FRAGMENT_SHADER, fs) } catch (e: IllegalStateException) { GLES20.glDeleteShader(v); throw e }
            val p = GLES20.glCreateProgram()
            GLES20.glAttachShader(p, v)
            GLES20.glAttachShader(p, f)
            GLES20.glLinkProgram(p)
            // The linked program needs them no more: they go now, not with the context.
            for (s in intArrayOf(v, f)) { GLES20.glDetachShader(p, s); GLES20.glDeleteShader(s) }
            val ok = IntArray(1)
            GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
            if (ok[0] == 0) { val why = GLES20.glGetProgramInfoLog(p); GLES20.glDeleteProgram(p); error("link failed: $why") }
            return p
        }

        fun compile(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) { val why = GLES20.glGetShaderInfoLog(s); GLES20.glDeleteShader(s); error("compile failed: $why") }
            return s
        }

        /** Does not compile (diag `shaders:fail`). */
        const val FRAGMENT_BROKEN = "precision mediump float;\nvoid main() { gl_FragColor = asked_for_by_diag; }\n"

        // The crop is applied before the SurfaceTexture matrix, which carries the decoder's own flip and padding crop.
        const val VERTEX = """
attribute vec2 aPos;
uniform vec2 uScale;
uniform vec4 uCrop;
uniform mat4 uSt;
varying vec2 vUv;
void main() {
    gl_Position = vec4(aPos * uScale, 0.0, 1.0);
    vec2 t = aPos * 0.5 + 0.5;
    vUv = (uSt * vec4(uCrop.xy + t * uCrop.zw, 0.0, 1.0)).xy;
}
"""

        // Same geometry, but hands the fragment shader picture coordinates (0..1, origin bottom-left)
        // so it can move horizontally in the picture before applying the SurfaceTexture matrix.
        const val VERTEX_PICTURE = """
attribute vec2 aPos;
uniform vec2 uScale;
uniform vec4 uCrop;
varying vec2 vPic;
void main() {
    gl_Position = vec4(aPos * uScale, 0.0, 1.0);
    vPic = uCrop.xy + (aPos * 0.5 + 0.5) * uCrop.zw;
}
"""

        // HDR: sampling the external texture yields non-linear BT.2020 R'G'B' still in PQ or HLG
        // code values (nothing upstream tone maps a SurfaceTexture). Decode to absolute nits,
        // compress luminance relative to HDR reference white (BT.2408, 203 nits), convert the
        // gamut to BT.709 and re-encode for a gamma 2.4 display. Scaling RGB by the luminance
        // ratio keeps hue.
        const val TONE_MAP = """
uniform int uHdr;          // 0 SDR, 1 PQ, 2 HLG
uniform float uPeakNits;   // source peak luminance

const vec3 LUMA2020 = vec3(0.2627, 0.6780, 0.0593);
const float REF_WHITE = 203.0;
const float KNEE = 0.6;

vec3 pqToNits(vec3 e) {
    vec3 p = pow(clamp(e, 0.0, 1.0), vec3(1.0 / 78.84375));
    vec3 l = max(p - 0.8359375, 0.0) / (18.8515625 - 18.6875 * p);
    return pow(l, vec3(1.0 / 0.1593017578125)) * 10000.0;
}

vec3 hlgToNits(vec3 e) {
    e = clamp(e, 0.0, 1.0);
    vec3 lo = e * e / 3.0;
    vec3 hi = (exp((e - 0.55991073) / 0.17883277) + 0.28466892) / 12.0;
    vec3 scene = mix(lo, hi, step(0.5, e));
    float ys = dot(scene, LUMA2020);
    return scene * pow(max(ys, 1e-6), 0.2) * 1000.0; // BT.2100 OOTF for a 1000-nit display
}

vec4 toSdr(vec4 c) {
    if (uHdr == 0) return c;
    vec3 nits = uHdr == 1 ? pqToNits(c.rgb) : hlgToNits(c.rgb);
    // Reference white lands at 0.8 of SDR peak; linear up to the knee, then an extended
    // Reinhard shoulder (slope 1 at the knee) that reaches exactly 1.0 at the source peak.
    float s = 0.8 * dot(nits, LUMA2020) / REF_WHITE;
    float sMax = 0.8 * max(uPeakNits, REF_WHITE * 1.5) / REF_WHITE;
    float yOut = s;
    if (s > KNEE) {
        float t = (s - KNEE) / (1.0 - KNEE);
        float tMax = (sMax - KNEE) / (1.0 - KNEE);
        yOut = KNEE + (1.0 - KNEE) * t * (1.0 + t / (tMax * tMax)) / (1.0 + t);
    }
    vec3 rgb = nits * (0.8 / REF_WHITE) * (s > 1e-6 ? yOut / s : 0.0);

    rgb = mat3(1.6605, -0.1246, -0.0182,
              -0.5876,  1.1329, -0.1006,
              -0.0728, -0.0083,  1.1187) * rgb;
    rgb = pow(clamp(rgb, 0.0, 1.0), vec3(1.0 / 2.4));
    // Interleaved gradient noise, +-0.5 LSB: the curve squeezes shadows into few 8-bit codes.
    float n = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));
    return vec4(clamp(rgb + (n - 0.5) / 255.0, 0.0, 1.0), c.a);
}
"""

        const val FRAGMENT_PLAIN = """
#extension GL_OES_EGL_image_external : require
precision highp float;
varying vec2 vUv;
uniform samplerExternalOES sTex;
$TONE_MAP
void main() {
    gl_FragColor = toSdr(texture2D(sTex, vUv));
}
"""

        // HUD pass 0: the picture at 1/8 size. RGB is what FRAGMENT_PLAIN draws at that size: one
        // sample for every 8 px, so a line of small text is hit or missed by chance. That is good
        // enough for the vote of pass 0b, which counts over 170 px, but not for finding a button's
        // label (pass 0a), so A carries the mean brightness of the whole 8 px square: 16 reads, each
        // blending 2x2 source pixels.
        const val FRAGMENT_HUD_SMALL = """
#extension GL_OES_EGL_image_external : require
precision highp float;
varying vec2 vUv;
uniform samplerExternalOES sTex;
uniform mat4 uSt;
uniform vec2 uTexel;        // one source pixel, in picture units
$TONE_MAP
const vec3 LUMA = vec3(0.299, 0.587, 0.114);

void main() {
    float mean = 0.0;
    for (int y = 0; y < 4; y++) {
        for (int x = 0; x < 4; x++) {
            vec2 o = (vec2(float(x), float(y)) - 1.5) * 2.0 * uTexel;
            mean += dot(toSdr(texture2D(sTex, vUv + (uSt * vec4(o, 0.0, 0.0)).xy)).rgb, LUMA);
        }
    }
    gl_FragColor = vec4(toSdr(texture2D(sTex, vUv)).rgb, mean / 16.0);
}
"""

        // View synthesis. A picture column x shown to this eye moves to x + uShift * (depth - 0.5):
        // the mid depth stays on the screen plane, nearer points move one way and farther ones the
        // other. To draw output column p we need the inverse: the column(s) x whose moved position
        // is p. Scan every x that could reach p (within |uShift| of it), look for sign changes of
        // moved(x) - p, refine each crossing linearly, and keep the nearest one, since a nearer
        // surface hides whatever farther one maps to the same spot. No crossing at all means p is a
        // disocclusion gap; the background next to it (the first-order guess) fills it.
        const val FRAGMENT_IMMERSIVE = """
#extension GL_OES_EGL_image_external : require
precision highp float;
varying vec2 vPic;
uniform samplerExternalOES sTex;
uniform sampler2D uDepth;   // guided depth (FRAGMENT_DEPTH_GUIDE): 0..1, 1 = nearest, picture coordinates
uniform mat4 uSt;
uniform float uShift;       // signed, in picture widths
uniform int uShowDepth;     // debug: draw the depth map itself
uniform int uTaps;          // taps actually used, at most MAX_TAPS
$TONE_MAP
const int MAX_TAPS = $MAX_TAPS;
// Around a crossing (over +-GRAD_SPAN picture widths, at least one tap), a moved position that jumps
// ahead by more than JUMP_HI taps beyond the span itself crosses a gap, not a surface; under JUMP_LO
// it is a surface. A crossing whose depth is the near side's own (ON_NEAR of the step) is the near
// object's edge, never a gap. FILL_MARGIN (picture widths) keeps the fill off the edge's own column;
// FILL_ROWS (picture heights) spreads it over neighbouring rows.
const float JUMP_LO = 1.5;
const float JUMP_HI = 3.0;
const float GRAD_SPAN = 0.0016;
const float ON_NEAR_LO = 0.9;
const float ON_NEAR_HI = 0.99;
const float FILL_MARGIN = 0.0012;
const float FILL_ROWS = 0.0015;

float depthAt(float x) { return texture2D(uDepth, vec2(x, vPic.y)).r; }

void main() {
    float p = vPic.x;
    if (uShowDepth == 1) { gl_FragColor = vec4(vec3(depthAt(p)), 1.0); return; }
    float reach = abs(uShift);
    // Fallback for a disocclusion gap: stretch the background, i.e. the farther of the two
    // surfaces around the gap, rather than whatever half-way depth sits at p.
    float far = min(depthAt(p - reach), depthAt(p + reach));
    float src = p - uShift * (far - 0.5);
    float nearest = -1.0;

    float stepX = 2.0 * reach / float(uTaps - 1);
    float x0 = p - reach;
    float d0 = depthAt(x0);
    float e0 = x0 + uShift * (d0 - 0.5) - p;
    // What fills p: the surface crossing at [surf], or the background at [fill] for a gap, blended
    // by [gap] (1 = all background). No crossing at all is a gap filled from the first-order guess.
    float surf = src;
    float fill = src;
    float gap = 1.0;
    for (int i = 1; i < MAX_TAPS; i++) {
        if (i >= uTaps) break;
        float x1 = p - reach + stepX * float(i);
        float d1 = depthAt(x1);
        float e1 = x1 + uShift * (d1 - 0.5) - p;
        if (e0 * e1 <= 0.0) {
            float den = e0 - e1;
            float t = abs(den) > 1e-7 ? e0 / den : 0.5;
            // A moved position that advances far faster than the taps jumps across a depth step,
            // over a gap the near side uncovered: interpolating there would stretch the step's own
            // column (the object's border) across the gap, a different colour per row. Such a
            // crossing counts as the background beside the step, a little away from the edge;
            // between JUMP_LO and JUMP_HI as a blend, so soft depth edges don't flicker
            // between the two from one pixel to the next.
            // The jump is read across a fixed span around the crossing, not between the two taps:
            // the taps sit at a different phase for every output pixel, and would call the same
            // ramp a surface here and a gap next door. In taps, so every strength draws the line
            // at the same width of uncovered background.
            float xc = mix(x0, x1, t);
            float span = max(GRAD_SPAN, stepX);
            float dl = depthAt(xc - span);
            float dr = depthAt(xc + span);
            float dc = mix(d0, d1, t);
            float onNear = (dc - min(dl, dr)) / max(abs(dr - dl), 1e-3);
            float g = smoothstep(JUMP_LO, JUMP_HI, uShift * (dr - dl) / stepX)
                * (1.0 - smoothstep(ON_NEAR_LO, ON_NEAR_HI, onNear));
            float d = mix(dc, min(dl, dr), g);
            if (d > nearest) {
                nearest = d;
                surf = xc;
                fill = dl < dr ? xc - span - FILL_MARGIN : xc + span + FILL_MARGIN;
                gap = g;
            }
        }
        x0 = x1; d0 = d1; e0 = e1;
    }
    vec4 c = vec4(0.0);
    if (gap < 1.0) c = texture2D(sTex, (uSt * vec4(clamp(surf, 0.0, 1.0), vPic.y, 0.0, 1.0)).xy);
    if (gap > 0.0) {
        // A gap is filled from one column: soften it over a few rows so it doesn't streak.
        vec2 uv = (uSt * vec4(clamp(fill, 0.0, 1.0), vPic.y, 0.0, 1.0)).xy;
        vec2 dy = (uSt * vec4(0.0, FILL_ROWS, 0.0, 0.0)).xy;
        c = mix(c, 0.25 * texture2D(sTex, uv - dy) + 0.5 * texture2D(sTex, uv) + 0.25 * texture2D(sTex, uv + dy), gap);
    }
    gl_FragColor = toSdr(c);
}
"""

        // Joint bilateral upsampling of the model's low-resolution depth against the current frame:
        // average a 5x5 neighbourhood of depth texels, weighting each by how close in colour the
        // picture is there to the picture at this pixel. Depth edges then follow the edges of the
        // picture instead of the blurry, blocky ones of a bilinearly scaled map, which is what made
        // silhouettes jagged and smeared at the stronger settings. Output in picture coordinates
        // (origin bottom-left), so the stereo pass reads it like the picture.
        const val FRAGMENT_DEPTH_GUIDE = """
#extension GL_OES_EGL_image_external : require
precision highp float;
varying vec2 vPic;
uniform samplerExternalOES sTex;
uniform sampler2D uDepth;   // model output, first row = top of the picture
uniform mat4 uSt;
uniform vec2 uTexel;        // one depth texel, in picture units
uniform int uDebug;         // 1: plain bilinear depth, to compare
uniform int uPin;           // 1: pin static overlays to the screen plane (game profile)
uniform int uPinView;       // debug: 1 still, 2 overlay edges, 3 pin weight
uniform sampler2D uMotion;  // pin mask (FRAGMENT_PIN_MASK), picture coordinates
uniform int uWarp;          // 1: read the depth where the picture was when the model saw it
uniform sampler2D uFlow;    // FRAGMENT_FLOW: 0..1 encodes -uFlowRange..+uFlowRange, picture coordinates
uniform vec2 uFlowRange;
// A window whose depths span less than EDGE_RANGE is flat: the plain weighted average. From twice
// that, if its depths fall into two groups well apart (a step, not a slope: SPLIT_GAP of the span
// between the groups' means), the side the colour matches is taken (within EDGE_SOFT of a tie, a
// blend of both); in between, a blend of the two answers.
const float EDGE_RANGE = 0.08;
const float SPLIT_GAP_LO = 0.55;
const float SPLIT_GAP_HI = 0.75;
const float EDGE_SOFT = 0.15;
// Ties go to the near side: an object's antialiased border then moves with the object, instead of
// staying behind as streaks of its colour in the uncovered background.
const float EDGE_NEAR_BIAS = 0.2;

vec3 colorAt(vec2 pic) { return texture2D(sTex, (uSt * vec4(pic, 0.0, 1.0)).xy).rgb; }

float refined(vec2 off) {
    if (uDebug == 1) return texture2D(uDepth, vec2(vPic.x + off.x, 1.0 - vPic.y - off.y)).r;
    vec3 c0 = colorAt(vPic);
    float dv[25];
    float wv[25];
    float sum = 0.0;
    float wsum = 0.0;
    float lo = 1.0;
    float hi = 0.0;
    for (int y = -2; y <= 2; y++) {
        for (int x = -2; x <= 2; x++) {
            vec2 pic = vPic + vec2(float(x), float(y)) * uTexel;
            vec3 dc = colorAt(pic) - c0;
            float w = exp(-120.0 * dot(dc, dc) - 0.7 * float(x * x + y * y));
            float d = texture2D(uDepth, vec2(pic.x + off.x, 1.0 - pic.y - off.y)).r;
            // Indexed by the loop indices themselves: GLSL ES 1.00 allows nothing else.
            dv[(y + 2) * 5 + x + 2] = d;
            wv[(y + 2) * 5 + x + 2] = w;
            sum += w * d;
            wsum += w;
            lo = min(lo, d);
            hi = max(hi, d);
        }
    }
    float mean = sum / wsum;
    // Across a depth edge that average is a ramp of in-between depths, which the view synthesis
    // stretches into streaks. There, split the window at the middle of its range and take the side
    // whose colours match this pixel better: the edge then follows the picture's edge as a step.
    // A smooth slope is not split: its middle row would fall to either side by rounding, and the
    // depth would jump by half the window's span from one pixel to the next.
    if (hi - lo < EDGE_RANGE) return mean;
    float mid = 0.5 * (lo + hi);
    float wn = 0.0;
    float dn = 0.0;
    float wf = 0.0;
    float df = 0.0;
    for (int i = 0; i < 25; i++) {
        if (dv[i] > mid) { wn += wv[i]; dn += wv[i] * dv[i]; } else { wf += wv[i]; df += wv[i] * dv[i]; }
    }
    float near = dn / max(wn, 1e-6);
    float far = df / max(wf, 1e-6);
    float a = smoothstep(0.5 - EDGE_NEAR_BIAS - EDGE_SOFT, 0.5 - EDGE_NEAR_BIAS + EDGE_SOFT, wn / (wn + wf));
    float split = smoothstep(EDGE_RANGE, 2.0 * EDGE_RANGE, hi - lo) * smoothstep(SPLIT_GAP_LO, SPLIT_GAP_HI, (near - far) / (hi - lo));
    return mix(mean, mix(far, near, a), split);
}

void main() {
    // The depth map lags the picture by a few frames: what is at vPic now was at vPic + off then.
    vec2 off = uWarp == 1 ? (texture2D(uFlow, vPic).rg * 2.0 - 1.0) * uFlowRange : vec2(0.0);
    float d = refined(off);
    if (uPinView == 4) d = 0.5 + off.x / (2.0 * uFlowRange.x);
    if (uPinView == 5) d = 0.6 * d + 0.4 * dot(colorAt(vPic), vec3(0.299, 0.587, 0.114));
    if (uPin == 1) {
        // Pinned: a static overlay's edges and the still area they frame (FRAGMENT_PIN_MASK).
        vec3 m = texture2D(uMotion, vPic).rgb;
        float weight = m.r;
        if (uPinView == 1) d = m.b; else if (uPinView == 2) d = m.g; else if (uPinView == 3) d = weight;
        else if (uPinView == 0) d = mix(d, 0.5, weight);
    }
    gl_FragColor = vec4(vec3(d), 1.0);
}
"""

        // Motion map update: running average of how much each thumbnail pixel changed since the last
        // frame (luma-weighted RGB distance), at ~0.08 per frame (a second or two of memory at 60 fps).
        const val FRAGMENT_MOTION = """
precision mediump float;
varying vec2 vUv;
uniform sampler2D uCur;
uniform sampler2D uPrev;
uniform sampler2D uMotion;
uniform vec2 uTexel;

void main() {
    vec3 c = texture2D(uCur, vUv).rgb;
    float diff = length(c - texture2D(uPrev, vUv).rgb);
    // Detail: the largest step to a neighbour; flat areas (sky, walls) have none.
    float detail = max(
        max(length(c - texture2D(uCur, vUv + vec2(uTexel.x, 0.0)).rgb), length(c - texture2D(uCur, vUv - vec2(uTexel.x, 0.0)).rgb)),
        max(length(c - texture2D(uCur, vUv + vec2(0.0, uTexel.y)).rgb), length(c - texture2D(uCur, vUv - vec2(0.0, uTexel.y)).rgb)));
    vec2 m = texture2D(uMotion, vUv).rg;
    gl_FragColor = vec4(mix(m, vec2(diff, detail), 0.08), 0.0, 1.0);
}
"""

        // Pin mask while the picture as a whole moves: g = an overlay's edges and text (still and
        // detailed), b = still at all, r = pinned: an edge, or still and framed by edges on all four
        // sides (a HUD panel's flat interior; a still sky has the picture's border on some side).
        const val FRAGMENT_PIN_MASK = """
precision highp float;
varying vec2 vUv;
uniform sampler2D uMotion;
uniform vec2 uTexel;

float still(vec2 m, float global) { return 1.0 - smoothstep(global * 0.1, global * 0.3, m.r); }

// Walks from this texel along dir (in texels) through still area: 1 when it meets an overlay edge first.
float framed(vec2 dir, float global) {
    // No break or early return: this GPU's compiler skipped every other step with them.
    float hit = 0.0;
    float open = 1.0;
    for (int i = 1; i <= 48; i++) {
        vec2 m = texture2D(uMotion, (floor(gl_FragCoord.xy) + 0.5 + dir * float(i)) * uTexel).rg;
        float s = still(m, global);
        float edge = step(0.5, s * smoothstep(0.08, 0.2, m.g));
        hit = max(hit, open * edge);
        open *= step(0.5, s) * (1.0 - edge);
    }
    return hit;
}

void main() {
    float global = texture2D(uMotion, vUv, 10.0).r;
    float moving = smoothstep(0.01, 0.03, global);
    vec2 m = texture2D(uMotion, vUv).rg;
    float s = still(m, global);
    float e = s * smoothstep(0.08, 0.2, m.g);
    float inside = 0.0;
    // Up to 48 texels each way: panels up to ~40% of the picture across.
    if (moving > 0.0 && e < 0.5 && s > 0.5)
        inside = s * step(3.5, framed(vec2(1.0, 0.0), global) + framed(vec2(-1.0, 0.0), global)
                             + framed(vec2(0.0, 1.0), global) + framed(vec2(0.0, -1.0), global));
    // Only firm edges: a floor's lines along the pan look half still and stay as the model sees them.
    gl_FragColor = vec4(moving * max(smoothstep(0.5, 0.8, e), inside), moving * e, moving * s, 1.0);
}
"""

        // Depth warp, block motion: for each 8x8 block of the current thumbnail, the offset into the
        // thumbnail of the depth map's frame where an 8x8 window around it matches best in luma (sum
        // of absolute differences over 4x4 samples, each on a texel corner so it averages 2x2, plus
        // a small cost per texel of motion so flat areas, which match anywhere, stay put). Coarse
        // pass in 2-texel steps over the whole range, then 1-texel steps around the winner.
        // Encoded 0..1 for -range..+range.
        const val FRAGMENT_FLOW = """
precision highp float;
uniform sampler2D uCur;
uniform sampler2D uKey;
uniform vec2 uTexel;        // one thumbnail texel

const int RX = $FLOW_RX;
const int RY = $FLOW_RY;
const vec3 LUMA = vec3(0.299, 0.587, 0.114);

vec2 centre;
float c[16];

vec2 tap(int k) { return vec2(float(k - (k / 4) * 4) * 2.0 - 3.0, float(k / 4) * 2.0 - 3.0); }

float cost(vec2 d) {
    float sad = 0.02 * (abs(d.x) + abs(d.y));
    for (int k = 0; k < 16; k++)
        sad += abs(dot(texture2D(uKey, centre + (tap(k) + d) * uTexel).rgb, LUMA) - c[k]);
    return sad;
}

void main() {
    centre = (floor(gl_FragCoord.xy) * 8.0 + 4.0) * uTexel;
    for (int k = 0; k < 16; k++) c[k] = dot(texture2D(uCur, centre + tap(k) * uTexel).rgb, LUMA);
    // No break anywhere: this GPU's compiler mishandles loops that leave early.
    float best = 1e9;
    vec2 bestD = vec2(0.0);
    for (int dy = -RY / 2; dy <= RY / 2; dy++) {
        for (int dx = -RX / 2; dx <= RX / 2; dx++) {
            vec2 d = vec2(float(dx), float(dy)) * 2.0;
            float sad = cost(d);
            float better = step(sad, best - 1e-6);
            best = mix(best, sad, better);
            bestD = mix(bestD, d, better);
        }
    }
    vec2 coarse = bestD;
    for (int dy = -1; dy <= 1; dy++) {
        for (int dx = -1; dx <= 1; dx++) {
            vec2 d = clamp(coarse + vec2(float(dx), float(dy)), -vec2(float(RX), float(RY)), vec2(float(RX), float(RY)));
            float sad = cost(d);
            float better = step(sad, best - 1e-6);
            best = mix(best, sad, better);
            bestD = mix(bestD, d, better);
        }
    }
    gl_FragColor = vec4(bestD.x / float(2 * RX) + 0.5, bestD.y / float(2 * RY) + 0.5, 0.0, 1.0);
}
"""

        // The depth model's input tensor, prepared on the GPU. GLSL ES 3.00 for integer
        // texel addressing (texelFetch) and a float output. The target is RGBA32F, uRowTexels wide;
        // texel (x, y) holds tensor elements k .. k+3, k = 4 * (y * uRowTexels + x), so reading the
        // target back row by row gives the tensor in order. Element k is channel c of picture pixel
        // p: planar [3, H, W] (k = c*W*H + p) or interleaved [H, W, 3] (k = 3p + c); its value is
        // (picture / 255 - mean) / std, as DepthEngine.infer computes it on the CPU path.
        const val VERTEX_PREP = """#version 300 es
in vec2 aPos;
void main() { gl_Position = vec4(aPos, 0.0, 1.0); }
"""

        const val FRAGMENT_PREP = """#version 300 es
precision highp float;
precision highp int;
uniform highp sampler2D uSrc;   // the picture at the model's size, row 0 = top of the picture
uniform ivec2 uSize;            // model input width, height
uniform int uRowTexels;         // width of this target
uniform int uPlanar;            // 1: [3, H, W], 0: [H, W, 3]
uniform vec3 uMean;
uniform vec3 uInvStd;
out vec4 outColor;

void main() {
    ivec2 t = ivec2(gl_FragCoord.xy);
    int k = 4 * (t.y * uRowTexels + t.x);
    // Split the texel's first element into channel and pixel once (integer division is slow on
    // the GPU), then step to the next three.
    int c;
    int p;
    if (uPlanar == 1) { int px = uSize.x * uSize.y; c = k / px; p = k - c * px; } else { p = k / 3; c = k - p * 3; }
    int y = p / uSize.x;
    int x = p - y * uSize.x;
    vec4 o = vec4(0.0);
    for (int i = 0; i < 4; i++) {
        if (c <= 2 && y < uSize.y) {  // the target's last texels run past the tensor
            vec3 v = (texelFetch(uSrc, ivec2(x, y), 0).rgb - uMean) * uInvStd;
            o[i] = c == 0 ? v.r : (c == 1 ? v.g : v.b);
        }
        if (uPlanar == 1) {
            x++;
            if (x == uSize.x) { x = 0; y++; if (y == uSize.y) { y = 0; c++; } }
        } else {
            c++;
            if (c == 3) { c = 0; x++; if (x == uSize.x) { x = 0; y++; } }
        }
    }
    outColor = o;
}
"""

        // Full-screen quad in output coordinates, for passes that read an offscreen buffer.
        const val VERTEX_SCREEN = """
attribute vec2 aPos;
varying vec2 vUv;
void main() {
    gl_Position = vec4(aPos, 0.0, 1.0);
    vUv = aPos * 0.5 + 0.5;
}
"""

        // HUD pass 0c (issue #3): the picture copied once into a 2D texture at its own size, with its
        // luma in A. The ink pass reads it 49 times per pixel; from the external texture each read
        // went through the SurfaceTexture matrix, and the 32 stroke taps need only the luma.
        const val FRAGMENT_HUD_COPY = """
#extension GL_OES_EGL_image_external : require
precision highp float;
varying vec2 vPic;
uniform samplerExternalOES sTex;
uniform mat4 uSt;
void main() {
    vec3 c = texture2D(sTex, (uSt * vec4(vPic, 0.0, 1.0)).xy).rgb;
    gl_FragColor = vec4(c, dot(c, vec3(0.299, 0.587, 0.114)));
}
"""

        // HUD pass 1, "ink": how much each pixel stands out from its surroundings (two rings, 2.5
        // and 6 source pixels out), on the foreground side only. On a dark surrounding the
        // foreground is what is brighter, on a light one (web pages) what is darker; without that
        // sign the background pixels hugging every letter would count too and text would bloat into
        // blobs. A stroke thinner than the rings, i.e. text and icon lines, stands out along its
        // whole width, so it comes out solid; inside a large shape the surroundings match, so only a
        // band just inside its border survives, which is the outline. Wider strokes (headlines) are
        // caught by a second, two-sided test below. A smaller unsigned colour term keeps edges
        // between colours of equal brightness. G carries brightness for the tint.
        const val FRAGMENT_HUD_INK = """
precision highp float;
varying vec2 vPic;
uniform sampler2D uSrc;     // the picture with its luma in A (FRAGMENT_HUD_COPY), picture coordinates
uniform vec2 uTexel;        // one source pixel, in picture units
uniform sampler2D uPol;     // foreground polarity at 1/8 size (see FRAGMENT_HUD_POLARITY)
uniform vec2 uOutSize;      // output size in pixels, to address uPol from gl_FragCoord

const vec3 LUMA = vec3(0.299, 0.587, 0.114);
vec3 at(vec2 p) { return texture2D(uSrc, p).rgb; }
float lumAt(vec2 p) { return texture2D(uSrc, p).a; }

void main() {
    vec3 c = at(vPic);
    vec3 around = vec3(0.0);
    for (int i = 0; i < 8; i++) {
        float a = float(i) * 0.785398;
        vec2 d = vec2(cos(a), sin(a)) * uTexel;
        around += at(vPic + d * 2.5) + at(vPic + d * 6.0);
    }
    around /= 16.0;
    float lc = dot(c, LUMA);
    float la = dot(around, LUMA);
    // Which side is foreground: +1 on a dark background (brighter is ink), -1 on a light one,
    // weaker only where it is a close call. Precomputed at 1/8 size by FRAGMENT_HUD_POLARITY and
    // read smoothly; a per-pixel estimate flipped inside big bold digits and lit up gaps in patches.
    vec4 pol = texture2D(uPol, gl_FragCoord.xy / uOutSize);
    float polarity = pol.r * 2.0 - 1.0;
    // Text on a filled shape (pol.a, signed around 0.5) overrides the vote for the label itself:
    // the shape is the background of its own label, whatever the page around the shape is.
    float local = pol.a * 2.0 - 1.0;
    float localAmount = clamp((abs(local) - 0.02) / 0.98, 0.0, 1.0);
    float label = max(0.0, 2.0 * localAmount - 1.0);
    float nearLabel = min(1.0, 2.0 * localAmount);
    float edgePolarity = mix(polarity, sign(local), label);
    float lumaInk = max(0.0, edgePolarity * (lc - la));
    // Chroma only (colour with its brightness removed): grey differences, such as the anti-aliased
    // edges of black text, must not count here or they light up the gaps between letters. Around a
    // label the same goes for the shape's own colour: next to white letters a blue button differs
    // from its surroundings in colour as much as the letters do, and every letter came out with a
    // second outline. So not for a pixel on the shape's side of the label that is the more
    // coloured one of the two (an icon next to the label is the other way round and keeps its edge).
    float ownColour = smoothstep(0.0, 0.1, length(c - lc) - length(around - la));
    float chroma = length((c - lc) - (around - la))
        * (1.0 - label * ownColour * smoothstep(0.02, 0.10, edgePolarity * (la - lc)));
    float ink = smoothstep(0.05, 0.18, lumaInk + 0.5 * chroma);

    // Solid strokes: along some axis, the pixels r away on both sides are background. True across
    // the whole width of a stroke up to about 20 px, so headlines and big digits come out filled
    // like small text; next to the border of a large shape only one side is background, so that
    // stays an outline. Only for neutral colours: headlines are black, white or grey, while the
    // drawings inside colourful icons would otherwise fill up and the icons stop being outlines.
    float stroke = 0.0;
    for (int i = 0; i < 4; i++) {
        float a = float(i) * 0.785398;
        vec2 d = vec2(cos(a), sin(a)) * uTexel;
        for (int k = 0; k < 4; k++) {
            float r = k == 0 ? 4.0 : (k == 1 ? 8.0 : (k == 2 ? 13.0 : 19.0));
            float s1 = polarity * (lc - lumAt(vPic + d * r));
            float s2 = polarity * (lc - lumAt(vPic - d * r));
            stroke = max(stroke, min(s1, s2));
        }
    }
    float saturation = max(c.r, max(c.g, c.b)) - min(c.r, min(c.g, c.b));
    float neutral = 1.0 - smoothstep(0.15, 0.35, saturation);
    // Kept in its own channel: the composite pass draws it at its own opacity, so wide strokes can
    // be a translucent fill while edges and small text stay at full strength.
    // None around a label whose shape the vote takes for foreground (or cannot decide about):
    // between the dark letters and the dark page beyond its border, a light button passes for a
    // thick light stroke, which filled the gaps between the letters and left ghost copies of the
    // text above and below it. Where the vote agrees with the label nothing changes.
    float notStroke = nearLabel * clamp(1.0 - 2.0 * sign(local) * polarity, 0.0, 1.0);
    float strokeInk = smoothstep(0.10, 0.25, stroke) * neutral * (1.0 - notStroke);
    // The tint is the pixel's brightness, except for the page itself: in a large light area
    // (pol.b), whatever is as bright as the page there (pol.g) gets none. A white page would
    // otherwise lay a veil of tint over the whole view, and on the glasses that hides the room.
    // Anything darker than the page (pictures, darker cards) keeps its tint, and so does a bright
    // shape that is not large (buttons, icons, small cards).
    float isPage = pol.b * smoothstep(pol.g - 0.12, pol.g - 0.02, lc);
    // B carries the stroke fill in its upper three quarters and, in the lowest quarter, whether
    // the pixel is foreground at all (the brighter side on a dark background, the darker on a light
    // one). The composite pass needs that to close holes in the fill: where strokes meet, the shape
    // is wider than the test above reaches in every direction, which left dark nicks at the
    // junctions of large digits.
    float fg = max(smoothstep(0.0, 0.2, polarity * (lc - 0.5)) * neutral, smoothstep(0.0, 0.05, strokeInk));
    gl_FragColor = vec4(ink, lc * (1.0 - isPage), 0.25 * fg + 0.75 * strokeInk, edgePolarity * 0.5 + 0.5); // A: polarity, for the debug view
}
"""

        // HUD pass 0a, at 1/8 size: where a line of text sits on a filled shape. The vote of pass 0b
        // looks at ~170 px, and a button is smaller than that: on a dark page the vote takes a light
        // button for foreground (or ties, and flips from row to row), so the button's dark label
        // counted as background and came out as the glowing gaps between its letters. Here a line
        // of text is recognised by what it is at this scale: a band up to 24 px thick, darker (or
        // lighter) than what lies above and below it, that goes on to both sides, in a 40 px window
        // that is mostly one brightness. R: light text on a dark shape, G: dark text on a light one.
        // Pass 0b spreads both a little and hands them to the ink pass, which takes the foreground
        // side from them where they are set.
        const val FRAGMENT_HUD_LOCAL = """
precision mediump float;
varying vec2 vUv;
uniform sampler2D uBg;      // the picture at 1/8 size; A is the mean brightness of each 8 px square
uniform vec2 uTexel;        // one texel of uBg

const vec3 LUMA = vec3(0.299, 0.587, 0.114);

vec3 lightShape;    // is the 40 px window around a row a light shape with dark text on it? For the row
vec3 darkShape;     // above (x), this row (y) and the row below (z), each with its own window
float top;          // the brightest and the darkest 8 px square of this row's window
float bottom;

// One column of the line through here, two texels wide (16 px, read halfway between them, so that
// the space between two words is not a gap in the line), dx texels to the side. x: a thin dark
// band on a light shape, y: a thin light band on a dark one, z and w: nothing but the light or
// the dark shape itself.
vec4 column(float dx) {
    float v[9];
    for (int j = 0; j < 9; j++) {
        v[j] = texture2D(uBg, vUv + vec2(dx * uTexel.x, float(j - 4) * uTexel.y)).a;
    }
    vec4 c = vec4(0.0);
    for (int k = 3; k <= 5; k++) {
        // A band up to three texels thick: what lies two texels above and two or three below (or
        // the other way round) is on the other side of it.
        float brighter = max(min(v[k + 2], v[k - 2]), max(min(v[k + 2], v[k - 3]), min(v[k + 3], v[k - 2])));
        float darker = min(max(v[k + 2], v[k - 2]), min(max(v[k + 2], v[k - 3]), max(v[k + 3], v[k - 2])));
        c.x = max(c.x, lightShape[k - 3] * smoothstep(0.05, 0.12, brighter - v[k]));
        c.y = max(c.y, darkShape[k - 3] * smoothstep(0.05, 0.12, v[k] - darker));
    }
    c.z = lightShape.y * (1.0 - smoothstep(0.05, 0.12, top - min(v[2], min(v[4], v[6]))));
    c.w = darkShape.y * (1.0 - smoothstep(0.05, 0.12, max(v[2], max(v[4], v[6])) - bottom));
    return c;
}

// The line to one side of here: x for dark text, y for light. It has to go on through five
// columns, 8 px apart (48 px), without a break, as text or as the bare shape where a word ends,
// and two of them have to be text. That is what tells a label from the counters of large bold
// digits standing in a row (the gaps between the digits break the line) and from the notch where
// two thick strokes meet (a thin dark band on a light shape too, but a short one). Two letters
// are too short a line for this: "OK" on a button stays as it was.
vec2 line(float direction) {
    vec2 unbroken = vec2(1.0);
    vec2 run = vec2(0.0);
    vec2 text = vec2(0.0);
    for (int i = 0; i < 5; i++) {
        vec4 c = column(direction * (float(i) + 0.5));
        unbroken *= max(c.xy, c.zw);
        run += unbroken;
        text += unbroken * c.xy;
    }
    return smoothstep(4.0, 5.0, run) * smoothstep(1.0, 2.0, text);
}

void main() {
    float w[35];
    vec3 hi = vec3(0.0);
    vec3 lo = vec3(1.0);
    vec3 rough = vec3(0.0);
    for (int y = 0; y < 7; y++) {
        vec3 inside = vec3(y <= 4 ? 1.0 : 0.0, (y >= 1 && y <= 5) ? 1.0 : 0.0, y >= 2 ? 1.0 : 0.0);
        for (int x = 0; x < 5; x++) {
            vec4 t = texture2D(uBg, vUv + vec2(float(x - 2), float(y - 3)) * uTexel);
            w[y * 5 + x] = t.a;
            hi = max(hi, inside * t.a);
            lo = min(lo, mix(vec3(1.0), vec3(t.a), inside));
            // How far the one sample in the middle of an 8 px square is from the square's mean.
            rough += inside * abs(dot(t.rgb, LUMA) - t.a);
        }
    }
    lightShape = vec3(0.0);
    darkShape = vec3(0.0);
    vec3 below = vec3(0.0);
    vec3 above = vec3(0.0);
    for (int y = 0; y < 7; y++) {
        vec3 inside = vec3(y <= 4 ? 1.0 : 0.0, (y >= 1 && y <= 5) ? 1.0 : 0.0, y >= 2 ? 1.0 : 0.0);
        for (int x = 0; x < 5; x++) {
            vec3 l = (vec3(w[y * 5 + x]) - lo) / max(hi - lo, vec3(0.02));
            lightShape += inside * smoothstep(0.55, 0.75, l);
            darkShape += inside * (1.0 - smoothstep(0.25, 0.45, l));
            below += inside * (hi - w[y * 5 + x]);
            above += inside * (w[y * 5 + x] - lo);
        }
    }
    // The shape itself: at least half of the window is one brightness, and the rest is all on one
    // side of it. (A window of one brightness throughout holds no text; without the first factor
    // it would pass as a shape of either kind.)
    vec3 contrast = smoothstep(0.05, 0.12, hi - lo);
    lightShape = contrast * smoothstep(0.50, 0.60, lightShape / 25.0);
    darkShape = contrast * smoothstep(0.50, 0.60, darkShape / 25.0);
    // Text: what is not the shape is finer than 8 px, so a square's mean says little about the
    // sample in its middle. Thick strokes close together also leave a mostly light window with
    // dark in it, but that is solid at this scale.
    lightShape *= smoothstep(0.28, 0.40, rough / max(below, vec3(0.05)));
    darkShape *= smoothstep(0.28, 0.40, rough / max(above, vec3(0.05)));
    top = hi.y;
    bottom = lo.y;

    vec2 here = min(line(-1.0), line(1.0));
    gl_FragColor = vec4(here.y, here.x, 0.0, 1.0);
}
"""

        // HUD pass 0b, at 1/8 size: which side is foreground around each point, by majority vote.
        // The background is what covers most of the ~150 px around a point (a median, not an
        // average): big white digits or icon discs cover maybe a third of their surroundings, so
        // the dark panel still wins and they stay foreground; a dark toolbar covers most of its own
        // surroundings, so it counts as background and its text is foreground; a white page wins
        // everywhere on it. Averages failed exactly there: a large bright object dominated its own
        // average and became its own background, and its fill and outline broke up.
        const val FRAGMENT_HUD_POLARITY = """
precision mediump float;
varying vec2 vUv;
uniform sampler2D uBg;      // the picture at 1/8 size
uniform sampler2D uLocal;   // lines of text on filled shapes (see FRAGMENT_HUD_LOCAL)
uniform vec2 uTexel;        // one texel of uBg

const vec3 LUMA = vec3(0.299, 0.587, 0.114);

void main() {
    float dark = 0.0;
    float lightSum = 0.0;
    float around = 0.0;
    for (int y = -3; y <= 3; y++) {
        for (int x = -3; x <= 3; x++) {
            vec2 p = vUv + vec2(float(x), float(y)) * 3.0 * uTexel;  // 7x7 grid, 24 px steps at full size
            float l = dot(texture2D(uBg, p).rgb, LUMA);
            float isDark = step(l, 0.5);
            dark += isDark;
            lightSum += l * (1.0 - isDark);
            // The same spot blurred to the grid's spacing: together the taps average the whole window.
            around += dot(texture2D(uBg, p, 1.6).rgb, LUMA);
        }
    }
    // G: how bright the light side is here, i.e. the brightness of the page where a light page is
    // the background (white, or the light grey some pages use).
    float page = lightSum / max(49.0 - dark, 1.0);
    // B: how much this is a large light area, from the average brightness of the window (the
    // blurred taps: smooth, where the vote steps as its grid crosses an edge, which striped the
    // tint of a button). A page reaches 1 even under body text; a button, a list row or a card
    // under ~130 px stays at 0 and keeps its tint. The ink pass takes the tint off whatever is as
    // bright as G where B says page.
    float large = smoothstep(0.6, 0.8, around / 49.0);
    dark /= 49.0;
    // A: text on a filled shape, signed around 0.5 (above: light text on a dark shape, below: dark
    // text on a light one). Pass 0a marks a line except for its ends; the label itself is that
    // carried 36 px to both sides (no further, or it reaches the outline at the end of a short
    // button) and is the upper half of the magnitude. The lower half reaches 24 px further up and
    // down and 60 px to the sides: there the stroke test of the ink pass would take the shape
    // between the label and its own border for a thick stroke.
    vec2 label = vec2(0.0);
    vec2 reach = vec2(0.0);
    for (int y = -2; y <= 2; y++) {
        for (int x = -5; x <= 5; x++) {
            vec2 t = texture2D(uLocal, vUv + vec2(float(x), float(y)) * 1.5 * uTexel).rg;
            reach = max(reach, t);
            if (y == 0 && x >= -3 && x <= 3) label = max(label, t);
        }
    }
    // R: 1 = mostly dark (polarity +1), 0 = mostly light (polarity -1), 0.5 = a tie.
    float vote = smoothstep(0.35, 0.65, dark);
    // Both kinds can be found at one place: under a white label on a blue button, the strip of
    // button between the label and a white page is itself a thin dark band between two light
    // things. The one that says what the vote says anyway gives way to the other.
    vec2 agrees = vec2(vote, 1.0 - vote);
    label *= 1.0 - label.gr * agrees;
    reach *= 1.0 - reach.gr * agrees;
    gl_FragColor = vec4(vote, page, large, 0.5 + 0.25 * (label.r - label.g + reach.r - reach.g));
}
"""

        // HUD pass 2: one colour only. Ink at full strength, a halo from the ink's mipmaps (a smooth
        // blur for free; a ring of point samples left dotted copies of every stroke), and the
        // original brightness as a faint tint so fills don't vanish completely. The halo fades where
        // ink is dense, i.e. text: there it would only fill the gaps between letters; isolated
        // outlines keep it. Black is transparent on the glasses, so everything else lets the world through.
        const val FRAGMENT_HUD_COMPOSITE = """
precision mediump float;
varying vec2 vUv;
uniform sampler2D uInk;     // mipmapped
uniform vec3 uColor;
uniform float uFill;
uniform float uGlow;
uniform float uStroke;      // opacity of the wide-stroke fill (headlines, big digits, thick glyphs)
uniform int uDebug;         // 1: show the foreground polarity (white = dark background, black = light)
uniform vec2 uTexel;        // one output pixel

// The stroke fill out of the ink pass's B channel (its lowest quarter only says "foreground").
float strokeOf(float b) { return clamp((b - 0.25) / 0.75, 0.0, 1.0); }

void main() {
    if (uDebug == 1) { gl_FragColor = vec4(vec3(texture2D(uInk, vUv, -8.0).a), 1.0); return; }
    vec3 s = texture2D(uInk, vUv, -8.0).rgb;           // base level, unblurred
    float near = texture2D(uInk, vUv, 1.5).r;           // ~3 px blur
    float wide = texture2D(uInk, vUv, 3.0).r;           // ~8 px blur, also the local ink density
    float halo = 0.6 * near + 0.4 * wide;
    halo *= 1.0 - smoothstep(0.12, 0.35, wide);
    // Close holes in the stroke fill: a foreground pixel the stroke test missed, with stroke fill
    // around it (four blurred taps, 8 px out on the diagonals: about 30 px across and the same
    // whichever way the mip grid falls). That is a junction of strokes, or the strip along the
    // edge of a slanted stroke: the test reaches 19 px along four axes, less across a stroke that
    // lies between two of them, so on a stroke over 20 px wide its fill stops 2 to 3 px short of
    // the outline and left a thin dark streak. The strip has the fill on one side only and the
    // page on the other, so about a sixth of what surrounds it has to be fill for it to count,
    // not a quarter. The inside of a large shape has no fill around it and stays an outline, and
    // a gap between letters is not foreground.
    vec2 o = uTexel * 8.0;
    float around = strokeOf(0.25 * (texture2D(uInk, vUv + o, 3.0).b + texture2D(uInk, vUv - o, 3.0).b
        + texture2D(uInk, vUv + vec2(o.x, -o.y), 3.0).b + texture2D(uInk, vUv + vec2(-o.x, o.y), 3.0).b));
    float stroke = max(strokeOf(s.b), step(0.2, s.b) * smoothstep(0.14, 0.30, around));
    float level = max(max(s.r, halo * uGlow * 1.6), stroke * uStroke) + s.g * uFill;
    gl_FragColor = vec4(uColor * clamp(level, 0.0, 1.0), 1.0);
}
"""
    }
}
