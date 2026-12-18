package dev.nargarnd.xrbuddy.input

import android.view.KeyEvent

/**
 * Where each key of an external keyboard (or a mouse's Back and Forward buttons) goes during a
 * session: to the phone, to a target on the glasses ([T]: a display or the Moonlight stream), or
 * nowhere. A key goes up where it went down, also when the target changed while it was held, so
 * that no key stays down on the glasses. [release] gives the keys held on the glasses, for the
 * caller to let go when passthrough stops.
 *
 * Ctrl+Alt+Esc ([isToggle]) turns passthrough off and on; its Esc never reaches an app.
 */
internal class KeyRouting<T : Any> {

    sealed interface Route<out T> {
        /** Not ours: the phone gets the key. */
        data object Phone : Route<Nothing>
        /** Ours, and nothing is sent. */
        data object Swallow : Route<Nothing>
        /** Ctrl+Alt+Esc went down: turn passthrough off or on. */
        data object Toggle : Route<Nothing>
        data class Send<T>(val target: T) : Route<T>
    }

    /** Keys down on the glasses: key code to where they went down. */
    private val held = LinkedHashMap<Int, T>()
    /** Keys that went down with nowhere to go: their repeats and release are swallowed too. */
    private val swallowed = HashSet<Int>()
    /** The Esc of Ctrl+Alt+Esc is down: its repeats and its release are swallowed. */
    private var toggleEsc = false

    /**
     * [on]: passthrough is on. [target]: where a key that goes down now goes; null when there is
     * nowhere to send it (XR Space with no window).
     */
    fun route(action: Int, keyCode: Int, metaState: Int, repeat: Int, on: Boolean, target: T?): Route<T> {
        if (keyCode in PHONE_KEYS) return Route.Phone
        if (keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (action == KeyEvent.ACTION_DOWN && isToggle(keyCode, metaState)) {
                if (repeat > 0) return Route.Swallow
                toggleEsc = true
                return Route.Toggle
            }
            if (toggleEsc) {
                if (action == KeyEvent.ACTION_UP) toggleEsc = false
                return Route.Swallow
            }
        }
        return when (action) {
            KeyEvent.ACTION_DOWN -> when {
                repeat > 0 -> held[keyCode]?.let { Route.Send(it) } ?: if (keyCode in swallowed) Route.Swallow else Route.Phone
                !on -> Route.Phone
                target == null -> { swallowed += keyCode; Route.Swallow }
                else -> { swallowed -= keyCode; held[keyCode] = target; Route.Send(target) }
            }
            KeyEvent.ACTION_UP -> held.remove(keyCode)?.let { Route.Send(it) }
                ?: if (swallowed.remove(keyCode)) Route.Swallow else Route.Phone
            else -> Route.Phone
        }
    }

    /** The keys down on the glasses, which the caller lets go; afterwards none is. */
    fun release(): Map<Int, T> = LinkedHashMap(held).also { held.clear(); swallowed.clear() }

    /** The key went down through here and is not up yet: its release is ours, whatever its device says now. */
    fun isDown(keyCode: Int): Boolean = keyCode in held || keyCode in swallowed

    companion object {
        /** Ctrl+Alt+Esc, the shortcut that gives the mouse and keyboard back to the phone and takes them again. */
        const val SHORTCUT = "Ctrl+Alt+Esc"

        fun isToggle(keyCode: Int, metaState: Int): Boolean =
            keyCode == KeyEvent.KEYCODE_ESCAPE && metaState and KeyEvent.META_CTRL_ON != 0 && metaState and KeyEvent.META_ALT_ON != 0

        /** Keys that keep their roles on the phone: volume and calls (`SessionManager.handleGlobalKey`), media, power. */
        val PHONE_KEYS = setOf(
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE,
            KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_SLEEP, KeyEvent.KEYCODE_WAKEUP, KeyEvent.KEYCODE_SOFT_SLEEP,
            KeyEvent.KEYCODE_CALL, KeyEvent.KEYCODE_ENDCALL, KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MUTE,
            KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_RECORD,
            KeyEvent.KEYCODE_MEDIA_EJECT, KeyEvent.KEYCODE_MEDIA_CLOSE,
            KeyEvent.KEYCODE_BRIGHTNESS_UP, KeyEvent.KEYCODE_BRIGHTNESS_DOWN,
        )
    }
}
