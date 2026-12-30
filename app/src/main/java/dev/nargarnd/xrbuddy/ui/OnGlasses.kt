package dev.nargarnd.xrbuddy.ui

import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.media.SbsSession
import dev.nargarnd.xrbuddy.moonlight.MoonlightScreens
import dev.nargarnd.xrbuddy.session.SessionManager
import dev.nargarnd.xrbuddy.text.UiText

/** What the main screen's session card says the glasses show, and its button's label (#145). */
internal data class OnGlasses(val line: UiText, val button: UiText)

/** What a film does, for the card. */
internal enum class FilmNow { Playing, Paused, Starting }

/**
 * The card's text from what runs: a film ([film]; null for none), XR Space ([spaceWindows] windows;
 * null when it is closed), a Moonlight [stream], else Glasses Home.
 * The button opens the trackpad's screen, which is the film's or the space's remote while they run.
 */
internal fun onGlasses(film: FilmNow?, spaceWindows: Int?, stream: MoonlightScreens.Stream?): OnGlasses {
    val trackpad = UiText(R.string.on_glasses_open_trackpad)
    return when {
        film != null -> OnGlasses(
            UiText(
                when (film) {
                    FilmNow.Playing -> R.string.on_glasses_film_playing
                    FilmNow.Paused -> R.string.on_glasses_film_paused
                    FilmNow.Starting -> R.string.on_glasses_film_starting
                },
            ),
            UiText(R.string.on_glasses_open_film),
        )
        spaceWindows != null -> OnGlasses(
            if (spaceWindows == 0) UiText(R.string.on_glasses_space_empty) else UiText.plural(R.plurals.on_glasses_space, spaceWindows, spaceWindows),
            UiText(R.string.on_glasses_open_space),
        )
        stream != null -> {
            val from = stream.pc.ifEmpty { stream.app }
            OnGlasses(if (from.isEmpty()) UiText(R.string.on_glasses_stream) else UiText(R.string.on_glasses_stream_from, from), trackpad)
        }
        else -> OnGlasses(UiText(R.string.on_glasses_home), trackpad)
    }
}

/** [onGlasses] for what runs now; null without an active session. Main thread (the card, diag `card`). */
internal fun onGlassesNow(app: XrBuddyApp): OnGlasses? {
    val session = app.session.state.value as? SessionManager.State.Active ?: return null
    val film = when (val f = app.sbs.state.value) {
        is SbsSession.State.Playing -> if (f.paused) FilmNow.Paused else FilmNow.Playing
        is SbsSession.State.Preparing -> FilmNow.Starting
        else -> null
    }
    return onGlasses(film, session.space?.let { app.session.space.windows.chips.value.size }, MoonlightScreens.stream.value)
}
