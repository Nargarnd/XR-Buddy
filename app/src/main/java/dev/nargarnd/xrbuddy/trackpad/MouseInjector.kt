package dev.nargarnd.xrbuddy.trackpad

import android.os.RemoteException
import android.view.MotionEvent
import dev.nargarnd.xrbuddy.shell.IShellService
import java.util.concurrent.Executors

/**
 * Sends a pointer's mouse events to the shell service, for the desktop's pointer and XR Space's: on
 * one worker thread (binder calls are synchronous), in the order of the gestures. Each event is
 * decided when the gesture happens, not when the worker gets to it, so a press or a release queued
 * later can't change an event before it. Moves are joined, so a fast finger never queues up.
 *
 * While the shell service is away its events are dropped; a call that finds it gone is logged once
 * until one works again.
 */
class MouseInjector(private val name: String, thread: String, private val shell: () -> IShellService?, private val log: (String) -> Unit) {
    /** A move to inject: a hover, or ([downTime] > 0) a drag's move with the button down. */
    data class Move(val displayId: Int, val x: Float, val y: Float, val downTime: Long = 0L)

    /** A move in the queue; a newer one replaces it until the worker takes it or something else is queued after it. */
    private class Queued(var move: Move)

    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, thread).apply { isDaemon = true } }
    private val lock = Any()

    /** The move at the end of the queue, which a newer one may still replace ([lock]). */
    private var last: Queued? = null

    /** Worker thread only. */
    private var goneLogged = false

    fun move(move: Move) {
        synchronized(lock) {
            last?.let { it.move = move; return }
            val queued = Queued(move).also { last = it }
            post { s ->
                // Taken before the service is looked at: a move while it is away must not hold up the next ones (#247).
                val m = synchronized(lock) { if (last === queued) last = null; queued.move }
                if (m.downTime > 0L) s?.injectMouse(m.displayId, MotionEvent.ACTION_MOVE, m.x, m.y, MotionEvent.BUTTON_PRIMARY, 0f, 0f, m.downTime)
                else s?.injectMouse(m.displayId, MotionEvent.ACTION_HOVER_MOVE, m.x, m.y, 0, 0f, 0f, 0L)
            }
        }
    }

    /** The primary button goes down at [at], whose [Move.downTime] names the drag. */
    fun press(at: Move) = call {
        it.injectMouse(at.displayId, MotionEvent.ACTION_DOWN, at.x, at.y, MotionEvent.BUTTON_PRIMARY, 0f, 0f, at.downTime)
        it.injectMouse(at.displayId, MotionEvent.ACTION_BUTTON_PRESS, at.x, at.y, MotionEvent.BUTTON_PRIMARY, 0f, 0f, at.downTime)
    }

    /** The button of the drag [press] started goes up at [at]. */
    fun release(at: Move) = call {
        it.injectMouse(at.displayId, MotionEvent.ACTION_BUTTON_RELEASE, at.x, at.y, 0, 0f, 0f, at.downTime)
        it.injectMouse(at.displayId, MotionEvent.ACTION_UP, at.x, at.y, 0, 0f, 0f, at.downTime)
    }

    fun scroll(displayId: Int, x: Float, y: Float, vertical: Float, horizontal: Float) = call {
        it.injectMouse(displayId, MotionEvent.ACTION_SCROLL, x, y, 0, vertical, horizontal, 0L)
    }

    /** [block] on the worker after everything queued so far; not at all while the service is away. */
    fun call(block: (IShellService) -> Unit) = run { it?.let(block) }

    /** [block] on the worker after everything queued so far, with null while the service is away. */
    fun run(block: (IShellService?) -> Unit) = synchronized(lock) {
        last = null // a later move comes after this, not in place of one before it
        post(block)
    }

    private fun post(block: (IShellService?) -> Unit) {
        // Closed: the trackpad may still deliver a trailing event.
        if (executor.isShutdown) return
        runCatching {
            executor.execute {
                val s = shell()
                try {
                    block(s)
                    if (s != null) goneLogged = false
                } catch (e: RemoteException) {
                    if (!goneLogged) log("$name: the shell service is gone ($e); events dropped until it is back")
                    goneLogged = true
                }
            }
        }
    }

    /** What is queued still goes out; nothing after it. */
    fun close() = executor.shutdown()
}
