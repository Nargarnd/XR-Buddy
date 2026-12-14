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

    /** Diag `space:fov`: the grid with this diagonal field of view instead of the model's; null for the model's. */
    @Volatile var fovOverrideDeg: Float? = null

    /** Head offsets in degrees (Settings › XR Space › Advanced, later): the ring higher or lower, and glasses that sit tilted. */
    @Volatile var pitchOffsetDeg = 0f
    @Volatile var rollOffsetDeg = 0f

    /** Strength of the sharpen on windows at scale 1 and above; 0 turns it off. */
    @Volatile var sharpen = DEFAULT_SHARPEN

    /** Diag `space:lead`: how far ahead the pose is predicted, in ms; null for the view's own value. */
    @Volatile var predictMs: Float? = null

    /** While the head is still, the focused window at scale 1 is put on whole pixels. */
    @Volatile var pixelSnap = true

    /**
     * The dead zone: while the head only trembles, the picture holds still until the head is this
     * many pixels of the picture away; 0 turns it off (diag `space:hold:<px>`).
     */
    @Volatile var holdPx = DEFAULT_HOLD_PX

    /** The controls (status line, handle bars, dock) are drawn; diag `space:chrome` turns them off to compare. */
    @Volatile var chrome = true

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
