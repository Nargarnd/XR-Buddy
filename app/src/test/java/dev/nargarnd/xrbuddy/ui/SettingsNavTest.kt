package dev.nargarnd.xrbuddy.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsNavTest {
    private val titles = SETTINGS_SECTIONS.map { it.title }

    @Test fun `Settings lists its subsections A to Z, then Advanced at the end`() {
        assertEquals(
            listOf("3D", "App tour", "Camera", "Diagnostics & logs", "Display", "HUD", "Session", "Sound", "Trackpad", "XR Space", "Advanced"),
            titles,
        )
        val az = titles.dropLast(1)
        assertEquals(az.sortedBy { it.lowercase() }, az)
    }

    @Test fun `each row opens its own subsection and says what is inside`() {
        assertEquals(SETTINGS_SECTIONS.size, SETTINGS_SECTIONS.map { it.screen }.toSet().size)
        assertTrue(SETTINGS_SECTIONS.all { it.inside.isNotBlank() })
    }

    @Test fun `Setup and permissions is not in Settings`() =
        assertFalse(SETTINGS_SECTIONS.any { it.screen == Screen.Setup })

    @Test fun `Back from a subsection goes to Settings, and from Settings to the main screen`() {
        SETTINGS_SECTIONS.forEach { assertEquals(it.title, Screen.Settings, parentOf(it.screen)) }
        assertEquals(Screen.Home, parentOf(Screen.Settings))
    }

    @Test fun `Back from the calibration goes to XR Space`() =
        assertEquals(Screen.SpaceSettings, parentOf(Screen.SpaceCalibrate))

    @Test fun `Back from the head tracking check goes to Diagnostics`() =
        assertEquals(Screen.Diagnostics, parentOf(Screen.HeadCheck))

    @Test fun `Back from the screen protection goes to Display`() =
        assertEquals(Screen.SettingsDisplay, parentOf(Screen.SettingsProtection))

    @Test fun `the main screen's other pages go back to it`() {
        listOf(Screen.Sbs, Screen.Setup).forEach { assertEquals(Screen.Home, parentOf(it)) }
    }

    @Test fun `every page is Home, a row of Settings, or one of the pages Back knows`() {
        val known = SETTINGS_SECTIONS.map { it.screen }.toSet() +
            setOf(Screen.Home, Screen.Sbs, Screen.Setup, Screen.Wizard, Screen.Settings, Screen.SpaceCalibrate, Screen.HeadCheck, Screen.SettingsProtection)
        assertEquals(Screen.entries.toSet(), known)
    }
}

class ScreenTourTest {
    @Test fun `a page has a tour, except the lists of steps and the pages that explain themselves`() {
        val none = setOf(
            Screen.Wizard, Screen.SpaceCalibrate, Screen.SettingsTour, Screen.HeadCheck, Screen.SettingsProtection,
            Screen.Settings3D, Screen.SettingsCamera, Screen.SettingsHud, Screen.SettingsSession, Screen.SettingsTrackpad,
        )
        Screen.entries.forEach { s -> assertEquals(s.name, s !in none, tourOf(s) != null) }
    }

    @Test fun `each page has its own tour`() {
        val tours = Screen.entries.mapNotNull { tourOf(it) }
        assertEquals(tours.size, tours.toSet().size)
    }

    @Test fun `diag tour show opens a page by its tour's key, never the guided setup`() {
        Screen.entries.forEach { s -> tourOf(s)?.let { assertEquals(s, screenOf(it.key)) } }
        assertEquals(null, screenOf(Screen.Wizard.name))
        assertEquals(null, screenOf("trackpad"))
    }
}
