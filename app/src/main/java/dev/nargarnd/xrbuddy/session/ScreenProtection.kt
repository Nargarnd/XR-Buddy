package dev.nargarnd.xrbuddy.session

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.view.View
import android.view.WindowManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Burn-in protection of the glasses' OLED panels (#235): a black window over everything on the glasses
 * display while nobody wears them ([RestRules]). A black pixel gives no light, so the panel rests. The
 * session, its apps and a film go on under it. Settings › Display › Screen protection.
 *
 * [wear]: the wear sensor's value now, Unknown while the USB link is closed or on glasses without one.
 * [config]: from the settings. [active]: the running session, null while none runs; each new value (a
 * new display, XR Space opened over it) puts the window on top again.
 */
class ScreenProtection(
    private val context: Context,
    private val scope: CoroutineScope,
    private val wear: kotlinx.coroutines.flow.Flow<RestRules.Wear>,
    private val config: kotlinx.coroutines.flow.Flow<RestRules.Config>,
    private val active: kotlinx.coroutines.flow.Flow<SessionManager.State.Active?>,
    private val log: (String) -> Unit,
) {
    private val rules = RestRules()
    private val poke = MutableStateFlow(0)
    private val _black = MutableStateFlow(false)
    /** The glasses show black now. */
    val black: StateFlow<Boolean> = _black

    private val simulatedWear = MutableStateFlow<RestRules.Wear?>(null)
    private val simulatedAfter = MutableStateFlow<Long?>(null)
    private var window: BlackWindow? = null
    /** When a session with the black window ended: one that follows at once (a mode switch) stays black. */
    private var blackEndedAt = Long.MIN_VALUE / 2

    private fun now() = SystemClock.elapsedRealtime()

    fun start() {
        scope.launch(Dispatchers.Main.immediate) {
            combine(wear, simulatedWear) { real, simulated -> simulated ?: real }.distinctUntilChanged().collect { w ->
                rules.wear(w, now()); again()
            }
        }
        scope.launch(Dispatchers.Main.immediate) {
            combine(config, simulatedAfter) { c, after -> if (after != null) c.copy(offAfterMs = after) else c }.distinctUntilChanged().collect { c ->
                rules.configure(c); again()
            }
        }
        scope.launch(Dispatchers.Main.immediate) {
            var last: SessionManager.State.Active? = null
            combine(active, poke) { a, _ -> a }.collectLatest { a ->
                val fresh = a != null && last == null
                if (a == null && last != null && window != null) blackEndedAt = now()
                if (fresh && now() - blackEndedAt > RESTART_MS) rules.startOver(now())
                val moved = a != last
                last = a
                if (a == null) { hide(null); return@collectLatest }
                while (true) {
                    val t = now()
                    if (rules.black(t)) {
                        show(a, onTop = moved || window != null)
                        delay(ON_TOP_MS) // something else may have opened above it
                    } else {
                        hide(if (rules.wear == RestRules.Wear.On) "put on" else "input or a setting")
                        delay(rules.blackIn(t) ?: return@collectLatest)
                    }
                }
            }
        }
    }

    private fun again() { poke.value++ }

    /** Input on its way to the glasses; true when it only woke the picture and must not go on ([RestRules.input]). Any thread. */
    fun input(): Boolean {
        val shown = _black.value
        val only = rules.input(now(), shown)
        if (shown) again()
        return only
    }

    /** A touch on the phone's remote (trackpad, film, XR Space), before any control has it: it wakes the picture. */
    fun touch(down: Boolean) {
        val shown = _black.value
        rules.touch(down, now(), shown)
        if (shown) again()
    }

    private fun show(a: SessionManager.State.Active, onTop: Boolean) {
        val displayId = a.displayId
        val old = window
        if (old != null && old.displayId == displayId && !onTop) return
        if (!Settings.canDrawOverlays(context)) return failed("no \"display over other apps\" permission")
        val display = context.getSystemService(DisplayManager::class.java).getDisplay(displayId) ?: return failed("display $displayId is gone")
        // The new window first: no frame of the picture shows between the two.
        val new = runCatching { BlackWindow(context, display, keepOn = a.workDisplayId != displayId).also { it.show() } }
            .getOrElse { return failed("$it") }
        failure = null
        old?.hide()
        window = new
        if (old == null) log("Screen protection: the glasses are not worn; black on display $displayId")
        _black.value = true
    }

    /** Why the last try to go black failed, logged once. */
    private var failure: String? = null
    private fun failed(why: String) {
        if (failure != why) log("Screen protection: can't go black: $why")
        failure = why
    }

    private fun hide(why: String?) {
        val w = window ?: return
        w.hide()
        window = null
        _black.value = false
        log("Screen protection: the picture is back" + (why?.let { " ($it)" } ?: " (the session stopped)"))
    }

    /** Diag `oled:worn:<0|1|auto>`: plays the wear sensor. */
    fun simulateWear(w: RestRules.Wear?) { simulatedWear.value = w }
    /** Diag `oled:idle:<seconds|auto>`: another time than the setting's. */
    fun simulateAfter(ms: Long?) { simulatedAfter.value = ms }
    /** Diag `oled:pause[:<minutes>]`: no black for a while; it ends by itself. */
    fun pause(ms: Long) { rules.pause(ms, now()); again() }
    fun summary(): String = rules.summary(now()) + (simulatedWear.value?.let { " (wear simulated)" } ?: "") +
        when { window != null -> "; window on display ${window?.displayId}"; failure != null -> "; can't go black: $failure"; else -> "" }

    /**
     * Touchable on purpose: Android caps non-touchable overlays at 80 % opacity, which is not black.
     * [keepOn]: the session's own window under it keeps the screen on (a work display's renderer), so this one
     * does too. On a display that hosts apps it leaves the phone's screen timeout alone.
     */
    private class BlackWindow(context: Context, display: Display, private val keepOn: Boolean) {
        val displayId = display.displayId
        private val windowContext = context.createDisplayContext(display)
            .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        private val wm = windowContext.getSystemService(WindowManager::class.java)
        private val view = View(windowContext).apply { setBackgroundColor(Color.BLACK) }

        fun show() = wm.addView(
            view,
            WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or (if (keepOn) WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON else 0) or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.OPAQUE,
            ).apply { title = "XR Buddy screen protection"; fitInsetsTypes = 0 },
        )

        fun hide() { runCatching { wm.removeViewImmediate(view) } }
    }

    companion object {
        /** The black window is put on top again this often. */
        private const val ON_TOP_MS = 60_000L
        /** A session that follows a black one within this time is its restart (a mode switch, a re-plug). */
        private const val RESTART_MS = 60_000L
        /** What Settings offers for "black when the glasses are off your head", in seconds; 0 is never. */
        val OFF_AFTER_S = listOf(10, 30, 60, 300, 0)
    }
}

/** The trackpad's way to the glasses: the input that only wakes the picture stays here ([ScreenProtection.input]). */
class WakingSink(private val to: dev.nargarnd.xrbuddy.trackpad.PointerSink, private val protection: ScreenProtection) : dev.nargarnd.xrbuddy.trackpad.PointerSink {
    override fun move(dx: Float, dy: Float) { if (!protection.input()) to.move(dx, dy) }
    override fun click(button: Int) { if (!protection.input()) to.click(button) }
    override fun scroll(vertical: Float, horizontal: Float) { if (!protection.input()) to.scroll(vertical, horizontal) }
    override fun dragStart() { if (!protection.input()) to.dragStart() }
    // Always: a drag that began before must not stay held.
    override fun dragEnd() { protection.input(); to.dragEnd() }
    override fun key(keyCode: Int) { if (!protection.input()) to.key(keyCode) }
    // It wakes the picture and goes on: text typed on the phone would be lost.
    override fun typeText(text: String) { protection.input(); to.typeText(text) }
    override val keyDisplayId get() = to.keyDisplayId
}
