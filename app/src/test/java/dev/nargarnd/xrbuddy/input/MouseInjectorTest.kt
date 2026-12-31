package dev.nargarnd.xrbuddy.input

import android.view.MotionEvent
import dev.nargarnd.xrbuddy.shell.IShellService
import dev.nargarnd.xrbuddy.trackpad.MouseInjector
import dev.nargarnd.xrbuddy.trackpad.MouseInjector.Move
import org.junit.Assert.assertEquals
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The order and the content of the mouse events when the shell service is slow or away (#247, #252). */
class MouseInjectorTest {
    private val sent = Collections.synchronizedList(mutableListOf<String>())

    /** A shell service that only writes down the events, as "action x downTime". */
    private val shell = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(IShellService::class.java)) { _, m, args ->
        when (m.name) {
            "injectMouse" -> { sent += "${NAMES[args[1]]} ${(args[2] as Float).toInt()} ${args[7]}"; true }
            "injectClick" -> { sent += "click ${(args[1] as Float).toInt()}"; true }
            else -> error("not expected: ${m.name}")
        }
    } as IShellService

    @Volatile private var service: IShellService? = shell
    private val asked = CountDownLatch(1)
    private val mouse = MouseInjector("Test", "test-pointer", { service.also { asked.countDown() } }, {})

    /** Holds the worker, as a slow call would, until the returned latch is counted down. */
    private fun slowCall(): CountDownLatch {
        val go = CountDownLatch(1); val busy = CountDownLatch(1)
        mouse.run { busy.countDown(); go.await(5, TimeUnit.SECONDS) }
        busy.await(5, TimeUnit.SECONDS)
        return go
    }

    private fun settle() {
        val done = CountDownLatch(1)
        mouse.run { done.countDown() }
        assertEquals(true, done.await(5, TimeUnit.SECONDS))
    }

    private fun at(x: Int, down: Long = 0L) = Move(7, x.toFloat(), 0f, down)

    @Test fun `moves that wait are joined into the newest`() {
        val go = slowCall()
        for (x in 1..50) mouse.move(at(x))
        go.countDown(); settle()
        assertEquals(listOf("hover 50 0"), sent)
    }

    @Test fun `a hover that waits stays a hover before the press, and a drag's move stays before the release`() {
        val go = slowCall()
        mouse.move(at(1))
        mouse.press(at(1, down = 9))
        mouse.move(at(2, down = 9)); mouse.move(at(3, down = 9))
        mouse.release(at(3, down = 9))
        mouse.move(at(4))
        go.countDown(); settle()
        assertEquals(listOf("hover 1 0", "down 1 9", "press 1 9", "move 3 9", "release 3 9", "up 3 9", "hover 4 0"), sent)
    }

    @Test fun `a click lands where the cursor was, and the moves after it come after it`() {
        val go = slowCall()
        mouse.move(at(1))
        mouse.call { it.injectClick(7, 1f, 0f, 1) }
        mouse.move(at(2)); mouse.move(at(3))
        go.countDown(); settle()
        assertEquals(listOf("hover 1 0", "click 1", "hover 3 0"), sent)
    }

    @Test fun `moves go on after the service was away for one`() {
        service = null
        mouse.move(at(1))
        // Not settle(): what it queues would itself end the wait of the move that was dropped.
        assertEquals(true, asked.await(5, TimeUnit.SECONDS))
        Thread.sleep(50)
        service = shell
        mouse.move(at(2))
        for (i in 0 until 100) { if (sent.isNotEmpty()) break; Thread.sleep(20) }
        assertEquals(listOf("hover 2 0"), sent)
    }

    @Test fun `what is queued at the close still goes out, and nothing after it`() {
        val go = slowCall()
        mouse.release(at(1, down = 9))
        mouse.close()
        mouse.move(at(2))
        go.countDown()
        for (i in 0 until 100) { if (sent.size == 2) break; Thread.sleep(20) }
        Thread.sleep(50)
        assertEquals(listOf("release 1 9", "up 1 9"), sent)
    }

    private companion object {
        val NAMES = mapOf<Any?, String>(
            MotionEvent.ACTION_HOVER_MOVE to "hover", MotionEvent.ACTION_MOVE to "move", MotionEvent.ACTION_DOWN to "down",
            MotionEvent.ACTION_BUTTON_PRESS to "press", MotionEvent.ACTION_BUTTON_RELEASE to "release", MotionEvent.ACTION_UP to "up",
        )
    }
}
