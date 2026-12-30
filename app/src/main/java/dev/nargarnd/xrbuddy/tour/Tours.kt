package dev.nargarnd.xrbuddy.tour

import androidx.annotation.StringRes
import dev.nargarnd.xrbuddy.R

/**
 * One popup of a tour: [id] names the control it points at (`<tour key>.<name>`), and the app keeps
 * the ids that were seen ([TourStore]). A step added to a tour that was seen shows alone; a changed
 * text with the same id does not show again, so a step whose meaning changes gets a new id.
 */
data class TourStep(val id: String, @param:StringRes val text: Int)

/** The tour of one phone screen (#122): its steps in the order they show. [key] is also the diag name. */
data class Tour(val key: String, val steps: List<TourStep>) {
    val ids: List<String> get() = steps.map { it.id }
}

/** What the user did with the tours. */
data class TourPrefs(
    val seen: Set<String> = emptySet(),
    /** Settings › App tour › Skip all remaining tours: no step shows again, a new one included. */
    val skipAll: Boolean = false,
    /** The unlock was explained before a lock ("Got it"); only "Reset all tours" clears it. */
    val lockExplained: Boolean = false,
)

/**
 * The steps of [tour] still to show, in order: those not seen whose control is on the screen now
 * ([present]: a step for a control that shows only in some states waits for it). None after Skip all.
 */
fun pendingSteps(tour: Tour, prefs: TourPrefs, present: Set<String>): List<TourStep> =
    if (prefs.skipAll) emptyList() else tour.steps.filter { it.id !in prefs.seen && it.id in present }

private fun tour(key: String, vararg steps: Pair<String, Int>) = Tour(key, steps.map { (name, text) -> TourStep("$key.$name", text) })

/**
 * The phone screens' tours. A step says what its screen does not say already: a control with no
 * label, a gesture, an effect that is hard to guess. A step that only repeats a label or a caption
 * does not belong here, and a screen whose controls all explain themselves has no tour. The
 * screens on the glasses have none; Glasses Home has one coach card at the first session instead
 * ([HOME_COACH]).
 */
object Tours {
    /**
     * Glasses Home's coach card (#152): how the phone moves the pointer. Kept with the tours' seen
     * steps, so Skip all stops it and Reset all brings it back; not a step of a phone screen's tour.
     */
    const val HOME_COACH = "home.coach"

    /** Whether Glasses Home shows its coach card. */
    fun homeCoachPending(prefs: TourPrefs): Boolean = !prefs.skipAll && HOME_COACH !in prefs.seen

    val Main = tour(
        "main",
        "session" to R.string.tour_main_session,
        "video" to R.string.tour_main_video,
        "camera" to R.string.tour_main_camera,
        "glasses" to R.string.tour_main_glasses,
    )

    val Trackpad = tour(
        "trackpad",
        "surface" to R.string.tour_trackpad_surface,
        "lock" to R.string.tour_trackpad_lock,
        "mode" to R.string.tour_trackpad_mode,
        "type" to R.string.tour_trackpad_type,
        "glasses" to R.string.tour_trackpad_glasses,
        "app" to R.string.tour_trackpad_app,
        "nav" to R.string.tour_trackpad_nav,
    )

    val Space = tour(
        "space",
        "windows" to R.string.tour_space_windows,
        "surface" to R.string.tour_space_surface,
        "recenter" to R.string.tour_space_recenter,
        "settings" to R.string.tour_space_settings,
        "lock" to R.string.tour_space_lock,
        "exit" to R.string.tour_space_exit,
    )

    /** The film pauses for this tour (#122), and plays again when it ends; its last step is Play. */
    val Film = tour(
        "film",
        "volume" to R.string.tour_film_volume,
        "tracks" to R.string.tour_film_tracks,
        "lock" to R.string.tour_film_lock,
        "play" to R.string.tour_film_play,
    )

    val Sbs = tour(
        "sbs",
        "video" to R.string.tour_sbs_video,
        "format" to R.string.tour_sbs_format,
    )

    val Setup = tour("setup", "items" to R.string.tour_setup_items)

    val Settings = tour("settings", "tour" to R.string.tour_settings_tour)

    val Diagnostics = tour("diagnostics", "report" to R.string.tour_diagnostics_report)

    val SettingsDisplay = tour("settings_display", "density" to R.string.tour_settings_display_density)

    val SettingsSound = tour("settings_sound", "link" to R.string.tour_settings_sound_link)

    val SpaceSettings = tour("space_settings", "calibrate" to R.string.tour_space_settings_calibrate)

    val Advanced = tour("advanced", "card" to R.string.tour_advanced_card)

    val all = listOf(Main, Trackpad, Space, Film, Sbs, Setup, Settings, Diagnostics, SettingsDisplay, SettingsSound, SpaceSettings, Advanced)

    fun of(key: String): Tour? = all.firstOrNull { it.key == key }
}
