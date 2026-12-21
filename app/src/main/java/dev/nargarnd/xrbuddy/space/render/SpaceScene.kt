package dev.nargarnd.xrbuddy.space.render

/**
 * What [SpaceView] draws, set from the main thread and read by the GL thread once per frame. Each
 * field is replaced whole (an immutable value), never changed in place.
 */
class SpaceScene {
    /**
     * One window as the renderer needs it. [width] x [height] are the pixels of its display; at
     * [scale] 1 one of them is one pixel of the glasses at the window's centre. [yawDeg] (+ left)
     * and [pitchDeg] (+ up) are its direction; windows are drawn by [order], the focused one last.
     * [left]: its app left it, and its handle bar says so.
     */
    data class Window(
        val id: Int,
        val width: Int,
        val height: Int,
        val yawDeg: Float,
        val pitchDeg: Float,
        val scale: Float = 1f,
        val order: Int = 0,
        val focused: Boolean = false,
        val left: Boolean = false,
    )

    /** What the cursor is over; its disc is drawn at the size given (the plan, 4.2). */
    enum class CursorKind(val size: Float) { Grabbing(1.1f), Handle(1.2f), Window(1.0f), Empty(0.9f) }

    /** The cursor at ([x], [y]) view pixels from the top-left corner. */
    data class Cursor(val x: Float, val y: Float, val kind: CursorKind)

    @Volatile var windows: List<Window> = emptyList()
    @Volatile var cursor: Cursor? = null

    /**
     * What the cursor shows on a window: a handle drawn larger, or the resize marker on a corner
     * (0 top-left, 1 top-right, 2 bottom-left, 3 bottom-right).
     */
    data class Hover(val windowId: Int, val handle: SpaceChromeAtlas.Handle? = null, val corner: Int? = null)

    @Volatile var hover: Hover? = null

    /** The window whose close menu is open under its handle bar. */
    @Volatile var closeMenu: Int? = null

    /** The pose the view drew last, after the dead zone, and its shift: the pointer's rays follow what is seen. */
    val drawn = DrawnPose()

    class DrawnPose {
        private val q = floatArrayOf(1f, 0f, 0f, 0f)
        private var shiftX = 0f
        private var shiftY = 0f
        @Volatile var valid = false
            private set

        /** GL thread, each frame. */
        @Synchronized fun set(pose: FloatArray, dx: Float, dy: Float) {
            System.arraycopy(pose, 0, q, 0, 4); shiftX = dx; shiftY = dy; valid = true
        }

        /** Into [pose]: the orientation; returns the shift as (x, y) in [shift]. */
        @Synchronized fun get(pose: FloatArray, shift: FloatArray) {
            System.arraycopy(q, 0, pose, 0, 4); shift[0] = shiftX; shift[1] = shiftY
        }
    }

    /** Diag `space:fov`: the grid with this diagonal field of view instead of the model's; null for the model's. */
    @Volatile var fovOverrideDeg: Float? = null

    /** Head offsets in degrees (Settings › XR Space, Advanced): the ring higher or lower, and glasses that sit tilted. */
    @Volatile var pitchOffsetDeg = 0f
    @Volatile var rollOffsetDeg = 0f

    /** Strength of the sharpen on windows at scale 1 and above; 0 turns it off. */
    @Volatile var sharpen = DEFAULT_SHARPEN

    /** Diag `space:lead`: how far ahead the pose is predicted, in ms; null for the view's own value. */
    @Volatile var predictMs: Float? = null

    /** Tracking paused (Settings › XR Space): the picture stays as it was, as on a plain display. */
    @Volatile var paused = false

    /** While paused, the next frame takes the head pose once more (a recenter: the picture shows straight ahead). */
    @Volatile private var repose = false

    fun reposeOnce() { repose = true }

    /** The renderer: true once after [reposeOnce]. */
    fun takeRepose(): Boolean = repose.also { if (it) repose = false }

    /** While the head is still, the focused window at scale 1 is put on whole pixels. */
    @Volatile var pixelSnap = true

    /**
     * The dead zone: while the head only trembles, the picture holds still until the head is this
     * many pixels of the picture away; 0 turns it off (diag `space:hold:<px>`).
     */
    @Volatile var holdPx = DEFAULT_HOLD_PX

    /** The controls (status line, handle bars, dock) are drawn; diag `space:chrome` turns them off to compare. */
    @Volatile var chrome = true

    /** The status line's pill as Compose laid it out, in pixels (#151): what can lie over a window. */
    @Volatile var statusWidthPx = SpaceChromeAtlas.STATUS_TEXT_PX

    /** A notice is on the status line ("Close a window first"): it stays at full opacity, to be read. */
    @Volatile var statusNotice = false

    /** What the last frame drew, for diag `space:state` (#151): the empty space's hint, a faded status line. */
    @Volatile var hintDrawn = false
    @Volatile var statusFaded = false

    /** A window's marker at the picture's edge (#151): its centre in view pixels, its arrow's angle (radians, counterclockwise from right). */
    data class Marker(val windowId: Int, val x: Float, val y: Float, val angleRad: Float)

    /** The markers the last frame drew (the pointer hits them there); empty for none. */
    @Volatile var markers: List<Marker> = emptyList()

    /** Each window's marker slot in the chrome's texture ([SpaceChromeAtlas.MARKERS]), as the chrome drew them. */
    @Volatile var markerSlots: Map<Int, Int> = emptyMap()

    /** How far below the horizon the dock is; diag `space:dock:<deg>` sets it to tune. */
    @Volatile var dockPitchDeg = SpaceChromeAtlas.DOCK_PITCH_DEG

    companion object {
        /** (ref) A first value, to judge on the glasses and with tools/space-sim. */
        const val DEFAULT_SHARPEN = 0.25f
        /**
         * (ref) Judged on a worn Beast: about 0.14°. A held head stays inside it 78 % of the time;
         * at 3 px the picture crept more often and fine lines flickered more.
         */
        const val DEFAULT_HOLD_PX = 6f
        /** Below this scale a window is drawn through a mipmapped copy: minified text would shimmer. */
        const val MIPMAP_BELOW = 0.8f
        /** The scale range of a window, and how near 1 it snaps to 1. */
        const val MIN_SCALE = 0.5f
        const val MAX_SCALE = 2.2f
        const val SNAP_TO_ONE = 0.05f

        fun clampScale(s: Float): Float {
            val c = s.coerceIn(MIN_SCALE, MAX_SCALE)
            return if (kotlin.math.abs(c - 1f) <= SNAP_TO_ONE) 1f else c
        }
    }
}
