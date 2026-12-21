package dev.nargarnd.xrbuddy.space.windows

import android.os.Bundle
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.ui.theme.LaunchRow
import dev.nargarnd.xrbuddy.ui.theme.LaunchStack
import dev.nargarnd.xrbuddy.ui.theme.Xr
import dev.nargarnd.xrbuddy.ui.theme.XrTheme
import dev.nargarnd.xrbuddy.ui.theme.XrType

/**
 * The question in a new window of XR Space whose app runs already, on the phone, on the glasses' own
 * display or in another window: move it into the window as it is, or start it fresh there
 * ([SpaceWindows.Arrival]). A task that can't move (split screen, picture-in-picture, a floating
 * window) greys "Move it here" with the reason. The user answers with the space's pointer, as in
 * any window.
 *
 * It has a task of its own on its window's display, under the app once that comes in, and never
 * lives on the phone: a display that goes away would move it there, so it closes instead. Back does
 * nothing; closing the window from its handle bar leaves the app where it runs.
 */
class SpaceAskActivity : ComponentActivity() {
    /** An answer was given and is being acted on: the buttons are off until [rearm]. */
    private val answered = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val displayId = display.displayId
        if (displayId == Display.DEFAULT_DISPLAY) { finishAndRemoveTask(); return }
        val pkg = intent.getStringExtra(EXTRA_PACKAGE) ?: run { finishAndRemoveTask(); return }
        val where = intent.getStringExtra(EXTRA_WHERE) ?: "on the phone"
        val cantMove = intent.getStringExtra(EXTRA_CANT_MOVE)
        enableEdgeToEdge()
        val app = XrBuddyApp.from(this)
        open[displayId] = this
        asking.value = true
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) { override fun handleOnBackPressed() = Unit })
        val pm = packageManager
        val info = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
        val label = info?.let { pm.getApplicationLabel(it).toString() } ?: pkg
        val icon = info?.let { runCatching { pm.getApplicationIcon(it).toBitmap(ICON_PX, ICON_PX).asImageBitmap() }.getOrNull() }
        setContent {
            XrTheme {
                var answered by this@SpaceAskActivity.answered
                fun answer(arrival: SpaceWindows.Arrival) {
                    if (answered) return
                    answered = true
                    app.log.log("XR Space: the user picked \"${arrival.label}\" on display $displayId")
                    app.session.spaceAnswered(displayId, arrival)
                }
                Box(Modifier.fillMaxSize().background(Xr.Bg), contentAlignment = Alignment.Center) {
                    Column(Modifier.widthIn(max = 520.dp).padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            if (icon != null) Image(icon, null, Modifier.size(56.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(label, color = Xr.Text, fontSize = XrType.Title, fontWeight = FontWeight.Bold, maxLines = 1)
                                Text("is open $where", color = Xr.TextMuted, fontSize = XrType.BodyLarge)
                            }
                        }
                        LaunchStack {
                            LaunchRow(
                                title = "Move it here",
                                icon = Icons.Filled.SwapHoriz,
                                // When it can't move, "Start fresh" is the one filled.
                                primary = cantMove == null,
                                status = cantMove ?: "As it is now, as far as the app keeps it",
                                statusColor = if (cantMove == null) Xr.OnAccent else Xr.TextDim,
                                enabled = !answered && cantMove == null,
                            ) { answer(SpaceWindows.Arrival.Move) }
                            LaunchRow(
                                title = "Start fresh",
                                icon = Icons.Filled.Replay,
                                primary = cantMove != null,
                                status = "Closes it $where and opens it new",
                                statusColor = if (cantMove != null) Xr.OnAccent else Xr.TextDim,
                                enabled = !answered,
                            ) { answer(SpaceWindows.Arrival.Fresh) }
                        }
                        Text(
                            "To leave it $where, close this window.",
                            color = Xr.TextDim, fontSize = XrType.Body,
                        )
                    }
                }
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
        asking.value = open.isNotEmpty()
    }

    companion object {
        private const val EXTRA_PACKAGE = "package"
        private const val EXTRA_WHERE = "where"
        private const val EXTRA_CANT_MOVE = "cant_move"
        private const val ICON_PX = 144

        /** The questions open now, by display: [finishOn] closes one when it is answered or its window closes. */
        private val open = java.util.concurrent.ConcurrentHashMap<Int, SpaceAskActivity>()

        /**
         * What the activity needs: the app's package, where it runs ("on the phone", "on the
         * glasses", "in another window") and, if its task can't move, why.
         */
        fun extras(pkg: String, where: String, cantMove: String?): Map<String, String> =
            mapOf(EXTRA_PACKAGE to pkg, EXTRA_WHERE to where) + (cantMove?.let { mapOf(EXTRA_CANT_MOVE to it) } ?: emptyMap())

        /** Any thread: the answer on [displayId] was not acted on (the space closed meanwhile): its buttons work again. */
        fun rearm(displayId: Int) { open[displayId]?.let { a -> a.runOnUiThread { a.answered.value = false } } }

        /** Main thread: closes the question on [displayId], if there is one. */
        fun finishOn(displayId: Int) { open.remove(displayId)?.finishAndRemoveTask(); asking.value = open.isNotEmpty() }

        /** A question is open: the trackpad's tour waits, since the user answers with the trackpad (#122). */
        val asking = kotlinx.coroutines.flow.MutableStateFlow(false)
    }
}
