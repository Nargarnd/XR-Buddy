package dev.nargarnd.xrbuddy.input

import android.view.KeyEvent
import dev.nargarnd.xrbuddy.input.KeyRouting.Route
import org.junit.Assert.assertEquals
import org.junit.Test

class KeyRoutingTest {
    private val r = KeyRouting<String>()
    private val down = KeyEvent.ACTION_DOWN
    private val up = KeyEvent.ACTION_UP
    private val a = KeyEvent.KEYCODE_A
    private val esc = KeyEvent.KEYCODE_ESCAPE
    private val ctrlAlt = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON or KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON

    private fun route(action: Int, code: Int, on: Boolean = true, target: String? = "glasses", meta: Int = 0, repeat: Int = 0) =
        r.route(action, code, meta, repeat, on, target)

    @Test fun `with passthrough on a key goes down and up on the glasses`() {
        assertEquals(Route.Send("glasses"), route(down, a))
        assertEquals(Route.Send("glasses"), route(up, a))
    }

    @Test fun `with passthrough off a key stays on the phone`() {
        assertEquals(Route.Phone, route(down, a, on = false))
        assertEquals(Route.Phone, route(up, a, on = false))
    }

    @Test fun `a key goes up where it went down, also after the target changed`() {
        assertEquals(Route.Send("window 1"), route(down, a, target = "window 1"))
        assertEquals(Route.Send("window 1"), route(up, a, target = "window 2"))
    }

    @Test fun `a system repeat follows its key, and a repeat of a phone key stays on the phone`() {
        route(down, a)
        assertEquals(Route.Send("glasses"), route(down, a, repeat = 3))
        assertEquals(Route.Phone, route(down, KeyEvent.KEYCODE_B, repeat = 3))
    }

    @Test fun `the volume, media and power keys keep their roles on the phone`() {
        for (code in listOf(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_POWER)) {
            assertEquals(Route.Phone, route(down, code))
        }
    }

    @Test fun `with nowhere to send it, a key is swallowed, and its repeats and release too`() {
        assertEquals(Route.Swallow, route(down, a, target = null))
        assertEquals(true, r.isDown(a))
        assertEquals(Route.Swallow, route(down, a, target = null, repeat = 1))
        assertEquals(Route.Swallow, route(up, a, target = null))
        assertEquals(false, r.isDown(a))
        assertEquals(Route.Phone, route(up, a)) // a second release is not ours
    }

    @Test fun `isDown says which releases are ours, also after the device went away`() {
        route(down, a)
        assertEquals(true, r.isDown(a))
        assertEquals(false, r.isDown(KeyEvent.KEYCODE_B))
        assertEquals(Route.Send("glasses"), route(up, a, target = null))
        assertEquals(false, r.isDown(a))
    }

    @Test fun `Ctrl+Alt+Esc toggles, in both states, and its repeats and release are swallowed`() {
        assertEquals(Route.Toggle, route(down, esc, meta = ctrlAlt))
        assertEquals(Route.Swallow, route(down, esc, meta = ctrlAlt, repeat = 1))
        assertEquals(Route.Swallow, route(up, esc, meta = ctrlAlt))
        assertEquals(Route.Toggle, route(down, esc, on = false, meta = ctrlAlt))
        assertEquals(Route.Swallow, route(up, esc, on = false)) // Ctrl and Alt already up
    }

    @Test fun `Esc alone or with Ctrl only goes to the glasses`() {
        assertEquals(Route.Send("glasses"), route(down, esc))
        assertEquals(Route.Send("glasses"), route(up, esc))
        assertEquals(Route.Send("glasses"), route(down, esc, meta = KeyEvent.META_CTRL_ON))
    }

    @Test fun `release gives the keys held on the glasses once, and their releases then go to the phone`() {
        route(down, KeyEvent.KEYCODE_CTRL_LEFT, target = "glasses")
        route(down, KeyEvent.KEYCODE_ALT_LEFT, target = "glasses")
        assertEquals(Route.Toggle, route(down, esc, meta = ctrlAlt))
        assertEquals(mapOf(KeyEvent.KEYCODE_CTRL_LEFT to "glasses", KeyEvent.KEYCODE_ALT_LEFT to "glasses"), r.release())
        assertEquals(emptyMap<Int, String>(), r.release())
        assertEquals(Route.Swallow, route(up, esc, on = false))
        assertEquals(Route.Phone, route(up, KeyEvent.KEYCODE_CTRL_LEFT, on = false))
    }

    @Test fun `a key pressed on the phone and let go after passthrough came on goes up on the phone`() {
        assertEquals(Route.Phone, route(down, a, on = false))
        assertEquals(Route.Phone, route(up, a, on = true))
    }

    @Test fun `the toggle needs both Ctrl and Alt`() {
        assertEquals(true, KeyRouting.isToggle(esc, ctrlAlt))
        assertEquals(false, KeyRouting.isToggle(esc, KeyEvent.META_ALT_ON))
        assertEquals(false, KeyRouting.isToggle(KeyEvent.KEYCODE_DEL, ctrlAlt))
    }
}
