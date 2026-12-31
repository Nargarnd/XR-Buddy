package dev.nargarnd.xrbuddy.trackpad

import android.os.SystemClock
import android.view.KeyEvent
import dev.nargarnd.xrbuddy.shell.IShellService

/**
 * Virtual mouse pointer on the glasses display. Keeps the cursor position, forwards mouse events to
 * the shell service through a [MouseInjector], and mirrors the position to the [CursorOverlay].
 */
class PointerController(
    shell: () -> IShellService?,
    val displayId: Int,
    val width: Int,
    val height: Int,
    private val overlay: CursorOverlay?,
    private val log: (String) -> Unit,
) : PointerSink {
    override val keyDisplayId: Int get() = displayId

    @Volatile var x: Float = width / 2f; private set
    @Volatile var y: Float = height / 2f; private set

    private val mouse = MouseInjector("Pointer", "pointer", shell, log)

    /** When the button of the drag under way went down; 0: no drag. */
    @Volatile private var dragDownTime = 0L

    init {
        overlay?.setPosition(x, y)
    }

    private fun here() = MouseInjector.Move(displayId, x, y, dragDownTime)

    override fun move(dx: Float, dy: Float) {
        x = (x + dx).coerceIn(0f, (width - 1).toFloat())
        y = (y + dy).coerceIn(0f, (height - 1).toFloat())
        overlay?.setPosition(x, y)
        mouse.move(here())
    }

    override fun click(button: Int) {
        val at = here()
        mouse.run {
            overlay?.flash()
            it?.injectClick(displayId, at.x, at.y, button)
        }
    }

    /** Not while a drag is held: the wheel would turn under a pressed button. */
    override fun scroll(vertical: Float, horizontal: Float) {
        if (dragDownTime == 0L) mouse.scroll(displayId, x, y, vertical, horizontal)
    }

    override fun dragStart() {
        if (dragDownTime != 0L) return
        dragDownTime = SystemClock.uptimeMillis()
        overlay?.setDragging(true)
        mouse.press(here())
    }

    override fun dragEnd() {
        if (dragDownTime == 0L) return
        val at = here()
        dragDownTime = 0L
        overlay?.setDragging(false)
        mouse.release(at)
    }

    override fun key(keyCode: Int) = mouse.run {
        val ok = it?.injectKey(displayId, keyCode) ?: false
        if (!ok) log("key ${KeyEvent.keyCodeToString(keyCode)} failed (shell not bound?)")
    }

    /** `input text` targeted at the glasses display; spaces become %s as the tool expects. */
    override fun typeText(text: String) {
        if (text.isEmpty()) return
        val escaped = text.replace(" ", "%s").replace("'", "'\\''")
        mouse.call { it.exec("input -d $displayId text '$escaped'") }
    }

    fun release() {
        dragEnd()
        mouse.close()
    }
}
