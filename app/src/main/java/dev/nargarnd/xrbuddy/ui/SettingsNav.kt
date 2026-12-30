package dev.nargarnd.xrbuddy.ui

import androidx.annotation.StringRes
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.tour.Tour
import dev.nargarnd.xrbuddy.tour.Tours
import java.text.Collator
import java.util.Locale

/** The main screen's pages. Settings and its subsections are listed in [SETTINGS_SECTIONS]. */
internal enum class Screen {
    Home, Sbs, Setup, Wizard, Settings,
    Settings3D, SettingsCamera, Diagnostics, SettingsDisplay, SettingsHud, SettingsSession, SettingsSound, SettingsTrackpad,
    SpaceSettings, SpaceCalibrate, Advanced, SettingsTour, HeadCheck, SettingsProtection,
}

/** A row of Settings: the subsection it opens, its title, and what is inside (shown on its right). */
internal data class SettingsSection(val screen: Screen, @param:StringRes val title: Int, @param:StringRes val inside: Int)

/**
 * Settings' rows. The screen shows them A to Z by their titles in the user's language, then Advanced
 * at the end ([inOrder], #120). The hints are short, to fit at the
 * default font size in the phone layout; a longer one ends with "…"
 * ([dev.nargarnd.xrbuddy.ui.theme.ChevronRow]).
 */
internal val SETTINGS_SECTIONS = listOf(
    SettingsSection(Screen.Settings3D, R.string.settings_3d_title, R.string.settings_3d_inside),
    SettingsSection(Screen.SettingsTour, R.string.settings_tour_title, R.string.settings_tour_inside),
    SettingsSection(Screen.SettingsCamera, R.string.settings_camera_title, R.string.settings_camera_inside),
    SettingsSection(Screen.Diagnostics, R.string.common_diagnostics, R.string.settings_diagnostics_inside),
    SettingsSection(Screen.SettingsDisplay, R.string.settings_display_title, R.string.settings_display_inside),
    SettingsSection(Screen.SettingsHud, R.string.settings_hud_title, R.string.settings_hud_inside),
    SettingsSection(Screen.SettingsSession, R.string.settings_session_title, R.string.settings_session_inside),
    SettingsSection(Screen.SettingsSound, R.string.settings_sound_title, R.string.settings_sound_inside),
    SettingsSection(Screen.SettingsTrackpad, R.string.settings_trackpad_title, R.string.settings_trackpad_inside),
    SettingsSection(Screen.SpaceSettings, R.string.common_xr_space, R.string.settings_space_inside),
    SettingsSection(Screen.Advanced, R.string.common_advanced, R.string.settings_advanced_inside),
)

/**
 * [rows] by their [title] as the user's language sorts it, with the one that is [last] at the end.
 * [language]: for its rules (é beside e, ñ after n).
 */
internal fun <T> inOrder(rows: List<T>, language: Locale, last: (T) -> Boolean, title: (T) -> String): List<T> {
    val by = Collator.getInstance(language)
    return rows.filterNot(last).sortedWith { a, b -> by.compare(title(a), title(b)) } + rows.filter(last)
}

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
