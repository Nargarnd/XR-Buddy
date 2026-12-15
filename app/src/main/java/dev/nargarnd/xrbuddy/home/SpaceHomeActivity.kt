package dev.nargarnd.xrbuddy.home

import android.os.Bundle
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.ui.theme.XrTheme

/**
 * XR Space's app picker: Glasses Home's screen in a window of the space (the plan, 5.5), with its
 * favourites, folders and search. A tap on an app opens that app in this window's place.
 *
 * Not Glasses Home itself: that one is single-task, and a second start of it would take the Home on
 * the glasses away. This activity has a task of its own on its window's display, and never lives on
 * the phone: a display that goes away would move it there, so it closes instead.
 */
class SpaceHomeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val displayId = display.displayId
        if (displayId == Display.DEFAULT_DISPLAY) { finishAndRemoveTask(); return }
        enableEdgeToEdge()
        val app = XrBuddyApp.from(this)
        app.log.log("XR Space: app picker on display $displayId")
        open[displayId] = this
        // Back does nothing: the window closes from its handle bar.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) { override fun handleOnBackPressed() = Unit })
        setContent {
            XrTheme {
                HomeScreen(
                    displayId = displayId,
                    showRunningPanel = remember { mutableStateOf(false) },
                    onLaunch = { component, label ->
                        app.log.log("XR Space: picked $label")
                        app.session.spacePicked(displayId, component)
                    },
                    onMoonlight = {},
                    onClose = {},
                    picker = true,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (display.displayId == Display.DEFAULT_DISPLAY) finishAndRemoveTask()
    }

    /** A move to another display comes here (the activity handles the size changes itself). */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (display.displayId == Display.DEFAULT_DISPLAY) finishAndRemoveTask()
    }

    override fun onDestroy() {
        super.onDestroy()
        open.entries.removeIf { it.value === this }
    }

    companion object {
        /** The pickers open now, by display: [finishOn] closes one before its display goes. */
        private val open = java.util.concurrent.ConcurrentHashMap<Int, SpaceHomeActivity>()

        /** Main thread: closes the picker on [displayId], if there is one. */
        fun finishOn(displayId: Int) { open.remove(displayId)?.finishAndRemoveTask() }
    }
}
