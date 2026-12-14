package dev.nargarnd.xrbuddy.space.render

/**
 * Where the space's own controls (mockup 2A) are in their one texture, and where they are drawn.
 * `SpaceChrome` draws them with Compose into a display of [WIDTH] x [HEIGHT] pixels; [SpaceView]
 * draws each part of that texture at its place. One pixel of the texture is one pixel of the
 * glasses (at a window's scale 1), so the parts are as sharp as the windows.
 */
object SpaceChromeAtlas {
    /** The chrome's texture in [SpaceSurfaces]; windows start at 1. */
    const val ID = 0

    const val WIDTH = 1024
    const val HEIGHT = 384

    /** A part of the texture, in its pixels from the top-left corner. */
    data class Part(val x: Int, val y: Int, val width: Int, val height: Int) {
        /** Into [out]: the part for the window shader's uUvRect (x, y from the bottom-left, width, height; 0..1). */
        fun uvRect(out: FloatArray) {
            out[0] = x.toFloat() / WIDTH
            out[1] = 1f - (y + height).toFloat() / HEIGHT
            out[2] = width.toFloat() / WIDTH
            out[3] = height.toFloat() / HEIGHT
        }
    }

    /** Head-locked, top-left: the tracking dot and the window count. */
    val STATUS = Part(0, 0, 520, 40)
    /** Under a landscape window of 1600 pixels: half its width (the plan, 4.2). */
    val BAR = Part(0, 48, 800, 64)
    /** Under a portrait window of 900 pixels: 0.95 of its width. */
    val BAR_PORTRAIT = Part(0, 120, 856, 64)
    /** Up to 6 apps, a separator, "+" and Recenter; the dock is centred in it, the rest is clear. */
    val DOCK = Part(0, 192, 880, 120)
    /** The handle bar of a window whose app left it (the plan, 5.2): the message instead of the grab bar. */
    val BAR_LEFT = Part(0, 320, 800, 64)

    val PARTS = listOf(STATUS, BAR, BAR_PORTRAIT, DOCK, BAR_LEFT)

    /** The status line's place on the picture, in pixels from its top-left corner: its text 40 px in (2A), after the pill's 14. */
    const val STATUS_LEFT_PX = 26f
    const val STATUS_TOP_PX = 36f

    /** The gap between a window and its handle bar, in the window's pixels (the plan, 4.2). */
    const val BAR_GAP_PX = 12f

    /**
     * (ref) The dock: straight ahead this far below the horizon, tilted back. A window at scale 1
     * reaches about 10.5° below and its handle bar 12.2° (Beast, 50° diagonal), so the dock sits under them, out of view
     * while the head looks straight ahead: a short look down brings it in. 17 was judged on the
     * glasses (20 was a little far); diag `space:dock:<deg>` tries others.
     */
    const val DOCK_PITCH_DEG = -17f
    const val DOCK_TILT_DEG = 24f

    /** The handle bar of a window [width] x [height] pixels; [left]: its app left it. */
    fun barFor(width: Int, height: Int, left: Boolean = false): Part = when {
        left -> BAR_LEFT
        height > width -> BAR_PORTRAIT
        else -> BAR
    }
}
