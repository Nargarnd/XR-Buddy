package dev.nargarnd.xrbuddy.ui

/** The main screen's pages. Settings and its subsections are listed in [SETTINGS_SECTIONS]. */
internal enum class Screen {
    Home, Sbs, Setup, Wizard, Settings,
    Settings3D, SettingsCamera, Diagnostics, SettingsDisplay, SettingsHud, SettingsSession, SettingsSound, SettingsTrackpad,
    SpaceSettings, SpaceCalibrate, Advanced,
}

/** A row of Settings: the subsection it opens, its title, and what is inside (shown on its right). */
internal data class SettingsSection(val screen: Screen, val title: String, val inside: String)

/**
 * Settings' rows: A to Z, then Advanced at the end (#120). The hints are short, to fit at the
 * default font size in the phone layout; a longer one ends with "…"
 * ([dev.nargarnd.xrbuddy.ui.theme.ChevronRow]).
 */
internal val SETTINGS_SECTIONS = listOf(
    SettingsSection(Screen.Settings3D, "3D", "Depth, NPU"),
    SettingsSection(Screen.SettingsCamera, "Camera", "Smoother camera"),
    SettingsSection(Screen.Diagnostics, "Diagnostics & logs", "Log, tools"),
    SettingsSection(Screen.SettingsDisplay, "Display", "120 Hz, density, cursor"),
    SettingsSection(Screen.SettingsHud, "HUD", "Colour, fill, glow, strokes"),
    SettingsSection(Screen.SettingsSession, "Session", "Start, trackpad, 3DoF, app"),
    SettingsSection(Screen.SettingsSound, "Sound", "Display link audio"),
    SettingsSection(Screen.SettingsTrackpad, "Trackpad", "Pointer, scroll, mouse"),
    SettingsSection(Screen.SpaceSettings, "XR Space", "Calibrate, text size"),
    SettingsSection(Screen.Advanced, "Advanced", "USB, SDK log, picture"),
)

/** Where Back goes from [screen]: a subsection returns to Settings, the calibration to XR Space, the rest to Home. */
internal fun parentOf(screen: Screen): Screen = when {
    screen == Screen.SpaceCalibrate -> Screen.SpaceSettings
    SETTINGS_SECTIONS.any { it.screen == screen } -> Screen.Settings
    else -> Screen.Home
}
