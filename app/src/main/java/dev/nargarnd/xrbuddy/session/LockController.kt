package dev.nargarnd.xrbuddy.session

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.shell.ShellClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Lock mode: the phone panel is powered off (SurfaceControl, the path Extinguish uses on this
 * phone) while the glasses keep working, and a full-screen overlay swallows any touch that the
 * digitizer might still report. Never touches the keyguard (it would flicker the glasses).
 *
 * Unlock is triggered by the trackpad activity (long-press Volume Down) or by the session ending.
 */
class LockController(
    private val context: Context,
    private val shell: ShellClient,
    private val log: (String) -> Unit,
) {
    private val _locked = MutableStateFlow(false)
    val locked: StateFlow<Boolean> = _locked

    /** Invoked right after the panel goes off (the session moves input focus to the glasses). */
    var onLocked: (() -> Unit)? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val wm = context.getSystemService(WindowManager::class.java)
    private var blocker: View? = null

    private val power = PanelPower(wantOn = { !_locked.value }) { on ->
        withContext(Dispatchers.IO) { runCatching { shell.service?.setInternalDisplayPower(on) ?: false }.getOrDefault(false) }
    }

    init {
        // The service that was to turn the panel on may have died with it off.
        scope.launch {
            shell.state.collect { s ->
                if (s is ShellClient.State.Ready) power.serviceBack()?.let { ok -> log("Lock: the shell service is back; panel on" + if (ok) "" else " failed") }
            }
        }
    }

    fun lock() {
        if (_locked.value) return
        _locked.value = true
        // The blocker covers the trackpad: no plain touches through it for TalkBack (#172).
        dev.nargarnd.xrbuddy.trackpad.TouchPassthrough.cover(this, true)
        showBlocker()
        scope.launch {
            val ok = power.apply(on = false) ?: return@launch
            log(if (ok) "Locked: panel off" else "Lock: panel power call failed (overlay only)")
            if (_locked.value) onLocked?.invoke()
        }
    }

    fun unlock(reason: String = "user") {
        if (!_locked.value) return
        _locked.value = false
        dev.nargarnd.xrbuddy.trackpad.TouchPassthrough.cover(this, false)
        scope.launch {
            val ok = power.apply(on = true)
            // Locked again meanwhile: the blocker is that lock's now.
            if (_locked.value) return@launch
            hideBlocker()
            log("Unlocked ($reason)${if (ok == true) "" else "; panel power call failed, sent again when the shell service is back"}")
        }
    }

    private fun showBlocker() {
        if (blocker != null || !android.provider.Settings.canDrawOverlays(context)) return
        val v = object : View(context) {
            init {
                // A pane that TalkBack announces as it shows, before the panel goes dark (#173).
                accessibilityPaneTitle = context.getString(R.string.overlay_lock) // what TalkBack says as it shows (#173)
            }
            private var threeDownAt = 0L
            override fun onTouchEvent(event: MotionEvent): Boolean {
                // Emergency unlock without volume keys: hold three fingers for 4 s.
                when (event.actionMasked) {
                    MotionEvent.ACTION_POINTER_DOWN -> if (event.pointerCount == 3) threeDownAt = event.eventTime
                    MotionEvent.ACTION_MOVE -> if (event.pointerCount >= 3 && threeDownAt > 0 && event.eventTime - threeDownAt > 4000) {
                        threeDownAt = 0; unlock("three-finger hold")
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_UP -> if (event.pointerCount <= 3) threeDownAt = 0
                }
                return true // swallow everything
            }
        }.apply { setBackgroundColor(Color.BLACK) }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.OPAQUE,
        ).apply {
            title = "XR Buddy lock"
            fitInsetsTypes = 0
        }
        runCatching { wm.addView(v, params); blocker = v }.onFailure { log("Lock overlay failed: $it") }
    }

    private fun hideBlocker() {
        blocker?.let { runCatching { wm.removeViewImmediate(it) } }
        blocker = null
    }
}
