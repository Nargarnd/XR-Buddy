package dev.nargarnd.xrbuddy.ui

import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.media.SbsSession
import dev.nargarnd.xrbuddy.moonlight.MoonlightScreens
import dev.nargarnd.xrbuddy.session.SessionManager

/** What the main screen's session card says the glasses show, and its button's label (#145). */
internal data class OnGlasses(val line: String, val button: String)

/**
 * The card's text from what runs: a film ([film]: "playing", "paused", "starting"; null for none),
 * XR Space ([spaceWindows] windows; null when it is closed), a Moonlight [stream], else Glasses Home.
 * The button opens the trackpad's screen, which is the film's or the space's remote while they run.
 */
internal fun onGlasses(film: String?, spaceWindows: Int?, stream: MoonlightScreens.Stream?): OnGlasses = when {
    film != null -> OnGlasses("a film, $film", "Open film remote")
    spaceWindows != null -> OnGlasses("XR Space · " + when (spaceWindows) { 0 -> "no windows"; 1 -> "1 window"; else -> "$spaceWindows windows" }, "Open XR Space remote")
    stream != null -> OnGlasses("Moonlight · " + stream.pc.ifEmpty { stream.app.ifEmpty { "stream" } }, "Open trackpad")
    else -> OnGlasses("Glasses Home", "Open trackpad")
}

/** [onGlasses] for what runs now; null without an active session. Main thread (the card, diag `card`). */
internal fun onGlassesNow(app: XrBuddyApp): OnGlasses? {
    val session = app.session.state.value as? SessionManager.State.Active ?: return null
    val film = when (val f = app.sbs.state.value) {
        is SbsSession.State.Playing -> if (f.paused) "paused" else "playing"
        is SbsSession.State.Preparing -> "starting"
        else -> null
    }
    return onGlasses(film, session.space?.let { app.session.space.windows.chips.value.size }, MoonlightScreens.stream.value)
}
