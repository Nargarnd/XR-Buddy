package dev.nargarnd.xrbuddy.trackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * Gesture engine for the phone-as-trackpad surface.
 *
 *  - one finger: relative pointer movement with acceleration
 *  - tap: left click
 *  - long-press (finger still), then move: drag; lift to release
 *  - two fingers moving: scroll (vertical / horizontal), also while dragging (XR Space resizes
 *    the window it holds)
 *  - two-finger tap: Back
 *  - three-finger tap: Home (handled by the activity through [onThreeFingerTap])
 */
class TrackpadView(context: Context) : View(context) {

    var pointer: PointerSink? = null
    var onThreeFingerTap: (() -> Unit)? = null
    /** User multipliers from settings. */
    var speed: Float = 1f
    var scrollSpeed: Float = 1f

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val handler = Handler(Looper.getMainLooper())

    private var downTime = 0L
    private var startX = 0f
    private var startY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var lastT = 0L
    private var maxPointers = 0
    private var moved = false
    private var dragging = false
    private var scrollAccumV = 0f
    private var scrollAccumH = 0f
    private var lastScrollY = 0f
    private var lastScrollX = 0f

    private val longPress = Runnable {
        if (!moved && maxPointers == 1) {
            dragging = true
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            pointer?.dragStart()
            invalidate()
        }
    }

    // Where the surface is on the screen, for TalkBack's passthrough (#172).
    private val shown = android.graphics.Rect()
    private var reported: android.graphics.Rect? = null

    private var seen = false

    /**
     * The surface's area goes to [TouchPassthrough] only while it shows and its window has the focus:
     * a sheet, a dialog or another app over it keeps TalkBack's own touch handling.
     */
    private val window = IntArray(2)

    private fun report() {
        // In screen pixels: the visible part in the window, moved by the window's place on the screen
        // (not at 0,0 in split screen).
        val rect = if (seen && hasWindowFocus() && getGlobalVisibleRect(shown)) {
            rootView.getLocationOnScreen(window)
            android.graphics.Rect(shown).apply { offset(window[0], window[1]) }
        } else null
        if (rect == reported) return
        TouchPassthrough.set(this, rect)
        reported = rect
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        report()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        seen = isVisible
        report()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        report()
    }

    override fun onDetachedFromWindow() {
        seen = false
        report()
        super.onDetachedFromWindow()
    }

    /** Tint while dragging. The hint text lives in the Compose layer above this view. */
    private val dragColor = Color.argb(60, 124, 199, 255)

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        val p = pointer ?: return true
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downTime = ev.eventTime
                startX = ev.x; startY = ev.y
                lastX = ev.x; lastY = ev.y; lastT = ev.eventTime
                maxPointers = 1
                moved = false
                dragging = false
                handler.postDelayed(longPress, LONG_PRESS_MS)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                maxPointers = maxOf(maxPointers, ev.pointerCount)
                handler.removeCallbacks(longPress)
                if (ev.pointerCount == 2) {
                    lastScrollY = (ev.getY(0) + ev.getY(1)) / 2f
                    lastScrollX = (ev.getX(0) + ev.getX(1)) / 2f
                    scrollAccumV = 0f; scrollAccumH = 0f
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (ev.pointerCount >= 2) {
                    val cy = (ev.getY(0) + ev.getY(1)) / 2f
                    val cx = (ev.getX(0) + ev.getX(1)) / 2f
                    val dy = cy - lastScrollY
                    val dx = cx - lastScrollX
                    lastScrollY = cy; lastScrollX = cx
                    if (abs(dy) > 1f || abs(dx) > 1f) moved = true
                    // Finger up = content scrolls down = negative wheel value (matches the probe).
                    scrollAccumV += dy / SCROLL_PX_PER_TICK * scrollSpeed
                    scrollAccumH += dx / SCROLL_PX_PER_TICK * scrollSpeed
                    if (abs(scrollAccumV) >= 0.25f || abs(scrollAccumH) >= 0.25f) {
                        p.scroll(scrollAccumV, -scrollAccumH)
                        scrollAccumV = 0f; scrollAccumH = 0f
                    }
                } else if (ev.pointerCount == 1) {
                    val dx = ev.x - lastX
                    val dy = ev.y - lastY
                    val dt = (ev.eventTime - lastT).coerceAtLeast(1)
                    lastX = ev.x; lastY = ev.y; lastT = ev.eventTime
                    if (!moved && hypot(ev.x - startX, ev.y - startY) > touchSlop) {
                        moved = true
                        handler.removeCallbacks(longPress)
                    }
                    if (moved || dragging) {
                        val gain = gain(hypot(dx, dy) / dt)
                        p.move(dx * gain, dy * gain)
                    }
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // One finger stays: it moves the pointer from where it is, without a jump.
                if (ev.pointerCount == 2) {
                    val stay = if (ev.actionIndex == 0) 1 else 0
                    lastX = ev.getX(stay); lastY = ev.getY(stay)
                }
                if (ev.pointerCount == 2 && maxPointers == 2 && !moved &&
                    ev.eventTime - downTime < TAP_MS
                ) {
                    performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    p.key(KeyEvent.KEYCODE_BACK)
                    moved = true // prevent the trailing ACTION_UP from clicking
                }
                if (ev.pointerCount == 3 && maxPointers == 3 && !moved && ev.eventTime - downTime < TAP_MS) {
                    performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    onThreeFingerTap?.invoke()
                    moved = true
                }
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPress)
                if (dragging) {
                    p.dragEnd()
                    dragging = false
                } else if (!moved && maxPointers == 1 && ev.eventTime - downTime < TAP_MS) {
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    p.click()
                }
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPress)
                if (dragging) { p.dragEnd(); dragging = false }
                invalidate()
            }
        }
        return true
    }

    /** Pointer gain as a function of finger speed (px/ms): slow = precise, fast = cover the screen. */
    private fun gain(fingerSpeed: Float): Float = (BASE_GAIN + min(fingerSpeed, 3f) * ACCEL) * speed

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (dragging) canvas.drawColor(dragColor)
    }

    companion object {
        const val LONG_PRESS_MS = 320L
        const val TAP_MS = 220L
        const val BASE_GAIN = 1.28f
        const val ACCEL = 0.72f
        const val SCROLL_PX_PER_TICK = 60f
    }
}
