package dev.nargarnd.xrbuddy.space

import android.view.Surface
import dev.nargarnd.xrbuddy.shell.IShellService

/**
 * The virtual display of one XR Space window: a shell-owned display that hosts one full-screen
 * app, drawn into a surface of the space's renderer.
 */
object SpaceDisplay {
    /**
     * The flags of the work display (`Desktop3D`): PUBLIC, PRESENTATION, OWN_CONTENT_ONLY,
     * SUPPORTS_TOUCH, TRUSTED, OWN_DISPLAY_GROUP, ALWAYS_UNLOCKED. Not ROTATES_WITH_CONTENT (a window
     * turns only when the user turns it) and not DESTROY_CONTENT_ON_REMOVAL (an app whose window
     * closes moves to the phone and lives).
     */
    private const val BASE = 1 or 2 or 8 or 64 or 1024 or 2048 or 4096

    /** No ripples or haptics for the events the pointer injects. */
    private const val TOUCH_FEEDBACK_DISABLED = 0x2000

    /** The display keeps its own focused app, keyboard target and Back, apart from the other windows'. */
    private const val OWN_FOCUS = 0x4000

    const val FLAGS = BASE or TOUCH_FEEDBACK_DISABLED or OWN_FOCUS
    const val FLAGS_SHARED_FOCUS = BASE or TOUCH_FEEDBACK_DISABLED

    /** `setDisplayImePolicy`: no soft keyboard on the display; text comes from the phone. */
    const val IME_HIDE = 2

    /** `Display.FLAG_OWN_FOCUS` (hidden): set on a display whose own-focus flag took effect. */
    const val DISPLAY_FLAG_OWN_FOCUS = 1 shl 11

    /** A created display: its id, and whether the own-focus flag was among the flags it was created with. */
    data class Created(val displayId: Int, val ownFocus: Boolean)

    /**
     * Creates a window's display, asking for its own focus; when that is refused, once more without
     * the flag. Null when both are refused. That the flag took effect shows in the display's own
     * flags ([DISPLAY_FLAG_OWN_FOCUS]): a phone may create the display and leave the flag out.
     */
    fun create(shell: IShellService, name: String, width: Int, height: Int, densityDpi: Int, surface: Surface, hz: Float, log: (String) -> Unit): Created? {
        val own = shell.createVirtualDisplayAt(name, width, height, densityDpi, FLAGS, surface, hz)
        if (own >= 0) return Created(own, ownFocus = true)
        val shared = shell.createVirtualDisplayAt(name, width, height, densityDpi, FLAGS_SHARED_FOCUS, surface, hz)
        if (shared < 0) { log("Space display '$name': refused, with and without its own focus"); return null }
        log("Space display '$name': refused with its own focus, created without it")
        return Created(shared, ownFocus = false)
    }
}
