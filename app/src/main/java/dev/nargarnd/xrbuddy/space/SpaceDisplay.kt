package dev.nargarnd.xrbuddy.space

import android.view.Display
import android.view.Surface
import dev.nargarnd.xrbuddy.desktop.Desktop3D
import dev.nargarnd.xrbuddy.shell.IShellService

/**
 * The virtual display of one XR Space window: a shell-owned display that hosts one full-screen
 * app, drawn into a surface of the space's renderer.
 */
object SpaceDisplay {
    /** No ripples or haptics for the events the pointer injects (`VIRTUAL_DISPLAY_FLAG_TOUCH_FEEDBACK_DISABLED`). */
    private const val TOUCH_FEEDBACK_DISABLED = 0x2000

    /**
     * The display keeps its own focused app, keyboard target and Back, apart from the other windows'
     * (`VIRTUAL_DISPLAY_FLAG_OWN_FOCUS`). Android does not refuse a display over this flag: where it
     * does not grant it, the display is created without it ([hasOwnFocus] tells).
     */
    private const val OWN_FOCUS = 0x4000

    /**
     * The work display's flags, plus the two above. So not ROTATES_WITH_CONTENT (a window turns only
     * when the user turns it) and not DESTROY_CONTENT_ON_REMOVAL (an app whose window closes moves to
     * the phone and lives).
     */
    const val FLAGS = Desktop3D.FLAGS or TOUCH_FEEDBACK_DISABLED or OWN_FOCUS

    /** `Display.FLAG_OWN_FOCUS` (hidden). */
    private const val DISPLAY_FLAG_OWN_FOCUS = 1 shl 11

    /** `setDisplayImePolicy`: no soft keyboard on the display; text comes from the phone. */
    const val IME_HIDE = 2

    /** Creates a window's display; -1 when the system refuses it (the shell's log says why). */
    fun create(shell: IShellService, name: String, width: Int, height: Int, densityDpi: Int, surface: Surface, hz: Float): Int =
        shell.createVirtualDisplayAt(name, width, height, densityDpi, FLAGS, surface, hz)

    /** Whether [display], created by [create], got its own focus. */
    fun hasOwnFocus(display: Display): Boolean = display.flags and DISPLAY_FLAG_OWN_FOCUS != 0
}
