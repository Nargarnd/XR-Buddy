package dev.nargarnd.xrbuddy.space.render

import dev.nargarnd.xrbuddy.space.render.SpaceChromeAtlas.Handle
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Where the controls of one window are: its handle bar and the handles on it, its close menu and its
 * corners. [SpaceView] draws them at these places and the pointer finds clicks with them, so a control
 * that moves here moves for both.
 *
 * Places are in the window's plane, in view pixels from the window's centre (x right, y up): what
 * [SpaceCamera.windowMatrix] takes as offsets and [SpaceCamera.hitPlane] gives back. The handles and the
 * corners are hit in a larger area than they are drawn, on purpose: [HANDLE_REACH_PX], [CLOSE_REACH_PX],
 * [CORNER_IN_PX] and [CORNER_OUT_PX] say by how much.
 *
 * One object is filled again for each window ([set]), so that a frame allocates nothing. Not thread
 * safe: the view and the pointer each have their own.
 */
class SpaceWindowLayout {
    /** A rectangle by its centre; for a handle, the square around its circle. */
    class Rect {
        var x = 0f; private set
        var y = 0f; private set
        var width = 0f; private set
        var height = 0f; private set

        internal fun set(x: Float, y: Float, width: Float, height: Float) {
            this.x = x; this.y = y; this.width = width; this.height = height
        }

        /** Whether ([u], [v]) is in the rectangle, its edges included. */
        fun contains(u: Float, v: Float): Boolean = abs(u - x) <= width / 2f && abs(v - y) <= height / 2f
    }

    /** The two halves of the close menu. */
    enum class MenuItem { Phone, App }

    /** The handle bar, and its part of the chrome's texture. */
    val bar = Rect()
    var barPart = SpaceChromeAtlas.BAR; private set

    /** The close menu, under the bar's right end; whether it is open is [SpaceScene.closeMenu]. */
    val menu = Rect()

    private val handles = Array(Handle.entries.size) { Rect() }
    private val corners = Array(4) { Rect() }
    private val menuItems = Array(MenuItem.entries.size) { Rect() }
    private var halfWidth = 0f
    private var halfHeight = 0f
    private var scale = 1f

    fun handle(h: Handle): Rect = handles[h.ordinal]

    /** The resize marker on corner [c] (0 top-left, 1 top-right, 2 bottom-left, 3 bottom-right): the same size at any scale. */
    fun corner(c: Int): Rect = corners[c]

    fun menuItem(i: MenuItem): Rect = menuItems[i.ordinal]

    /** The places for [w], until the next call. */
    fun set(w: SpaceScene.Window): SpaceWindowLayout {
        val part = SpaceChromeAtlas.barFor(w.width, w.height, w.left)
        val s = w.scale
        barPart = part; scale = s
        halfWidth = w.width * s / 2f; halfHeight = w.height * s / 2f

        val barY = -(w.height / 2f + SpaceChromeAtlas.BAR_GAP_PX + part.height / 2f) * s
        bar.set(0f, barY, part.width * s, part.height * s)
        val size = SpaceChromeAtlas.HANDLE_PX * s
        for (i in handles.indices) {
            handles[i].set((SpaceChromeAtlas.handleX(HANDLES[i], part.width) - part.width / 2f) * s, barY, size, size)
        }

        val m = SpaceChromeAtlas.CLOSE_MENU
        val menuX = (part.width - m.width) / 2f * s
        val menuY = barY - (part.height / 2f + SpaceChromeAtlas.CLOSE_MENU_GAP_PX + m.height / 2f) * s
        menu.set(menuX, menuY, m.width * s, m.height * s)
        menuItems[MenuItem.Phone.ordinal].set(menuX - m.width / 4f * s, menuY, m.width / 2f * s, m.height * s)
        menuItems[MenuItem.App.ordinal].set(menuX + m.width / 4f * s, menuY, m.width / 2f * s, m.height * s)

        val r = SpaceChromeAtlas.RESIZE
        for (c in corners.indices) {
            val x = halfWidth - r.width / 2f; val y = halfHeight - r.height / 2f
            corners[c].set(if (isRight(c)) x else -x, if (isBottom(c)) -y else y, r.width.toFloat(), r.height.toFloat())
        }
        return this
    }

    // ---- What a click at (u, v) is on --------------------------------------------------------------

    /** The half of the close menu, if it is open. */
    fun menuItemAt(u: Float, v: Float): MenuItem? = when {
        !menu.contains(u, v) -> null
        u < menu.x -> MenuItem.Phone
        else -> MenuItem.App
    }

    /** The handle, its circle and its reach. Where two reaches meet, the first in [Handle]'s order. */
    fun handleAt(u: Float, v: Float): Handle? = HANDLES.firstOrNull { h ->
        val r = handle(h)
        val reach = if (h == Handle.Close) CLOSE_REACH_PX else HANDLE_REACH_PX
        hypot(u - r.x, v - r.y) <= r.width / 2f + reach * scale
    }

    /** The corner that resizes the window (as [corner]), or null: [CORNER_IN_PX] and [CORNER_OUT_PX] around both edges. */
    fun cornerAt(u: Float, v: Float): Int? {
        val left = u in (-halfWidth - CORNER_OUT_PX)..(-halfWidth + CORNER_IN_PX)
        val right = u in (halfWidth - CORNER_IN_PX)..(halfWidth + CORNER_OUT_PX)
        val top = v in (halfHeight - CORNER_IN_PX)..(halfHeight + CORNER_OUT_PX)
        val bottom = v in (-halfHeight - CORNER_OUT_PX)..(-halfHeight + CORNER_IN_PX)
        if (!(left || right) || !(top || bottom)) return null
        return (if (right) 1 else 0) + (if (bottom) 2 else 0)
    }

    companion object {
        /** A handle is hit this much past its circle, Close further (the plan, 6.2); in the window's pixels. */
        const val HANDLE_REACH_PX = 12f
        const val CLOSE_REACH_PX = 20f
        /** A corner is hit this far into the window and this far out of it, in view pixels at any scale. */
        const val CORNER_IN_PX = 40f
        const val CORNER_OUT_PX = 16f

        private val HANDLES = Handle.entries.toTypedArray()

        fun isRight(corner: Int) = corner % 2 == 1
        fun isBottom(corner: Int) = corner >= 2
    }
}
