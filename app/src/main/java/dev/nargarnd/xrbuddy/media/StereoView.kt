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
            fun program(vs: String, fs: String): Program { programs++; return Program(vs, if (ShaderSets.failing == set) StereoShaders.FRAGMENT_BROKEN else fs) }
            val log = (context.applicationContext as? dev.nargarnd.xrbuddy.XrBuddyApp)?.log
            return try {
                when (set) {
                    ShaderSet.Plain -> plain = program(StereoShaders.VERTEX, StereoShaders.FRAGMENT_PLAIN)
                    ShaderSet.Depth -> {
                        immersive = program(StereoShaders.VERTEX_PICTURE, StereoShaders.FRAGMENT_IMMERSIVE)
                        depthGuide = program(StereoShaders.VERTEX_PICTURE, StereoShaders.FRAGMENT_DEPTH_GUIDE)
                        motionPass = program(StereoShaders.VERTEX_SCREEN, StereoShaders.FRAGMENT_MOTION)
                        pinMaskPass = program(StereoShaders.VERTEX_SCREEN, StereoShaders.FRAGMENT_PIN_MASK)
                        flowPass = program(StereoShaders.VERTEX_SCREEN, StereoShaders.FRAGMENT_FLOW)
                    }
                    ShaderSet.Hud -> {
                        hudInk = program(StereoShaders.VERTEX_PICTURE, StereoShaders.FRAGMENT_HUD_INK)
                        hudComposite = program(StereoShaders.VERTEX_SCREEN, StereoShaders.FRAGMENT_HUD_COMPOSITE)
                        hudPolarity = program(StereoShaders.VERTEX_SCREEN, StereoShaders.FRAGMENT_HUD_POLARITY)
                        hudSmall = program(StereoShaders.VERTEX, StereoShaders.FRAGMENT_HUD_SMALL)
                        hudLocal = program(StereoShaders.VERTEX_SCREEN, StereoShaders.FRAGMENT_HUD_LOCAL)
                        hudCopy = program(StereoShaders.VERTEX_PICTURE, StereoShaders.FRAGMENT_HUD_COPY)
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
                    GLES20.glUniform1i(p.uTaps, (2f * reachPx / StereoDebug.tapStep + 1f).toInt().coerceIn(8, StereoShaders.MAX_TAPS))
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
            GLES20.glUniform2f(depthGuide.uFlowRange, StereoShaders.FLOW_RX.toFloat() / MOTION_W, StereoShaders.FLOW_RY.toFloat() / MOTION_H)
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
                    prepProgram = linkProgram(StereoShaders.VERTEX_PREP, StereoShaders.FRAGMENT_PREP)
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
        /** Bounds of [Renderer.redrawDelayMs]: a 120 Hz desktop up to a 24 fps film, with slack. */
        const val MIN_REDRAW_DELAY_MS = 10L
        const val MAX_REDRAW_DELAY_MS = 60L

        /** The most frames taken at once after a rest; the queue behind the view holds fewer. */
        const val MAX_WAITING = 8
        /** Motion-map size: coarse on purpose, HUD elements are tens of pixels wide. */
        const val MOTION_W = 256
        const val MOTION_H = 144

        // Depth warp: one motion vector per 8x8 thumbnail texels (FRAGMENT_FLOW).
        const val FLOW_W = 32
        const val FLOW_H = 18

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
    }
}
