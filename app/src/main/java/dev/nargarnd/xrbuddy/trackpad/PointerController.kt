package dev.nargarnd.xrbuddy.trackpad

import android.os.RemoteException
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import dev.nargarnd.xrbuddy.shell.IShellService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Virtual mouse pointer on the glasses display. Keeps the cursor position, forwards mouse events to
 * the shell service on a single worker thread (binder calls are synchronous), coalesces hover/drag
 * moves so a fast finger never queues up, and mirrors the position to the [CursorOverlay].
 */
class PointerController(
    private val shell: () -> IShellService?,
    val displayId: Int,
    val width: Int,
    val height: Int,
    private val overlay: CursorOverlay?,
    private val log: (String) -> Unit,
) {
    @Volatile var x: Float = width / 2f; private set
    @Volatile var y: Float = height / 2f; private set

    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "pointer").apply { isDaemon = true } }
    /**
     * Swallows submissions after release(): the trackpad may still deliver a trailing event. A shell
     * service that died during a call loses that event, with one log line, instead of the app.
     */
    private val worker = java.util.concurrent.Executor { r ->
        if (!executor.isShutdown) runCatching { executor.execute { guarded(r) } }
    }
    @Volatile private var goneLogged = false

    private fun guarded(r: Runnable) = try {
        r.run()
    } catch (e: RemoteException) {
        if (!goneLogged) log("Pointer: the shell service is gone ($e); events dropped until it is back")
        goneLogged = true
    }
    private val moveScheduled = AtomicBoolean(false)
    @Volatile private var dragging = false
    @Volatile private var dragDownTime = 0L

    init {
        overlay?.setPosition(x, y)
    }

    fun move(dx: Float, dy: Float) {
        x = (x + dx).coerceIn(0f, (width - 1).toFloat())
        y = (y + dy).coerceIn(0f, (height - 1).toFloat())
        overlay?.setPosition(x, y)
        scheduleMove()
    }

    private fun scheduleMove() {
        if (moveScheduled.compareAndSet(false, true)) {
            worker.execute {
                moveScheduled.set(false)
                val s = shell() ?: return@execute
                if (dragging) {
                    s.injectMouse(displayId, MotionEvent.ACTION_MOVE, x, y, MotionEvent.BUTTON_PRIMARY, 0f, 0f, dragDownTime)
                } else {
                    s.injectMouse(displayId, MotionEvent.ACTION_HOVER_MOVE, x, y, 0, 0f, 0f, 0L)
                }
            }
        }
    }

    fun click(button: Int = MotionEvent.BUTTON_PRIMARY) = worker.execute {
        overlay?.flash()
        shell()?.injectClick(displayId, x, y, button)
    }

    fun scroll(vertical: Float, horizontal: Float) = worker.execute {
        shell()?.injectMouse(displayId, MotionEvent.ACTION_SCROLL, x, y, 0, vertical, horizontal, 0L)
    }

    fun dragStart() {
        if (dragging) return
        dragging = true
        dragDownTime = SystemClock.uptimeMillis()
        overlay?.setDragging(true)
        worker.execute {
            val s = shell() ?: return@execute
            s.injectMouse(displayId, MotionEvent.ACTION_DOWN, x, y, MotionEvent.BUTTON_PRIMARY, 0f, 0f, dragDownTime)
            s.injectMouse(displayId, MotionEvent.ACTION_BUTTON_PRESS, x, y, MotionEvent.BUTTON_PRIMARY, 0f, 0f, dragDownTime)
        }
    }

    fun dragEnd() {
        if (!dragging) return
        val down = dragDownTime
        dragging = false
        overlay?.setDragging(false)
        worker.execute {
            val s = shell() ?: return@execute
            s.injectMouse(displayId, MotionEvent.ACTION_BUTTON_RELEASE, x, y, 0, 0f, 0f, down)
            s.injectMouse(displayId, MotionEvent.ACTION_UP, x, y, 0, 0f, 0f, down)
        }
    }

    fun key(keyCode: Int) = worker.execute {
        val ok = shell()?.injectKey(displayId, keyCode) ?: false
        if (!ok) log("key ${KeyEvent.keyCodeToString(keyCode)} failed (shell not bound?)")
    }

    /** `input text` targeted at the glasses display; spaces become %s as the tool expects. */
    fun typeText(text: String) = worker.execute {
        if (text.isEmpty()) return@execute
        val escaped = text.replace(" ", "%s").replace("'", "'\\''")
        shell()?.exec("input -d $displayId text '$escaped'")
    }

    fun release() {
        dragEnd()
        executor.shutdown()
    }
}
