package dev.nargarnd.xrbuddy.trackpad

import android.graphics.Rect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The trackpad's surface on the phone's screen, for TalkBack (#172): while explore by touch is on,
 * touches there go to the surface as plain touches, so a TalkBack user can move the pointer.
 * [TrackpadView] says where it is; the key accessibility service passes the area to Android
 * (`AccessibilityService.setTouchExplorationPassthroughRegion`).
 */
object TouchPassthrough {
    private val _area = MutableStateFlow<Rect?>(null)
    /** The surface's area on the phone's screen, in pixels; null while no surface shows. */
    val area: StateFlow<Rect?> = _area

    /** Diag `a11y:passthrough:<on|off>`: whether the area is passed to Android at all (on by default). */
    val enabled = MutableStateFlow(true)

    fun show(rect: Rect) { if (_area.value != rect) _area.value = Rect(rect) }
    fun hide(rect: Rect?) { if (rect == null || _area.value == rect) _area.value = null }
}
