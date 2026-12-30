package dev.nargarnd.xrbuddy.session

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityEvent
import dev.nargarnd.xrbuddy.XrBuddyApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Why XR Buddy has an accessibility service, whatever is in front on the phone:
 *  - the volume keys while the phone panel is off (unlock, answer/reject calls);
 *  - an external keyboard and mouse during a session, sent to the glasses
 *    ([dev.nargarnd.xrbuddy.input.ExternalInput], #123). The mouse's events are asked for only while
 *    passthrough wants them ([dev.nargarnd.xrbuddy.input.ExternalInput.mouseFilter]); the phone
 *    does not get the events this service takes.
 * It filters key and mouse events, and while TalkBack's explore by touch is on it lets the trackpad's
 * area take plain touches (#172); UI events are ignored, no screen content is read.
 *
 * Lock mode depends on it: locking moves input focus to the glasses, so without this filter the
 * volume keys reach the app on the glasses and just change the volume.
 */
class KeyAccessibilityService : AccessibilityService() {

    private var scope: CoroutineScope? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        _connected.value = true
        markEnabledOnce(this)
        val app = XrBuddyApp.from(this)
        app.log.log("Key service connected")
        scope?.cancel()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { s ->
            app.session.input.mouseFilter.onEach { takeMouse(it) }.launchIn(s)
            // The trackpad's surface takes plain touches while explore by touch is on (#172).
            kotlinx.coroutines.flow.combine(
                dev.nargarnd.xrbuddy.trackpad.TouchPassthrough.area, dev.nargarnd.xrbuddy.trackpad.TouchPassthrough.enabled,
            ) { area, on -> area.takeIf { on } }.distinctUntilChanged().onEach { passThrough(it) }.launchIn(s)
        }
    }

    private fun passThrough(area: android.graphics.Rect?) {
        val region = if (area != null) android.graphics.Region(area) else android.graphics.Region()
        runCatching { setTouchExplorationPassthroughRegion(android.view.Display.DEFAULT_DISPLAY, region) }
            .onSuccess { XrBuddyApp.from(this).log.log("Key service: touch passthrough asked for ${area?.toShortString() ?: "none"}") }
            .onFailure { XrBuddyApp.from(this).log.log("Key service: touch passthrough failed ($it)") }
    }

    /** Takes the mouse's events from the phone, or gives them back (AccessibilityServiceInfo.motionEventSources, Android 14). */
    private fun takeMouse(on: Boolean) {
        val info = serviceInfo ?: return
        val sources = if (on) InputDevice.SOURCE_MOUSE else 0
        if (info.motionEventSources == sources) return
        info.motionEventSources = sources
        serviceInfo = info
        XrBuddyApp.from(this).log.log("Key service: mouse events ${if (on) "taken for the glasses" else "left to the phone"}")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        _connected.value = false
        // No passthrough left behind for TalkBack while the service is gone (#172).
        passThrough(null)
        scope?.cancel(); scope = null
        XrBuddyApp.from(this).log.log("Key service unbound")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        _connected.value = false
        passThrough(null)
        scope?.cancel(); scope = null
        super.onDestroy()
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val session = XrBuddyApp.from(this).session
        // A gamepad's buttons go to the game past XR Buddy, and the volume keys to Android: they still say that
        // somebody is there (#235).
        val volume = event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || event.keyCode == KeyEvent.KEYCODE_VOLUME_UP
        if (event.flags and KeyEvent.FLAG_FROM_SYSTEM != 0 && (volume || KeyEvent.isGamepadButton(event.keyCode))) session.protection.input()
        return session.handleGlobalKey(event) || session.input.onKey(event)
    }

    override fun onMotionEvent(event: MotionEvent) {
        XrBuddyApp.from(this).session.input.onMotion(event)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    companion object {
        private val _connected = MutableStateFlow(false)
        /** True while Android has the service bound in this process. */
        val connected: StateFlow<Boolean> = _connected

        /** Listed in the enabled services *and* the master accessibility switch is on. */
        fun isEnabled(context: Context): Boolean = isListed(context) && isMasterOn(context)

        /** The user enabled it at some point (it is in the enabled-services list). */
        fun isListed(context: Context): Boolean {
            val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            val me = ComponentName(context, KeyAccessibilityService::class.java)
            return enabled.split(':').any { it.equals(me.flattenToString(), true) || it.equals(me.flattenToShortString(), true) }
        }

        fun isMasterOn(context: Context): Boolean =
            Settings.Secure.getInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1

        /**
         * Shell commands that bring the service back, for the two ways Android drops it:
         *  - the process died (an update, a crash): the service stays listed but is flagged as
         *    crashed and the master switch goes to 0. Android only re-evaluates when the list
         *    *changes*, so the service is taken out and put back, as toggling it in Settings does;
         *  - the app was force-stopped (HyperOS does that when you swipe it from recents): the
         *    package monitor removes the service from the list altogether, so it is re-added.
         */
        fun repairCommands(context: Context): List<String> {
            val list = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            val me = ComponentName(context, KeyAccessibilityService::class.java)
            val without = list.split(':').filter { it.isNotBlank() && !it.equals(me.flattenToString(), true) && !it.equals(me.flattenToShortString(), true) }
            val with = without + me.flattenToString()
            return listOf(
                "settings put secure enabled_accessibility_services '${without.joinToString(":")}'",
                "sleep 1",
                "settings put secure enabled_accessibility_services '${with.joinToString(":")}'",
                "settings put secure accessibility_enabled 1",
            )
        }

        private const val PREF_ENABLED_ONCE = "keyServiceEnabledOnce"

        /** The user enabled the service at least once on this phone; re-adding it is then their intent, not ours. */
        fun wasEnabledOnce(context: Context): Boolean =
            context.getSharedPreferences("session", Context.MODE_PRIVATE).getBoolean(PREF_ENABLED_ONCE, false)

        fun markEnabledOnce(context: Context) {
            context.getSharedPreferences("session", Context.MODE_PRIVATE).edit().putBoolean(PREF_ENABLED_ONCE, true).apply()
        }

        /** Enabled but not running, or dropped by a force-stop after the user had enabled it. */
        fun needsRepair(context: Context): Boolean =
            !connected.value && (isListed(context) || wasEnabledOnce(context))
    }
}
