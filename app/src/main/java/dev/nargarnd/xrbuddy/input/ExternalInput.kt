package dev.nargarnd.xrbuddy.input

import android.content.Context
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.os.RemoteException
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.limelight.Game
import com.limelight.binding.input.evdev.EvdevListener
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.glasses.Viture
import dev.nargarnd.xrbuddy.session.KeyAccessibilityService
import dev.nargarnd.xrbuddy.shell.IShellService
import dev.nargarnd.xrbuddy.text.UiText
import dev.nargarnd.xrbuddy.trackpad.PointerController
import dev.nargarnd.xrbuddy.trackpad.PointerSink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import java.util.concurrent.Executors

/**
 * An external mouse and keyboard on the glasses during a session (#123). The events come in
 * through the key service ([KeyAccessibilityService]: keys always, the mouse once [mouseFilter]
 * asks for it), or, with that service off, through the trackpad screen while it is in front (it
 * captures the mouse). They go to:
 *  - the mouse: the session's pointer ([PointerSink]: the glasses' display or XR Space), through
 *    [MouseGestures]; or the Moonlight stream on the glasses' display, as relative moves;
 *  - the keys: the display of what has the focus on the glasses (the pointer's
 *    [PointerSink.keyDisplayId]), through [LayoutFix]; or the stream, as its own keyboard input.
 *
 * Passthrough is on when a session starts. Ctrl+Alt+Esc, the trackpad screen's switch and
 * [setOn] give the mouse and keyboard back to the phone and take them again; the session's end
 * gives them back. Keys held on the glasses are let go then.
 *
 * Main thread. Key injections run on a worker of their own (binder calls are synchronous).
 */
