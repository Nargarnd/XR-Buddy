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

/** Every phone screen's tour. The screens on the glasses (Glasses Home, XR Space) have none. */
object Tours {
    val Main = tour(
        "main",
        "session" to "This card shows the session. Plug in the glasses and start it here. During a session, this button opens the trackpad.",
        "video" to "Play a film on the glasses: 3D side by side, 2D, or 2D made into 3D (AI 3D).",
        "camera" to "See the room through the camera of the glasses. Each tap changes the view: small, full, off.",
        "glasses" to "The brightness and the presets of the glasses. \"All controls\" shows the other settings of the glasses.",
        "rows" to "Settings, and Setup & permissions. Setup shows what XR Buddy needs, and what to fix.",
    )

    val Trackpad = tour(
        "trackpad",
        "surface" to "Move one finger to move the pointer on the glasses. Tap to click, hold to drag, two fingers to scroll. A tap with two fingers goes back, a tap with three fingers goes to Glasses Home.",
        "lock" to "Lock phone: the phone screen goes dark and the glasses continue to work. Hold Volume Down to unlock.",
        "mode" to "What the glasses show: Standard, Wide, 3D and more. The session restarts to change it.",
        "type" to "Type text on the phone. The text goes to the selected field on the glasses.",
        "glasses" to "The controls of the glasses: brightness, presets and more.",
        "app" to "Open the XR Buddy app. Back comes back to the trackpad.",
        "nav" to "Back, Glasses Home, and the apps that run on the glasses.",
    )

    val Space = tour(
        "space",
        "windows" to "One chip for each window. Tap a chip to select its window. Tap two times to bring the window to where you look.",
        "surface" to "Move the pointer as on the trackpad. A tap with two fingers goes back. Hold the bar of a window to move the window. While you move it, use two fingers to change its size.",
        "recenter" to "Recenter puts the windows in front of you again. A tap with three fingers on the trackpad does the same.",
        "apps" to "Apps opens a new window with your apps.",
        "lock" to "Lock phone: the phone screen goes dark and the glasses continue to work. Hold Volume Down to unlock.",
        "exit" to "Exit space closes XR Space.",
    )

    /** The film pauses for this tour (#122), and plays again when it ends; its last step is Play. */
    val Film = tour(
        "film",
        "timeline" to "Drag to go to a different time in the film.",
        "strength" to "AI 3D strength: how deep the 3D looks.",
        "volume" to "The volume of the glasses.",
        "tracks" to "Subtitles and audio tracks. You can also load subtitles from a file.",
        "stop" to "Stop and exit ends the film. Back does the same.",
        "lock" to "Turn the phone screen off while the film plays. Hold Volume Down to unlock.",
        "play" to "Play and pause. The film is paused for this tour, and plays again when you tap Done.",
    )

    val Sbs = tour(
        "sbs",
        "video" to "The film to play. The button on the right changes it.",
        "format" to "How the film is made: side by side, top-bottom or 2D. AI 3D makes a 2D film into 3D.",
    )

    val Setup = tour(
        "setup",
        "wizard" to "The guided setup does all the steps again, one at a time.",
        "items" to "What XR Buddy needs. A red dot shows an item to fix: its button fixes it.",
    )

    val Settings = tour(
        "settings",
        "list" to "Each row opens a group of settings. The text on the right shows what is in it.",
        "tour" to "App tour: stop the tours that are left, or show all of them again.",
    )

    val Settings3D = tour(
        "settings_3d",
        "depth" to "How deep the 3D looks, for the 3D desktop and for AI 3D films.",
        "npu" to "AI 3D can use the NPU of the phone, with a runtime from Qualcomm that you supply.",
    )

    val SettingsCamera = tour("settings_camera", "smooth" to "Camera peek shows the room through the camera of the glasses. This makes its picture smoother.")

    val Diagnostics = tour("diagnostics", "report" to "Copies a report about this phone and the glasses. Add it to a problem report.")

    val SettingsDisplay = tour(
        "settings_display",
        "density" to "The size of text and controls on the glasses. A lower number shows more, a higher number shows larger.",
        "dim" to "Makes the phone screen dark while the trackpad shows, to save battery.",
    )

    val SettingsHud = tour("settings_hud", "controls" to "The look of the HUD mode on the glasses.")

    val SettingsSession = tour("settings_session", "card" to "What XR Buddy does when the glasses connect and when a session starts.")

    val SettingsSound = tour("settings_sound", "link" to "Sound through the display cable of the glasses, not their USB audio. Try it if the sound crackles.")

    val SettingsTrackpad = tour("settings_trackpad", "speeds" to "The speed of the pointer, of the scroll, and of an external mouse.")

    val SpaceSettings = tour("space_settings", "calibrate" to "Calibrate the motion sensor when the windows move by themselves.")

    val Advanced = tour("advanced", "card" to "Change these settings only to fix a problem, or when a problem report asks for it.")

    val all = listOf(
        Main, Trackpad, Space, Film, Sbs, Setup, Settings, Settings3D, SettingsCamera, Diagnostics,
        SettingsDisplay, SettingsHud, SettingsSession, SettingsSound, SettingsTrackpad, SpaceSettings, Advanced,
    )

    fun of(key: String): Tour? = all.firstOrNull { it.key == key }
}
