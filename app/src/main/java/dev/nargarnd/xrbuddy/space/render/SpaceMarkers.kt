package dev.nargarnd.xrbuddy.space.render

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The markers at the edge of the picture for windows out of view (#151): a circle with the app's
 * icon and an arrow toward the window. [place] says where each goes, from the window's direction
 * as seen from the middle of the picture; [SpaceView] draws them there and the pointer hits them
 * there. Pure, for tests.
 */
object SpaceMarkers {
    /** The circle and the arrow beside it, in the picture's pixels. */
    const val SIZE_PX = 64
    const val ARROW_PX = 28

    /** From the picture's edges to a marker's centre: room for the arrow outside the circle. */
    const val INSET_PX = 72f
    /** The same at the top: under the status line. */
    const val TOP_INSET_PX = 120f

    /** Markers on one edge are at least their size and this gap apart. */
    const val GAP_PX = 8f
    private const val STEP_PX = SIZE_PX + GAP_PX

    /** How far past its circle the cursor still hits a marker. */
    const val HIT_PAD_PX = 8f

    /** The arrow's centre from the marker's centre, toward the window. */
    const val ARROW_OFFSET_PX = SIZE_PX / 2f + ARROW_PX / 2f + 2f

    /** A window off the picture, toward ([dx], [dy]) from the picture's middle: x right, y up, any length. */
    data class Off(val windowId: Int, val dx: Float, val dy: Float)

    /**
     * The way to [windowId] from the middle of a picture [viewW] x [viewH], from its window's
     * matrix ([SpaceCamera.windowMatrix]): the window's centre through the camera, before the
     * divide by w. Its x and y are those of the centre in the camera's frame, scaled alike on both
     * axes, so they point the way to turn, also for a window behind the wearer.
     */
    fun off(windowId: Int, windowMatrix: FloatArray, viewW: Int, viewH: Int): Off =
        Off(windowId, windowMatrix[12] * viewW, windowMatrix[13] * viewH)

    /**
     * Where the markers of [off] go on a picture [viewW] x [viewH] pixels, in the same order: on
     * the rectangle the insets leave, where the line from the middle toward each window meets it.
     * Markers on one edge are moved apart along it, inside its ends; the top and bottom edges stop
     * one step short of the corners, so they never meet a side's markers there. A marker's arrow
     * points from the middle toward its window.
     */
    fun place(off: List<Off>, viewW: Int, viewH: Int): List<SpaceScene.Marker> {
        val cx = viewW / 2f; val cy = viewH / 2f
        val left = INSET_PX; val right = viewW - INSET_PX
        val top = TOP_INSET_PX; val bottom = viewH - INSET_PX
        val n = off.size
        val x = FloatArray(n); val y = FloatArray(n); val angle = FloatArray(n)
        // 0 left, 1 right, 2 top, 3 bottom.
        val edge = IntArray(n)
        for ((i, o) in off.withIndex()) {
            val len = hypot(o.dx, o.dy)
            val dx = if (len < 1e-6f) 1f else o.dx / len
            val dy = if (len < 1e-6f) 0f else o.dy / len
            angle[i] = atan2(dy, dx)
            // The nearest of the rectangle's edges along the line (y down on the picture).
            val tx = if (abs(dx) < 1e-6f) Float.MAX_VALUE else (if (dx > 0) right - cx else cx - left) / abs(dx)
            val ty = if (abs(dy) < 1e-6f) Float.MAX_VALUE else (if (dy > 0) cy - top else bottom - cy) / abs(dy)
            val t = min(tx, ty)
            x[i] = (cx + dx * t).coerceIn(left, right)
            y[i] = (cy - dy * t).coerceIn(top, bottom)
            edge[i] = if (tx <= ty) (if (dx < 0) 0 else 1) else (if (dy > 0) 2 else 3)
        }
        for (e in 0..3) {
            val members = (0 until n).filter { edge[it] == e }
            if (members.isEmpty()) continue
            val side = e < 2
            val along = if (side) y else x
            val lo = if (side) top else left + STEP_PX
            val hi = if (side) bottom else right - STEP_PX
            pack(members.sortedBy { along[it] }, along, lo, hi)
        }
        return List(n) { SpaceScene.Marker(off[it].windowId, x[it], y[it], angle[it]) }
    }

    /** The positions [pos] of [order] (sorted by position) at least a step apart, inside [lo]..[hi]. */
    private fun pack(order: List<Int>, pos: FloatArray, lo: Float, hi: Float) {
        for (k in order.indices) {
            pos[order[k]] = pos[order[k]].coerceIn(lo, hi)
            if (k > 0) pos[order[k]] = max(pos[order[k]], pos[order[k - 1]] + STEP_PX)
        }
        // Past the far end: back from it.
        for (k in order.indices.reversed()) {
            val limit = if (k == order.lastIndex) hi else pos[order[k + 1]] - STEP_PX
            pos[order[k]] = min(pos[order[k]], limit)
        }
    }

    /** The marker under the picture's pixel ([x], [y]), or null. */
    fun at(markers: List<SpaceScene.Marker>, x: Float, y: Float): SpaceScene.Marker? =
        markers.firstOrNull { hypot(it.x - x, it.y - y) <= SIZE_PX / 2f + HIT_PAD_PX }
}