class ExternalInput(
    private val context: Context,
    private val shell: () -> IShellService?,
    /** The session's pointer: XR Space's while it is open, else the display's. */
    private val pointer: () -> PointerSink?,
    /** Input for the glasses: true when it only wakes their black picture and stays here (`ScreenProtection.input`). */
    private val wakes: () -> Boolean,
    session: StateFlow<Boolean>,
    private val mouseSpeed: () -> Float,
    private val scrollSpeed: () -> Float,
    scope: CoroutineScope,
    private val log: (String) -> Unit,
) {
    /** How the events come in. */
    enum class Path(val label: String) {
        KeyService("key service"),
        Trackpad("trackpad screen"),
        None("none"),
    }

    /** Where an external mouse and keyboard send their input ([place]). */
    enum class Place { Phone, Glasses, GlassesWithTrackpad }

    data class State(
        /** A session runs. */
        val session: Boolean = false,
        /** Passthrough wanted: the mouse and keyboard go to the glasses. */
        val on: Boolean = true,
        val mice: Int = 0,
        val keyboards: Int = 0,
        /** The key service is bound. */
        val keyService: Boolean = false,
        /** The trackpad screen is in front on the phone. */
        val trackpadFront: Boolean = false,
        /** The trackpad screen holds the mouse (pointer capture). */
        val trackpadCapture: Boolean = false,
        /** Why this phone's mice and keyboards can't be watched (#194), or null: nothing reaches the glasses then. */
        val unavailable: UiText? = null,
    ) {
        val devices: Int get() = mice + keyboards

        /** Where the events come in from now, or [Path.None]: they stay on the phone. */
        val path: Path get() = when {
            !session || !on || devices == 0 || unavailable != null -> Path.None
            keyService -> Path.KeyService
            trackpadFront -> Path.Trackpad
            else -> Path.None
        }

        /** Why the mouse and keyboard reach the glasses only while the trackpad screen is in front, or null. */
        val why: UiText? get() =
            if (unavailable != null) unavailable
            else if (session && on && devices > 0 && !keyService) UiText(R.string.input_key_service) else null
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    /** The key service takes the mouse's events from the phone: during a session, with passthrough on and a mouse there. */
    val mouseFilter: StateFlow<Boolean> = _state.map { it.session && it.on && it.mice > 0 }.distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, false)

    /** The trackpad screen should capture the mouse: the key service is off and it is in front. */
    val trackpadCaptureWanted: StateFlow<Boolean> = _state.map { it.path == Path.Trackpad && it.mice > 0 }.distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, false)

    private val main = Handler(Looper.getMainLooper())
    private val inputManager = context.getSystemService(InputManager::class.java)

    /** Where a key goes on the glasses. */
    private sealed interface Target {
        data class Display(val id: Int) : Target
        /** The Moonlight stream, which sends it to the PC. */
        data object Stream : Target
    }

    private val keys = KeyRouting<Target>()
    /** What each key down on a display was sent as: its release follows. */
    private val downs = HashMap<Int, LayoutFix.Out>()
    /** Keys down on the stream, as they went down: their release is the same event, up. */
    private val streamDowns = HashMap<Int, KeyEvent>()
    /** Keys the stream did not take (its input grab is off), sent to its display instead: key code to display. */
    private val streamPassed = HashMap<Int, Int>()
    private val layouts = HashMap<Int, LayoutFix>()

    private val gestures = MouseGestures(object : MouseGestures.Out {
        override fun move(dx: Float, dy: Float) { pointer()?.move(dx, dy) }
        override fun click(button: Int) { counts.clicks++; recent("click"); pointer()?.click(button) }
        override fun dragStart() { counts.drags++; recent("drag"); pointer()?.dragStart() }
        override fun dragEnd() { pointer()?.dragEnd() }
    })
    private val holdTick = Runnable { gestures.tick(SystemClock.uptimeMillis()) }
    private var wasPending = false
    /** The mouse goes to the stream now (relative moves) instead of the pointer. */
    private var mouseOnStream = false
    private var streamButtons = 0
    /** The buttons down at the last motion event ([onMotion]). */
    private var motionButtons = 0
    private var streamDx = 0f
    private var streamDy = 0f
    private var streamV = 0f
    private var streamH = 0f

    /** The system repeats a held key even though the key service took it: no repeats of our own then. */
    private var systemRepeats = false
    private var repeat: Runnable? = null
    private var repeatKey = 0

    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "external-keys").apply { isDaemon = true } }
    @Volatile private var goneLogged = false

    /** For the diag check: what was forwarded, never which keys (they would be what the user typed). */
    private class Counts {
        var keys = 0; var streamKeys = 0; var moves = 0; var clicks = 0; var drags = 0; var scrolls = 0
        var toPhone = 0; var untypeable = 0
    }
    private val counts = Counts()
    private val last = ArrayDeque<String>()

    init {
        // A phone whose input devices can't be listed (#194): the feature stays off, with its reason.
        try { watchDevices() } catch (e: Exception) {
            log("External input: not available: $e")
            _state.update { it.copy(unavailable = UiText(R.string.input_not_read)) }
        }
        session.onEach { active ->
            if (active == _state.value.session) return@onEach
            if (!active) letGo()
            if (active) systemRepeats = false
            _state.update { it.copy(session = active, on = true) }
            if (active) _state.value.let { log("External input: ${it.mice} mouse/mice, ${it.keyboards} keyboard(s); path ${it.path.label}") }
        }.launchIn(scope)
        KeyAccessibilityService.connected.onEach { c -> _state.update { it.copy(keyService = c) } }.launchIn(scope)
    }

    private fun watchDevices() {
        inputManager.registerInputDeviceListener(object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) = recount()
            override fun onInputDeviceRemoved(deviceId: Int) {
                layouts.remove(deviceId)
                // A keyboard or mouse that goes away may not send the release of what it held:
                // everything held on the glasses goes up, and no key repeats on.
                if (_state.value.session) letGo()
                recount()
            }
            override fun onInputDeviceChanged(deviceId: Int) {
                layouts.remove(deviceId) // its layout may have changed in Settings
                recount()
            }
        }, main)
        countDevices()
    }

    /** [countDevices] for a change Android reports: a device that can't be read is logged, not a crash. */
    private fun recount() = try { countDevices() } catch (e: Exception) { log("External input: devices can't be counted: $e") }

    // ---- switch ------------------------------------------------------------------------------

    /** Passthrough on (the glasses) or off (the phone). */
    fun setOn(on: Boolean, why: String) {
        if (_state.value.on == on) return
        if (!on) letGo()
        _state.update { it.copy(on = on) }
        log("External input: mouse and keyboard ${if (on) "to the glasses" else "back to the phone"} ($why)")
    }

    fun toggle(why: String) = setOn(!_state.value.on, why)

    /** The trackpad screen came to the front or left it. */
    fun setTrackpadFront(front: Boolean) = _state.update { it.copy(trackpadFront = front) }

    /** The trackpad screen got or lost the pointer capture. */
    fun setTrackpadCapture(captured: Boolean) = _state.update { it.copy(trackpadCapture = captured) }

    // ---- keys --------------------------------------------------------------------------------

    /**
     * A key from the key service or the trackpad screen, after the volume and call keys
     * (`SessionManager.handleGlobalKey`). True when it is ours: the phone does not get it.
     */
    fun onKey(event: KeyEvent): Boolean {
        val s = _state.value
        if (!s.session) return false
        // Our own injected keys come back through the key service: only real devices count.
        if (event.flags and KeyEvent.FLAG_FROM_SYSTEM == 0) return false
        val fromMouse = event.isFromSource(InputDevice.SOURCE_MOUSE) || event.isFromSource(InputDevice.SOURCE_MOUSE_RELATIVE)
        val sideCode = event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_FORWARD
        val device = event.device
        val side: Boolean
        if (device == null) {
            // The device went away (a keyboard disconnecting cancels its held keys): a release of
            // a key that went down through here is still ours.
            if (event.action != KeyEvent.ACTION_UP || !keys.isDown(event.keyCode)) return false
            side = fromMouse && sideCode
        } else {
            // Mouse side buttons: SOURCE_MOUSE_RELATIVE while the trackpad screen captures the mouse.
            side = fromMouse && sideCode && isExternalMouse(device)
            if (!side && !isExternalKeyboard(device)) return false
        }
        return when (val r = keys.route(event.action, event.keyCode, event.metaState, event.repeatCount, s.on, keyTarget())) {
            KeyRouting.Route.Phone -> { counts.toPhone++; false }
            KeyRouting.Route.Swallow -> true
            KeyRouting.Route.Toggle -> { toggle(KeyRouting.SHORTCUT); true }
            // A release always goes on: its key may have gone down before.
            is KeyRouting.Route.Send -> { if (!(event.action == KeyEvent.ACTION_DOWN && wakes())) deliver(r.target, event, side); true }
        }
    }

    private fun keyTarget(): Target? {
        val d = pointer()?.keyDisplayId?.takeIf { it >= 0 } ?: return null
        return if (stream(d) != null) Target.Stream else Target.Display(d)
    }

    private fun deliver(target: Target, event: KeyEvent, side: Boolean) {
        when (target) {
            Target.Stream -> toStream(event, side)
            is Target.Display -> if (side) {
                counts.keys++; recent("side button")
                inject(target.id, event.action, event.keyCode, 0, 0)
            } else {
                toDisplay(target.id, event)
            }
        }
    }

    private fun toDisplay(id: Int, event: KeyEvent) {
        val code = event.keyCode
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount > 0) {
                    // The system repeats it: stop ours for good, and send its repeat as the down was sent.
                    if (!systemRepeats) log("External input: the system repeats held keys; XR Buddy's own repeat is off")
                    systemRepeats = true
                    stopRepeat()
                    downs[code]?.let { send(id, code, event.metaState, it, event.repeatCount) }
                    return
                }
                stopRepeat()
                counts.keys++; recent("key")
                // No key map (the keyboard went away just now): the key goes as it is.
                val out = layouts.getOrPut(event.deviceId) {
                    runCatching { LayoutFix(LayoutFix.androidMaps(event.deviceId)) }.getOrElse { LayoutFix(LayoutFix.NONE) }
                }.translate(code, event.metaState)
                downs[code] = out
                send(id, code, event.metaState, out, 0)
                if (!systemRepeats && !KeyEvent.isModifierKey(code) && (out == LayoutFix.Out.AsIs || out is LayoutFix.Out.Keys)) {
                    startRepeat(id, code, event.metaState, out)
                }
            }
            KeyEvent.ACTION_UP -> {
                if (repeatKey == code) stopRepeat()
                // A key sent as other keys went up with them; a held dead key sent nothing.
                when (downs.remove(code)) {
                    null, LayoutFix.Out.AsIs -> inject(id, KeyEvent.ACTION_UP, code, event.metaState, 0)
                    else -> Unit
                }
            }
        }
    }

    private fun send(id: Int, code: Int, metaState: Int, out: LayoutFix.Out, repeatCount: Int) {
        when (out) {
            LayoutFix.Out.AsIs -> inject(id, KeyEvent.ACTION_DOWN, code, metaState, repeatCount)
            is LayoutFix.Out.Keys -> {
                out.keys.forEach { inject(id, it.action, it.keyCode, it.metaState, 0) }
                if (repeatCount == 0) untypeable(out.dropped)
            }
            LayoutFix.Out.Held -> Unit
            is LayoutFix.Out.Untypeable -> if (repeatCount == 0) untypeable(out.text.length)
        }
    }

    private fun untypeable(n: Int) {
        if (n == 0) return
        val first = counts.untypeable == 0
        counts.untypeable += n
        if (first) log("External input: a character that the US key map does not have can't be typed on the glasses")
    }

    /** A held key repeats after the system's delays, as the phone's own keyboard would: the key service took the system's repeat away. */
    private fun startRepeat(id: Int, code: Int, metaState: Int, out: LayoutFix.Out) {
        var n = 0
        val r = object : Runnable {
            override fun run() {
                send(id, code, metaState, out, ++n)
                main.postDelayed(this, ViewConfiguration.getKeyRepeatDelay().toLong())
            }
        }
        repeat = r
        repeatKey = code
        main.postDelayed(r, ViewConfiguration.getKeyRepeatTimeout().toLong())
    }

    private fun stopRepeat() {
        repeat?.let { main.removeCallbacks(it) }
        repeat = null
        repeatKey = 0
    }

    private fun inject(id: Int, action: Int, code: Int, metaState: Int, repeatCount: Int) {
        executor.execute {
            try {
                val ok = shell()?.injectKeyAction(id, action, code, metaState, InputDevice.SOURCE_KEYBOARD, repeatCount) == true
                if (ok) goneLogged = false
                else if (!goneLogged) {
                    log("External input: key not injected on display $id (shell not bound?)")
                    goneLogged = true
                }
            } catch (e: RemoteException) {
                if (!goneLogged) log("External input: the shell service is gone ($e)")
                goneLogged = true
            }
        }
    }

    private fun toStream(event: KeyEvent, side: Boolean) {
        val g = Game.instance?.takeIf { it.connected } ?: return
        val down = event.action == KeyEvent.ACTION_DOWN
        if (down && event.repeatCount == 0) { counts.streamKeys++; recent(if (side) "side button (stream)" else "key (stream)") }
        // Kept events are copies: the framework recycles the ones it hands over.
        if (side) {
            if (event.repeatCount == 0) g.mouseButtonEvent(if (event.keyCode == KeyEvent.KEYCODE_BACK) EvdevListener.BUTTON_X1 else EvdevListener.BUTTON_X2, down)
            if (down) streamDowns[event.keyCode] = KeyEvent(event) else streamDowns.remove(event.keyCode)
            return
        }
        val code = event.keyCode
        if (down) {
            if (code in streamPassed) { inject(streamPassed.getValue(code), KeyEvent.ACTION_DOWN, code, event.metaState, event.repeatCount); return }
            if (event.repeatCount > 0 && code !in streamDowns) return
            if (g.handleKeyDown(event)) {
                streamDowns[code] = KeyEvent(event)
            } else {
                // The stream does not take keys now (Moonlight's input grab is off): they go to the
                // apps on its display, as they would without XR Buddy.
                val d = g.display?.displayId ?: return
                streamPassed[code] = d
                inject(d, KeyEvent.ACTION_DOWN, code, event.metaState, event.repeatCount)
            }
        } else {
            streamPassed.remove(code)?.let { d -> inject(d, KeyEvent.ACTION_UP, code, event.metaState, 0); return }
            streamDowns.remove(code)
            g.handleKeyUp(event)
        }
    }

    // ---- mouse -------------------------------------------------------------------------------

    /**
     * A mouse event from the key service or, captured, from the trackpad screen. True when it is
     * ours (the key service takes the mouse's events only while [mouseFilter] is on anyway).
     */
    fun onMotion(event: MotionEvent): Boolean {
        val s = _state.value
        if (!s.session || !s.on) return false
        val captured = event.isFromSource(InputDevice.SOURCE_MOUSE_RELATIVE)
        if (!captured && !event.isFromSource(InputDevice.SOURCE_MOUSE)) return false
        val sink = pointer() ?: return false // the session's pointer is not ready yet (a start, a restart)
        // A button let go always goes on: it may be held in an app since before the black picture.
        val released = event.buttonState and motionButtons != motionButtons
        motionButtons = event.buttonState
        if (wakes() && !released) return true
        val stream = (sink as? PointerController)?.let { stream(it.displayId) }
        if ((stream != null) != mouseOnStream) {
            // From the pointer to the stream or back: what is held on the one let go.
            releaseMouse()
            mouseOnStream = stream != null
            log("External input: the mouse goes to ${if (mouseOnStream) "the Moonlight stream" else "the pointer"}")
        }
        if (event.actionMasked == MotionEvent.ACTION_SCROLL) {
            counts.scrolls++; recent("scroll")
            val v = event.getAxisValue(MotionEvent.AXIS_VSCROLL) * scrollSpeed()
            val h = event.getAxisValue(MotionEvent.AXIS_HSCROLL) * scrollSpeed()
            if (stream != null) streamScroll(stream, v, h) else pointer()?.scroll(v, h)
            return true
        }
        var dx = 0f
        var dy = 0f
        for (i in 0 until event.historySize) {
            dx += if (captured) event.getHistoricalX(i) else event.getHistoricalAxisValue(MotionEvent.AXIS_RELATIVE_X, i)
            dy += if (captured) event.getHistoricalY(i) else event.getHistoricalAxisValue(MotionEvent.AXIS_RELATIVE_Y, i)
        }
        dx += if (captured) event.x else event.getAxisValue(MotionEvent.AXIS_RELATIVE_X)
        dy += if (captured) event.y else event.getAxisValue(MotionEvent.AXIS_RELATIVE_Y)
        val speed = mouseSpeed()
        dx *= speed
        dy *= speed
        if (dx != 0f || dy != 0f) { counts.moves++; if (last.lastOrNull() != "move") recent("move") }
        if (stream != null) {
            streamMouse(stream, event.buttonState, dx, dy)
        } else {
            gestures.onEvent(event.buttonState, dx, dy, event.eventTime)
            val pending = gestures.pending
            if (pending && !wasPending) main.postDelayed(holdTick, MouseGestures.HOLD_MS)
            if (!pending) main.removeCallbacks(holdTick)
            wasPending = pending
        }
        return true
    }

    private fun streamMouse(g: Game, buttons: Int, dx: Float, dy: Float) {
        streamDx += dx
        streamDy += dy
        val ix = streamDx.toInt()
        val iy = streamDy.toInt()
        streamDx -= ix
        streamDy -= iy
        if (ix != 0 || iy != 0) g.mouseMove(ix, iy)
        val changed = buttons xor streamButtons
        for ((bit, id) in STREAM_BUTTONS) if (changed and bit != 0) {
            if (buttons and bit != 0) { counts.clicks++; recent("button (stream)") }
            g.mouseButtonEvent(id, buttons and bit != 0)
        }
        streamButtons = buttons
    }

    /** Wheel notches to the stream, whole ones: a fine wheel's fractions add up. */
    private fun streamScroll(g: Game, v: Float, h: Float) {
        streamV += v
        streamH += h
        val iv = streamV.toInt().coerceIn(-127, 127)
        val ih = streamH.toInt().coerceIn(-127, 127)
        streamV -= iv
        streamH -= ih
        if (iv != 0) g.mouseVScroll(iv.toByte())
        if (ih != 0) g.mouseHScroll(ih.toByte())
    }

    private fun releaseMouse() {
        main.removeCallbacks(holdTick)
        wasPending = false
        gestures.reset()
        val g = Game.instance?.takeIf { it.connected }
        if (g != null) for ((bit, id) in STREAM_BUTTONS) if (streamButtons and bit != 0) g.mouseButtonEvent(id, false)
        streamButtons = 0
        streamDx = 0f; streamDy = 0f; streamV = 0f; streamH = 0f
    }

    /** Passthrough stops or the session ends: every key and button held on the glasses goes up. */
    private fun letGo() {
        stopRepeat()
        val g = Game.instance?.takeIf { it.connected }
        for ((code, target) in keys.release()) when (target) {
            is Target.Display -> if (downs[code] == null || downs[code] == LayoutFix.Out.AsIs) inject(target.id, KeyEvent.ACTION_UP, code, 0, 0)
            Target.Stream -> streamPassed[code]?.let { d -> inject(d, KeyEvent.ACTION_UP, code, 0, 0) } ?: streamDowns[code]?.let { down ->
                if (g == null) return@let
                if (down.isFromSource(InputDevice.SOURCE_MOUSE) || down.isFromSource(InputDevice.SOURCE_MOUSE_RELATIVE)) {
                    g.mouseButtonEvent(if (code == KeyEvent.KEYCODE_BACK) EvdevListener.BUTTON_X1 else EvdevListener.BUTTON_X2, false)
                } else {
                    g.handleKeyUp(KeyEvent.changeAction(down, KeyEvent.ACTION_UP))
                }
            }
        }
        downs.clear()
        streamDowns.clear()
        streamPassed.clear()
        layouts.clear()
        releaseMouse()
    }

    // ---- devices and the stream --------------------------------------------------------------

    private fun countDevices() {
        val devices = inputManager.inputDeviceIds.toList().mapNotNull { id -> InputDevice.getDevice(id) }
        val mice = devices.count(::isExternalMouse)
        val keyboards = devices.count(::isExternalKeyboard)
        // The list could not be read before and can now (#194): the feature is back.
        if (_state.value.unavailable != null) {
            _state.update { it.copy(unavailable = null) }
            log("External input: the device list can be read again")
        }
        val s = _state.value
        if (mice == s.mice && keyboards == s.keyboards) return
        _state.update { it.copy(mice = mice, keyboards = keyboards) }
        if (s.session) log("External input: $mice mouse/mice, $keyboards keyboard(s)")
    }

    /** The Moonlight stream, when it is what [displayId] shows. It runs in this process (Artemis is built in). */
    private fun stream(displayId: Int): Game? {
        val g = Game.instance ?: return null
        if (!g.connected || g.isFinishing) return null
        if (g.display?.displayId != displayId) return null
        // Another app over the stream hides its window.
        if (g.window?.decorView?.windowVisibility != View.VISIBLE) return null
        return g
    }

    private fun recent(what: String) {
        last.addLast(what)
        while (last.size > RECENT) last.removeFirst()
    }

    /** The diag check's text: state, path and what was forwarded (no key names). */
    fun report(): String {
        val s = _state.value
        val c = counts
        return "External input: session=${s.session} passthrough=${if (s.on) "on" else "off"} path=${s.path.label} " +
            "mice=${s.mice} keyboards=${s.keyboards} keyService=${s.keyService} mouseFilter=${mouseFilter.value} " +
            "trackpadFront=${s.trackpadFront} trackpadCapture=${s.trackpadCapture} mouseTo=${if (mouseOnStream) "stream" else "pointer"} " +
            "systemRepeats=$systemRepeats${s.why?.let { "; $it" } ?: ""}\n" +
            "  forwarded: keys=${c.keys} streamKeys=${c.streamKeys} moves=${c.moves} clicks=${c.clicks} drags=${c.drags} scrolls=${c.scrolls}; " +
            "keys left to the phone=${c.toPhone}; untypeable characters=${c.untypeable}\n" +
            "  last: ${last.joinToString().ifEmpty { "none" }}"
    }

    /** One line for the device report: the path and how many devices, no names. */
    fun summary(): String = _state.value.let { s ->
        s.unavailable?.let { "not available: $it" } ?: "path ${s.path.label}, ${s.mice} external mouse/mice, ${s.keyboards} external keyboard(s), passthrough ${if (s.on) "on" else "off"}, key service ${if (s.keyService) "on" else "off"}"
    }

    companion object {
        private const val RECENT = 12

        private val STREAM_BUTTONS = listOf(
            MotionEvent.BUTTON_PRIMARY to EvdevListener.BUTTON_LEFT,
            MotionEvent.BUTTON_SECONDARY to EvdevListener.BUTTON_RIGHT,
            MotionEvent.BUTTON_TERTIARY to EvdevListener.BUTTON_MIDDLE,
        )

        /** A mouse or touchpad plugged in or paired, not the phone's own, the glasses' or a game controller's. */
        fun isExternalMouse(d: InputDevice): Boolean =
            !d.isVirtual && d.isExternal && d.vendorId != Viture.VENDOR_ID &&
                d.supportsSource(InputDevice.SOURCE_MOUSE) && !d.supportsSource(InputDevice.SOURCE_GAMEPAD)

        /** A full keyboard plugged in or paired (not a remote's or a controller's few keys, not the glasses' buttons). */
        fun isExternalKeyboard(d: InputDevice): Boolean =
            !d.isVirtual && d.isExternal && d.vendorId != Viture.VENDOR_ID &&
                d.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC
    }
}

/** Where the mouse and keyboard are now ([ExternalInput.Place]). */
fun ExternalInput.State.place(): ExternalInput.Place = when {
    !on || unavailable != null -> ExternalInput.Place.Phone
    keyService -> ExternalInput.Place.Glasses
    else -> ExternalInput.Place.GlassesWithTrackpad
}

