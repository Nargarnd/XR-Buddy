package dev.nargarnd.xrbuddy.trackpad

import android.view.MotionEvent

/**
 * Where the trackpad's gestures go: [PointerController] on a display (the glasses, or the 3D
 * desktop's), or XR Space's pointer while the space is open (`SpacePointer`). The trackpad talks to
 * the session's current one and its gestures stay the same.
 */
interface PointerSink {
    fun move(dx: Float, dy: Float)
    fun click(button: Int = MotionEvent.BUTTON_PRIMARY)
    /** Mouse wheel ticks; also while a drag is held (XR Space resizes a window it holds). */
    fun scroll(vertical: Float, horizontal: Float)
    fun dragStart()
    fun dragEnd()
    fun key(keyCode: Int)
    fun typeText(text: String)
    /** The display that keys go to: the glasses' (or the 3D desktop's), or in XR Space the focused window's; -1 for none. */
    val keyDisplayId: Int
}
