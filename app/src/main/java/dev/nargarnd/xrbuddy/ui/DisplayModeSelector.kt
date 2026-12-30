package dev.nargarnd.xrbuddy.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.glasses.Canvas
import dev.nargarnd.xrbuddy.session.SessionManager
import dev.nargarnd.xrbuddy.ui.theme.Choice
import dev.nargarnd.xrbuddy.ui.theme.ChoiceRow
import dev.nargarnd.xrbuddy.ui.theme.Xr
import dev.nargarnd.xrbuddy.util.text

/**
 * What the glasses show (#144): the five display modes, the current one selected, each mode the
 * glasses can't show now greyed with its reason ([SessionManager.unavailableReason]). The same
 * control on the trackpad's Mode panel and on the main screen's session card. [onPicked] runs after
 * a mode is asked for; the session restarts as needed.
 */
@Composable
internal fun DisplayModeSelector(app: XrBuddyApp, modifier: Modifier = Modifier, track: Color = Xr.Surface, onPicked: () -> Unit = {}) {
    val session by app.session.state.collectAsStateWithLifecycle()
    val settings by app.session.settings.collectAsStateWithLifecycle()
    val glasses by app.glasses.state.collectAsStateWithLifecycle()
    val caps by app.glasses.capabilities.collectAsStateWithLifecycle()
    val glassesDisplay by app.displays.display.collectAsStateWithLifecycle()
    val link = glassesControlInputs(app)
    // The 3D modes also wait on the phone's depth speed, measured during a session.
    val depth by dev.nargarnd.xrbuddy.media.depth.DepthPerf.measures.collectAsStateWithLifecycle()
    // And on whether the depth model gave usable maps on any path (#196).
    val depthFallback by dev.nargarnd.xrbuddy.media.depth.DepthPerf.fallback.collectAsStateWithLifecycle()
    val modes = SessionManager.DisplayMode.entries
    val mode = app.session.displayMode(settings, Canvas.of(glasses.displayMode))
    val reasons = remember(caps, glassesDisplay, session, settings, depth, depthFallback, *link) { modes.map { app.session.unavailableReason(it) } }
    ChoiceRow(
        modes.mapIndexed { i, m -> Choice(m.short, reasons[i]?.text()) },
        selected = modes.indexOf(mode), modifier = modifier, track = track,
    ) { i -> app.session.setDisplayMode(modes[i]); onPicked() }
}
