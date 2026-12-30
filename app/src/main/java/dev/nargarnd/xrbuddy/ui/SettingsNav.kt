package dev.nargarnd.xrbuddy.ui

import dev.nargarnd.xrbuddy.tour.Tour
import dev.nargarnd.xrbuddy.tour.Tours

/** The main screen's pages. Settings and its subsections are listed in [SETTINGS_SECTIONS]. */
internal enum class Screen {
    Home, Sbs, Setup, Wizard, Settings,
    Settings3D, SettingsCamera, Diagnostics, SettingsDisplay, SettingsHud, SettingsSession, SettingsSound, SettingsTrackpad,
    SpaceSettings, SpaceCalibrate, Advanced, SettingsTour, HeadCheck, SettingsProtection,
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
    SettingsSection(Screen.SettingsTour, "App tour", "Skip, reset"),
    SettingsSection(Screen.SettingsCamera, "Camera", "Smoother camera"),
    SettingsSection(Screen.Diagnostics, "Diagnostics & logs", "Log, tools"),
    SettingsSection(Screen.SettingsDisplay, "Display", "120 Hz, density, cursor"),
    SettingsSection(Screen.SettingsHud, "HUD", "Colour, fill, glow, strokes"),
    SettingsSection(Screen.SettingsSession, "Session", "Start, trackpad, head tracking, app"),
    SettingsSection(Screen.SettingsSound, "Sound", "Display link audio"),
    SettingsSection(Screen.SettingsTrackpad, "Trackpad", "Pointer, scroll, mouse"),
    SettingsSection(Screen.SpaceSettings, "XR Space", "Calibrate, text size"),
    SettingsSection(Screen.Advanced, "Advanced", "USB, SDK log, picture"),
)

/**
 * The tour of [screen] (#122). The guided setup, the calibration and the head tracking check (each a
 * list of steps already) and Settings › App tour have none, nor do the Settings subsections whose labels and captions say
 * all there is to say (3D, Camera, HUD, Screen protection, Session, Trackpad).
 */
internal fun tourOf(screen: Screen): Tour? = when (screen) {
    Screen.Home -> Tours.Main
    Screen.Sbs -> Tours.Sbs
    Screen.Setup -> Tours.Setup
    Screen.Settings -> Tours.Settings
    Screen.Diagnostics -> Tours.Diagnostics
    Screen.SettingsDisplay -> Tours.SettingsDisplay
    Screen.SettingsSound -> Tours.SettingsSound
    Screen.SpaceSettings -> Tours.SpaceSettings
    Screen.Advanced -> Tours.Advanced
    Screen.Wizard, Screen.SpaceCalibrate, Screen.SettingsTour, Screen.HeadCheck, Screen.SettingsProtection -> null
    Screen.Settings3D, Screen.SettingsCamera, Screen.SettingsHud, Screen.SettingsSession, Screen.SettingsTrackpad -> null
}

/** Where Back goes from [screen]: a subsection returns to Settings, the calibration to XR Space, the head tracking check to Diagnostics, the screen protection to Display, the rest to Home. */
internal fun parentOf(screen: Screen): Screen = when {
    screen == Screen.SpaceCalibrate -> Screen.SpaceSettings
    screen == Screen.HeadCheck -> Screen.Diagnostics
    screen == Screen.SettingsProtection -> Screen.SettingsDisplay
    SETTINGS_SECTIONS.any { it.screen == screen } -> Screen.Settings
    else -> Screen.Home
}
