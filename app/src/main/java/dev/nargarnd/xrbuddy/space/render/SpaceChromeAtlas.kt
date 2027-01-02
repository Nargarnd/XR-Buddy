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
    const val HEIGHT = 592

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

    /** Head-locked, top-left: the tracking dot and the window count, or a notice (the texture's width: a notice is a sentence). */
    val STATUS = Part(0, 0, WIDTH, 40)
    /** Under a landscape window of 1600 pixels: half its width (the plan, 4.2). */
    val BAR = Part(0, 48, 800, 64)
    /** Under a portrait window of 900 pixels: 0.95 of its width. */
    val BAR_PORTRAIT = Part(0, 120, 856, 64)
    /** Up to 6 apps, Moonlight, a separator and the dock's own buttons ([DOCK_BUTTONS]); the dock is centred in it, the rest is clear. */
    val DOCK = Part(0, 192, WIDTH, 120)
    /** The handle bar of a window whose app left it (the plan, 5.2): the message instead of the grab bar. */
    val BAR_LEFT = Part(0, 320, 800, 64)
    /** Under a handle bar, by its Close: "Move to phone" on the left half, "Close app" on the right (the plan, 5.6). */
    val CLOSE_MENU = Part(0, 392, 420, 64)
    /** The gap between a handle bar and its close menu, in the window's pixels. */
    const val CLOSE_MENU_GAP_PX = 8f
    /** The resize marker, drawn for the bottom-right corner and mirrored for the others. */
    val RESIZE = Part(440, 392, 48, 48)
    /** Head-locked in the middle of an empty space: how to open a window (#151). */
    val HINT = Part(0, 464, WIDTH, 48)
    /**
     * The markers of windows out of view (#151), one slot for each window the space can hold, in
     * the order the windows opened: a circle with the app's icon.
     */
    val MARKERS = List(6) { Part(it * (SpaceMarkers.SIZE_PX + 8), 520, SpaceMarkers.SIZE_PX, SpaceMarkers.SIZE_PX) }
    /**
     * The windows in the marker slots after a change: [slots] held these window ids (null: free),
     * [windows] are open now. A window keeps its slot; a closed one frees it; a new one takes the
     * lowest free slot. Windows past the slots get none.
     */
    fun markerSlots(slots: List<Int?>, windows: List<Int>): List<Int?> {
        val out = slots.map { id -> id?.takeIf { it in windows } }.toMutableList()
        for (id in windows) {
            if (id in out) continue
            val free = out.indexOf(null)
            if (free < 0) break
            out[free] = id
        }
        return out
    }

    /** A marker's arrow, pointing right; drawn turned toward its window. */
    val ARROW = Part(496, 392, SpaceMarkers.ARROW_PX, SpaceMarkers.ARROW_PX)

    val PARTS = listOf(STATUS, BAR, BAR_PORTRAIT, DOCK, BAR_LEFT, CLOSE_MENU, RESIZE, HINT, ARROW) + MARKERS

    /** The status line's text is this wide at most, in the picture's pixels, for [SpaceView]'s check of what lies under it. */
    const val STATUS_TEXT_PX = 460f
    /** A window under the status line: the line is drawn this faint, so it does not cover the window (#151). */
    const val STATUS_OVER_WINDOW_OPACITY = 0.3f
    /** The hint's centre, as a share of the picture's height from its top: above the middle, clear of the cursor's start. */
    const val HINT_Y_SHARE = 0.42f

    /** The handles of a handle bar (the plan, 4.2). */
    enum class Handle { Back, Rotate, Close }

    /** A handle's circle, and the padding of the bar around them, in the bar's pixels. */
    const val HANDLE_PX = 48
    const val BAR_PAD_PX = 8
    const val HANDLE_GAP_PX = 10

    /** The centre of [handle] in a bar [barWidth] wide, from the bar's left edge. */
    fun handleX(handle: Handle, barWidth: Int): Float = when (handle) {
        Handle.Back -> BAR_PAD_PX + HANDLE_PX / 2f
        Handle.Close -> barWidth - BAR_PAD_PX - HANDLE_PX / 2f
        Handle.Rotate -> barWidth - BAR_PAD_PX - HANDLE_PX - HANDLE_GAP_PX - HANDLE_PX / 2f
    }

    private val handleParts = HashMap<Pair<Part, Handle>, Part>()

    /** The part of [bar]'s texture that holds [handle]'s circle (drawn larger under the cursor). */
    fun handlePart(bar: Part, handle: Handle): Part = handleParts.getOrPut(bar to handle) {
        Part(bar.x + (handleX(handle, bar.width) - HANDLE_PX / 2f).toInt(), bar.y + (bar.height - HANDLE_PX) / 2, HANDLE_PX, HANDLE_PX)
    }

    /** What is in the dock: the favourites and Moonlight, then its own buttons ([DOCK_BUTTONS]). */
    sealed interface DockItem {
        data class App(val index: Int) : DockItem
        /** XR Buddy's Moonlight, in a window (#132): after the favourites, always there. */
        data object Moonlight : DockItem
        /** "+": all apps. */
        data object Add : DockItem
        data object Recenter : DockItem
    }

    /** The dock's own buttons, after the favourites, in their order (SpaceChrome's Dock draws them so). */
    val DOCK_BUTTONS: List<DockItem> = listOf(DockItem.Add, DockItem.Recenter)

    /** A dock button's size and the dock's layout (SpaceChrome's Dock). */
    const val DOCK_BUTTON_PX = 72
    const val DOCK_GAP_PX = 18
    const val DOCK_PAD_PX = 24
    /** The dock's padding above and below its buttons. */
    const val DOCK_PAD_Y_PX = 18
    /** The line between Moonlight and the dock's own buttons. */
    const val DOCK_SEPARATOR_PX = 1

    /** The dock's buttons with [apps] favourites, each with its centre from the dock part's centre (x right). */
    fun dockItems(apps: Int): List<Pair<DockItem, Float>> {
        // Apps and Moonlight, the separator, then the dock's own buttons, all DOCK_GAP_PX apart.
        val widths = List(apps + 1) { DOCK_BUTTON_PX } + listOf(DOCK_SEPARATOR_PX) + List(DOCK_BUTTONS.size) { DOCK_BUTTON_PX }
        val total = DOCK_PAD_PX * 2 + widths.sum() + DOCK_GAP_PX * (widths.size - 1)
        var x = -total / 2f + DOCK_PAD_PX
        val centres = widths.map { w -> (x + w / 2f).also { x += w + DOCK_GAP_PX } }
        val items = List(apps) { DockItem.App(it) as DockItem } + DockItem.Moonlight + DOCK_BUTTONS
        val buttons = centres.filterIndexed { i, _ -> i != apps + 1 }
        return items.zip(buttons)
    }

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

    /**
     * While tracking is paused the picture does not follow the head, and a dock fixed in the room
     * can be out of it (#136): the dock is drawn fixed on the picture instead, centred at its
     * bottom edge, at [PAUSED_DOCK_SCALE] and [PAUSED_DOCK_BOTTOM_PX] above the edge. At that size
     * it fits under the handle bar of a window at scale 1 in the middle of the picture.
     */
    const val PAUSED_DOCK_SCALE = 0.6f
    const val PAUSED_DOCK_BOTTOM_PX = 4f

    /** The centre of the dock's part while paused, on a picture [viewW] x [viewH] pixels: x, then y from the top. */
    fun pausedDockX(viewW: Int): Float = viewW / 2f
    fun pausedDockY(viewH: Int): Float = viewH - PAUSED_DOCK_BOTTOM_PX - DOCK.height * PAUSED_DOCK_SCALE / 2f

    /**
     * The dock's button at the picture's pixel ([x], [y]) while paused, with [apps] favourites; a
     * button is hit within [reachPx] of its square, in the dock's own pixels. Null for none.
     */
    fun pausedDockItemAt(x: Float, y: Float, viewW: Int, viewH: Int, apps: Int, reachPx: Float): DockItem? {
        val lx = (x - pausedDockX(viewW)) / PAUSED_DOCK_SCALE
        val ly = (y - pausedDockY(viewH)) / PAUSED_DOCK_SCALE
        val half = DOCK_BUTTON_PX / 2f + reachPx
        if (kotlin.math.abs(ly) > half) return null
        return dockItems(apps).firstOrNull { (_, cx) -> kotlin.math.abs(lx - cx) <= half }?.first
    }

    /** The handle bar of a window [width] x [height] pixels; [left]: its app left it. */
    fun barFor(width: Int, height: Int, left: Boolean = false): Part = when {
        left -> BAR_LEFT
        height > width -> BAR_PORTRAIT
        else -> BAR
    }
}
