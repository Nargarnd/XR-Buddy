package dev.nargarnd.xrbuddy.input

import android.view.MotionEvent
import kotlin.math.abs

/**
 * An external mouse's buttons and movement as the trackpad's gestures ([Out], the session's
 * `PointerSink`). A left press that comes up without moving is a click; one that moves more than
 * [SLOP_PX], or stays down for [HOLD_MS], is a drag that starts where the button went down. The
 * right and middle buttons click when they come up: secondary (context menu) and tertiary. The
 * side buttons arrive as Back and Forward keys, not here.
 *
 * Pure: the caller gives the time and the movement, with the mouse speed applied.
 */
internal class MouseGestures(private val out: Out) {

    interface Out {
        fun move(dx: Float, dy: Float)
        fun click(button: Int)
        fun dragStart()
        fun dragEnd()
    }

    private enum class Left { Up, Pending, Dragging }

    private var buttons = 0
    private var left = Left.Up
    private var downAt = 0L
    /** Movement while the left button is down and no drag has started: sent when one does, or after the click. */
    private var heldDx = 0f
    private var heldDy = 0f

    /** The left button is down and it is not yet known whether it clicks or drags. */
    val pending: Boolean get() = left == Left.Pending

    /** One mouse event: [buttons] is its `buttonState`, ([dx], [dy]) its movement. */
    fun onEvent(buttons: Int, dx: Float, dy: Float, now: Long) {
        val pressed = buttons and this.buttons.inv()
        val released = this.buttons and buttons.inv()
        this.buttons = buttons
        if (pressed and MotionEvent.BUTTON_PRIMARY != 0) {
            left = Left.Pending
            downAt = now
            heldDx = 0f
            heldDy = 0f
        }
        if (dx != 0f || dy != 0f) {
            if (left == Left.Pending) {
                heldDx += dx
                heldDy += dy
                if (abs(heldDx) + abs(heldDy) > SLOP_PX) startDrag()
            } else {
                out.move(dx, dy)
            }
        }
        if (released and MotionEvent.BUTTON_PRIMARY != 0) {
            when (left) {
                Left.Pending -> { out.click(MotionEvent.BUTTON_PRIMARY); flushHeld() }
                Left.Dragging -> out.dragEnd()
                Left.Up -> Unit
            }
            left = Left.Up
        }
        if (released and MotionEvent.BUTTON_SECONDARY != 0) out.click(MotionEvent.BUTTON_SECONDARY)
        if (released and MotionEvent.BUTTON_TERTIARY != 0) out.click(MotionEvent.BUTTON_TERTIARY)
    }

    /** The left button held still for [HOLD_MS] starts a drag (an app's long press). True when it did. */
    fun tick(now: Long): Boolean {
        if (left != Left.Pending || now - downAt < HOLD_MS) return false
        startDrag()
        return true
    }

    /** Passthrough stops or the target changes: a drag in progress ends, the buttons count as up. */
    fun reset() {
        if (left == Left.Dragging) out.dragEnd()
        left = Left.Up
        buttons = 0
        heldDx = 0f
        heldDy = 0f
    }

    private fun startDrag() {
        out.dragStart()
        left = Left.Dragging
        flushHeld()
    }

    private fun flushHeld() {
        if (heldDx != 0f || heldDy != 0f) out.move(heldDx, heldDy)
        heldDx = 0f
        heldDy = 0f
    }

    companion object {
        /** Movement, in pointer pixels, that turns a left press into a drag. */
        const val SLOP_PX = 6f
        /** A left press held still this long is a drag. */
        const val HOLD_MS = 500L
    }
}
