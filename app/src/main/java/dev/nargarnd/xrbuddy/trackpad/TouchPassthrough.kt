package dev.nargarnd.xrbuddy.trackpad

import android.graphics.Rect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The trackpad's surface on the phone's screen, for TalkBack (#172): while explore by touch is on,
 * touches there go to the surface as plain touches, so a TalkBack user can move the pointer.
 * [TrackpadView] says where it is; the key accessibility service passes the area to Android
 * (`AccessibilityService.setTouchExplorationPassthroughRegion`). While something covers the surface
 * (a panel over it, a tour's popup, the lock blocker) the area is not passed: TalkBack's own touch
 * handling must reach what covers it. Main thread.
 */
object TouchPassthrough {
    private val areas = LinkedHashMap<Any, Rect>()
    private val covers = HashSet<Any>()
    private val _area = MutableStateFlow<Rect?>(null)

    /** The area to pass now, in screen pixels: the newest surface's, while nothing covers it; else null. */
    val area: StateFlow<Rect?> = _area

    /** Diag `a11y:passthrough:<on|off>`: whether the area is passed to Android at all (on by default). */
    val enabled = MutableStateFlow(true)

    /** [owner]'s surface shows at [rect] (screen pixels); null: it no longer shows. Each owner has its own. */
    fun set(owner: Any, rect: Rect?) {
        areas.remove(owner)
        if (rect != null) areas[owner] = Rect(rect)
        update()
    }

    /** [owner] covers the surface ([on]), or no longer does. */
    fun cover(owner: Any, on: Boolean) {
        if (on) covers += owner else covers -= owner
        update()
    }

    private fun update() {
        val next = areas.values.lastOrNull()?.takeIf { covers.isEmpty() }
        if (next != _area.value) _area.value = next?.let { Rect(it) }
    }

    /** For the diag: the surfaces and covers known. */
    fun describe(): String = "${areas.size} surface(s), ${covers.size} cover(s)"
}

/** While [active], the composition this is in covers the trackpad's surface (#172). */
@Composable
fun CoverTouchPassthrough(active: Boolean) {
    val token = remember { Any() }
    DisposableEffect(active) {
        TouchPassthrough.cover(token, active)
        onDispose { TouchPassthrough.cover(token, false) }
    }
}
