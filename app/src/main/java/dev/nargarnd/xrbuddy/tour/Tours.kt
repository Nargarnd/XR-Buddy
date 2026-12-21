package dev.nargarnd.xrbuddy.tour

/**
 * One popup of a tour: [id] names the control it points at (`<tour key>.<name>`), and the app keeps
 * the ids that were seen ([TourStore]). A step added to a tour that was seen shows alone; a changed
 * text with the same id does not show again, so a step whose meaning changes gets a new id.
 */
data class TourStep(val id: String, val text: String)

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

private fun tour(key: String, vararg steps: Pair<String, String>) = Tour(key, steps.map { (name, text) -> TourStep("$key.$name", text) })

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
        "session" to "Start a session here. During a session, this button opens the trackpad.",
        "video" to "Play a film on the glasses. Make it 3D turns a normal film into 3D.",
        "camera" to "Shows the room on the glasses. Each tap: small, full, off.",
        "glasses" to "Tap a preset to use it. Hold it to update or delete it.",
    )

    val Trackpad = tour(
        "trackpad",
        "surface" to "Move a finger to move the pointer on the glasses. Tap with two fingers: Back. Tap with three: Glasses Home.",
        "lock" to "Lock: the phone screen goes dark, the glasses stay on. Hold Volume Down to unlock.",
        "mode" to "What the glasses show. A change can stop the picture for a few seconds.",
        "type" to "Type on the phone. The text goes to the selected field on the glasses.",
        "glasses" to "Brightness, presets and other controls of the glasses.",
        "app" to "Opens the XR Buddy main screen. Back returns here.",
        "nav" to "Back, Home and the running apps, on the glasses.",
    )

    val Space = tour(
        "space",
        "windows" to "Tap a chip to select its window. Tap twice to bring the window in front of you.",
        "surface" to "Tap with two fingers: Back. The other gestures are shown here.",
        "recenter" to "Puts the windows in front of you again. A tap with three fingers does the same.",
        "settings" to "The settings of XR Space.",
        "lock" to "The phone screen goes dark, the glasses stay on. Hold Volume Down to unlock.",
        "exit" to "Closes XR Space. The windows wait for the next time.",
    )

    /** The film pauses for this tour (#122), and plays again when it ends; its last step is Play. */
    val Film = tour(
        "film",
        "volume" to "The volume of the glasses.",
        "tracks" to "Subtitles and audio tracks. Subtitles can also come from a file.",
        "lock" to "Lock: the phone screen goes dark, the film plays on. Hold Volume Down to unlock.",
        "play" to "The film is paused for this tour. It plays again when you tap Done.",
    )

    val Sbs = tour(
        "sbs",
        "video" to "The film to play. The button on the right changes it.",
        "format" to "Detect for me is for side-by-side 3D films. For a normal film, pick Normal 2D or Make it 3D.",
    )

    val Setup = tour("setup", "items" to "A red dot shows an item to fix. Its button fixes it.")

    val Settings = tour("settings", "tour" to "Stop the tours that are left, or show them all again.")

    val Diagnostics = tour("diagnostics", "report" to "Copies a report about the phone and the glasses, to paste into a problem report.")

    val SettingsDisplay = tour("settings_display", "density" to "The size of things on the glasses. Lower shows more, higher shows bigger.")

    val SettingsSound = tour("settings_sound", "link" to "Try this if the sound of the glasses crackles.")

    val SpaceSettings = tour("space_settings", "calibrate" to "Do this when the windows move by themselves.")

    val Advanced = tour("advanced", "card" to "Change these only to fix a problem.")

    val all = listOf(Main, Trackpad, Space, Film, Sbs, Setup, Settings, Diagnostics, SettingsDisplay, SettingsSound, SpaceSettings, Advanced)

    fun of(key: String): Tour? = all.firstOrNull { it.key == key }
}
