package dev.nargarnd.xrbuddy.session

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.format.DateFormat
import android.view.Display
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import dev.nargarnd.xrbuddy.session.RestRules.Level
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date

/**
 * Burn-in protection of the glasses' OLED panels (#235): a window over everything on the glasses
 * display that dims the picture, shows a dark screen with a small moving clock, or is black, as
 * [RestRules] say. A black pixel gives no light, so the panel rests. The session, its apps and a film go
 * on under it, but for black glasses the views draw seldom and run no depth model ([Unseen]). During a session the picture also moves by a pixel now and then ([PixelShift]).
 * Settings › Display › Screen protection.
 *
 * [wear]: the wear sensor's value now, Unknown while the USB link is closed or on glasses without one.
 * [target]: where to show it, null while the glasses' display is away or a session starts or restarts;
 * each new value (a new display, XR Space opened over it) puts the window on top again.
 * [picture]: the view that draws what the glasses show, to see whether it moves; null where apps draw
 * on the glasses' display themselves. [shift]: moves the picture; false when it can't.
 */
class ScreenProtection(
    private val context: Context,
    private val scope: CoroutineScope,
    private val wear: Flow<RestRules.Wear>,
    private val config: Flow<Setup>,
    private val target: Flow<Target?>,
    private val picture: () -> SurfaceView?,
    private val shift: (Int, Int) -> Boolean,
    private val log: (String) -> Unit,
) {
    /** The settings. [clock]: the dark screen shows one. [shift]: the pixel shift. */
    data class Setup(val rules: RestRules.Config = RestRules.Config(), val clock: Boolean = true, val shift: Boolean = true)

    /**
     * [session]: a session runs; without one, HyperOS mirrors the phone on the glasses, and only "not
     * worn" applies. [keepOn]: the session's own window keeps the screen on. [twoEyes]: 3D side by side, each half for one eye.
     * [layer]: what else the session shows on top (XR Space), only to put the window above it again.
     */
    data class Target(val displayId: Int, val session: Boolean, val keepOn: Boolean = false, val twoEyes: Boolean = false, val layer: Any? = null)

    private val rules = RestRules()
    private val poke = MutableStateFlow(0)
    private val _level = MutableStateFlow(Level.Picture)
    /** What the glasses show now. */
    val level: StateFlow<Level> = _level

    private val simulatedWear = MutableStateFlow<RestRules.Wear?>(null)
    private val simulatedAfter = MutableStateFlow<Long?>(null)
    private var setup = Setup()
    private var current: Target? = null
    private var window: Cover? = null
    /** When a target with the picture away ended: one that follows at once (a mode switch) goes on as it was. */
    private var restedAt = Long.MIN_VALUE / 2

    private var lastShare = -1f
    private var shifted = 0 to 0

    private fun now() = SystemClock.elapsedRealtime()

    fun start() {
        scope.launch(Dispatchers.Main.immediate) {
            combine(wear, simulatedWear) { real, simulated -> simulated ?: real }.distinctUntilChanged().collect { w ->
                rules.wear(w, now()); again()
            }
        }
        scope.launch(Dispatchers.Main.immediate) {
            combine(config, simulatedAfter) { c, after ->
                if (after == null) c else c.copy(rules = c.rules.copy(offAfterMs = after, dimAfterMs = after, darkAfterMs = 2 * after))
            }.distinctUntilChanged().collect { c ->
                setup = c
                rules.configure(c.rules)
                applyShift()
                again()
            }
        }
        scope.launch(Dispatchers.Main.immediate) {
            combine(target.distinctUntilChanged(), poke) { t, _ -> t }.collectLatest { t ->
                val new = t != current
                if (t?.session != current?.session || t == null) {
                    // Only from one session to the next: what the user starts from the mirrored phone has its full time.
                    if (current?.session == false) restedAt = Long.MIN_VALUE / 2 else if (window != null) restedAt = now()
                    rules.session(t?.session == true)
                    if (t != null && now() - restedAt > RESTART_MS) rules.startOver(now())
                }
                current = t
                if (new) applyShift()
                if (t == null) { Unseen.end(); hide(null); return@collectLatest }
                while (true) {
                    val level = rules.level(now())
                    // To its end, whatever comes in: a finger that moves on the trackpad asks again all the time.
                    if (level != Level.Black && Unseen.now) withContext(NonCancellable) {
                        val asked = now()
                        Unseen.end()
                        val fresh = Unseen.awaitFresh(FRESH_MS)
                        log("Screen protection: " + if (fresh) "a new picture after ${now() - asked} ms" else "no new picture within $FRESH_MS ms")
                        delay(SWAP_MS)
                    }
                    if (level == Level.Picture) hide(if (rules.wear == RestRules.Wear.On) "worn" else "input, a moving picture or a setting")
                    else show(t, level)
                    val next = rules.nextIn(now())
                    // While something is up, it goes on top again now and then: another window may have opened above it.
                    delay(if (level == Level.Picture) next ?: return@collectLatest else minOf(next ?: ON_TOP_MS, ON_TOP_MS))
                }
            }
        }
        scope.launch(Dispatchers.Main.immediate) { watchPicture() }
        scope.launch(Dispatchers.Main.immediate) {
            while (true) { delay(PixelShift.STEP_MS); applyShift() }
        }
    }

    private fun again() { poke.value++ }

    /** Input on its way to the glasses; true when it only woke the picture and must not go on ([RestRules.input]). Any thread. */
    fun input(): Boolean {
        val shown = _level.value != Level.Picture
        val only = rules.input(now(), shown)
        if (shown) again()
        return only
    }

    /** A touch on the phone's remote (trackpad, film, XR Space), before any control has it: it wakes the picture. */
    fun touch(down: Boolean) {
        val shown = _level.value != Level.Picture
        rules.touch(down, now(), shown)
        if (shown) again()
    }

    /** Something the user must see now (an incoming call): the picture comes back, and nothing is swallowed. */
    fun wake() {
        rules.startOver(now())
        if (_level.value != Level.Picture) again()
    }

    // ---- does the picture move? ----------------------------------------------------------------

    private var before: IntArray? = null
    private val small by lazy { Bitmap.createBitmap(PictureChange.W, PictureChange.H, Bitmap.Config.ARGB_8888) }

    /** Compares small copies of the picture while nobody touches anything: a film or a game counts as movement. */
    private suspend fun watchPicture() {
        while (true) {
            delay(LOOK_MS)
            if (current?.session != true || !rules.watchesPicture(now())) { before = null; continue }
            val view = picture()
            val pixels = view?.let { copy(it) }
            val old = before
            before = pixels
            val moves = if (pixels == null || pixels.all { it == pixels[0] }) {
                // No picture to look at: apps draw on the glasses' display themselves, the copy failed, or
                // Android leaves a protected film out of it. A film has sound.
                context.getSystemService(AudioManager::class.java).isMusicActive
            } else {
                if (old == null) continue
                lastShare = PictureChange.share(old, pixels)
                PictureChange.moved(old, pixels)
            }
            if (moves) {
                rules.moved(now())
                if (_level.value != Level.Picture) again()
            }
        }
    }

    private suspend fun copy(view: SurfaceView): IntArray? {
        if (!view.holder.surface.isValid) return null
        val done = CompletableDeferred<Int>()
        runCatching { PixelCopy.request(view, small, { done.complete(it) }, Handler(Looper.getMainLooper())) }.onFailure { return null }
        if (done.await() != PixelCopy.SUCCESS) return null
        return IntArray(small.width * small.height).also { small.getPixels(it, 0, small.width, 0, 0, small.width, small.height) }
    }

    // ---- pixel shift ---------------------------------------------------------------------------

    private var simulatedStep: Long? = null

    private fun applyShift() {
        val t = current
        val on = setup.rules.enabled && setup.shift && t?.session == true
        val to = if (on) PixelShift.at(simulatedStep ?: (now() / PixelShift.STEP_MS), verticalOnly = t?.twoEyes == true) else 0 to 0
        if (shift(to.first, to.second)) shifted = to
    }

    // ---- the window ----------------------------------------------------------------------------

    private fun show(t: Target, level: Level) {
        val old = window
        if (!Settings.canDrawOverlays(context)) return failed("no \"display over other apps\" permission")
        val display = context.getSystemService(DisplayManager::class.java).getDisplay(t.displayId) ?: return failed("display ${t.displayId} is gone")
        // The new window first: no frame of the picture shows between the two.
        val new = runCatching { Cover(context, display, level, t, setup.clock).also { it.show() } }.getOrElse { return failed("$it") }
        failure = null
        old?.hide()
        window = new
        if (_level.value != level) log("Screen protection: " + when (level) {
            Level.Black -> "the glasses are not worn; black on display ${t.displayId}" + if (t.session) "" else " (no session, over the mirrored phone)"
            Level.Dark -> "idle; dark screen"
            else -> "idle; dimmed"
        })
        _level.value = level
        if (level == Level.Black) Unseen.begin()
    }

    /** Why the last try failed, logged once. */
    private var failure: String? = null
    private fun failed(why: String) {
        if (failure != why) log("Screen protection: can't cover the glasses' display: $why")
        failure = why
    }

    private fun hide(why: String?) {
        val w = window ?: return
        w.hide()
        window = null
        _level.value = Level.Picture
        log("Screen protection: the picture is back" + (why?.let { " ($it)" } ?: " (the session or the display ended)"))
    }

    /** Diag `oled:worn:<0|1|auto>`: plays the wear sensor. */
    fun simulateWear(w: RestRules.Wear?) { simulatedWear.value = w }
    /** Diag `oled:idle:<seconds|auto>`: this time for "not worn" and dim, twice it for dark. */
    fun simulateAfter(ms: Long?) { simulatedAfter.value = ms }
    /** Diag `oled:shift:<step|auto>`: the pixel shift of this step. */
    fun simulateShift(step: Long?) { simulatedStep = step; applyShift() }
    /** Diag `oled:pause[:<minutes>]`: the picture stays for a while; it ends by itself. */
    fun pause(ms: Long) { rules.pause(ms, now()); again() }
    fun summary(): String = rules.summary(now()) + (simulatedWear.value?.let { " (wear simulated)" } ?: "") +
        (if (lastShare >= 0) "; last change of the picture ${(lastShare * 1000).toInt() / 10f} %" else "") +
        "; shift ${shifted.first},${shifted.second}" + (if (Unseen.now) "; the views rest" else "") +
        when { window != null -> "; window on display ${window?.displayId}"; failure != null -> "; can't cover: $failure"; else -> "" }

    /**
     * Touchable on purpose: Android caps non-touchable overlays at 80 % opacity, which is not black. It keeps the
     * screen on only where the session's own window under it does (a work display's renderer); on a
     * display that hosts apps, and with no session, it leaves the phone's screen timeout alone.
     */
    private class Cover(context: Context, display: Display, level: Level, private val t: Target, clock: Boolean) {
        val displayId = display.displayId
        private val windowContext = context.createDisplayContext(display)
            .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        private val wm = windowContext.getSystemService(WindowManager::class.java)
        private val opaque = level != Level.Dim
        private val view: View = if (level == Level.Dark && clock) DarkClock(windowContext, t.twoEyes)
            else View(windowContext).apply { setBackgroundColor(if (opaque) Color.BLACK else Color.argb(DIM_ALPHA, 0, 0, 0)) }

        fun show() = wm.addView(
            view,
            WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or (if (t.keepOn) WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON else 0) or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                if (opaque) PixelFormat.OPAQUE else PixelFormat.TRANSLUCENT,
            ).apply { title = "XR Buddy screen protection"; fitInsetsTypes = 0 },
        )

        fun hide() { runCatching { wm.removeViewImmediate(view) } }
    }

    /** The dark screen: the time, small and grey, at another place each minute. [twoEyes]: the same place in each half. */
    private class DarkClock(context: Context, private val twoEyes: Boolean) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CLOCK_GREY; textSize = CLOCK_DP * resources.displayMetrics.density }
        private val tick = object : Runnable {
            override fun run() { invalidate(); postDelayed(this, 60_000 - System.currentTimeMillis() % 60_000 + 50) }
        }

        override fun onAttachedToWindow() { super.onAttachedToWindow(); tick.run() }
        override fun onDetachedFromWindow() { removeCallbacks(tick); super.onDetachedFromWindow() }

        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(Color.BLACK)
            val text = DateFormat.getTimeFormat(context).format(Date())
            val w = if (twoEyes) width / 2f else width.toFloat()
            // A place for each minute, away from the edges, where the glasses' lenses blur.
            val at = java.util.Random(System.currentTimeMillis() / 60_000 * 7919)
            val x = w * 0.15f + at.nextFloat() * (w * 0.7f - paint.measureText(text)).coerceAtLeast(0f)
            val y = height * 0.2f + at.nextFloat() * height * 0.6f
            canvas.drawText(text, x, y, paint)
            if (twoEyes) canvas.drawText(text, x + w, y, paint)
        }
    }

    companion object {
        /** The window is put on top again this often. */
        private const val ON_TOP_MS = 60_000L
        /** A session that follows a rested picture within this time is its restart (a mode switch, a re-plug). */
        private const val RESTART_MS = 60_000L
        /** How often the picture is looked at while nobody touches anything. */
        private const val LOOK_MS = 5_000L
        /** The black window stays up to this long for a new picture under it, and then until that one is on the display. */
        private const val FRESH_MS = 300L
        private const val SWAP_MS = 25L
        /** The dimming: this much black (of 255) over the picture. */
        private const val DIM_ALPHA = 165
        private const val CLOCK_GREY = 0xFF606060.toInt()
        private const val CLOCK_DP = 26f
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
