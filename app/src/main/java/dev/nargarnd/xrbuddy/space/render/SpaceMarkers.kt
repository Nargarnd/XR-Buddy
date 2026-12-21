package dev.nargarnd.xrbuddy.space.render

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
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

    /** Markers nearer than their size and this gap are moved apart along their edge. */
    const val GAP_PX = 8f

    /** How far past its circle the cursor still hits a marker. */
    const val HIT_PAD_PX = 8f

    /** The arrow's centre from the marker's centre, toward the window. */
    const val ARROW_OFFSET_PX = SIZE_PX / 2f + ARROW_PX / 2f + 2f

    /** A window off the picture, toward ([dx], [dy]) from the picture's middle: x right, y up, any length. */
    data class Off(val windowId: Int, val dx: Float, val dy: Float)

    /**
     * Where the markers of [off] go on a picture [viewW] x [viewH] pixels: on the rectangle the
     * insets leave, where the line from the middle toward each window meets it, and apart from each
     * other. A marker's arrow points from the middle toward its window.
     */
    fun place(off: List<Off>, viewW: Int, viewH: Int): List<SpaceScene.Marker> {
        val cx = viewW / 2f; val cy = viewH / 2f
        val left = INSET_PX; val right = viewW - INSET_PX
        val top = TOP_INSET_PX; val bottom = viewH - INSET_PX
        val out = ArrayList<SpaceScene.Marker>(off.size)
        for (o in off) {
            val len = hypot(o.dx, o.dy)
            val dx = if (len < 1e-6f) 1f else o.dx / len
            val dy = if (len < 1e-6f) 0f else o.dy / len
            // The nearest of the rectangle's edges along the line (y down on the picture).
            val tx = if (abs(dx) < 1e-6f) Float.MAX_VALUE else (if (dx > 0) right - cx else cx - left) / abs(dx)
            val ty = if (abs(dy) < 1e-6f) Float.MAX_VALUE else (if (dy > 0) cy - top else bottom - cy) / abs(dy)
            val t = min(tx, ty)
            var x = (cx + dx * t).coerceIn(left, right)
            var y = (cy - dy * t).coerceIn(top, bottom)
            // On a side edge a marker moves up or down to clear the others; on the top or bottom, sideways.
            val onSide = tx <= ty
            repeat(out.size + 1) {
                val near = out.firstOrNull { hypot(it.x - x, it.y - y) < SIZE_PX + GAP_PX } ?: return@repeat
                val step = SIZE_PX + GAP_PX
                if (onSide) y = (near.y + if (y >= near.y && near.y + step <= bottom) step else -step).coerceIn(top, bottom)
                else x = (near.x + if (x >= near.x && near.x + step <= right) step else -step).coerceIn(left, right)
            }
            out += SpaceScene.Marker(o.windowId, x, y, atan2(dy, dx))
        }
        return out
    }

    /** The marker under the picture's pixel ([x], [y]), or null. */
    fun at(markers: List<SpaceScene.Marker>, x: Float, y: Float): SpaceScene.Marker? =
        markers.firstOrNull { hypot(it.x - x, it.y - y) <= SIZE_PX / 2f + HIT_PAD_PX }
}
