package dev.nargarnd.xrbuddy.ui

import dev.nargarnd.xrbuddy.moonlight.MoonlightScreens
import dev.nargarnd.xrbuddy.texts.EnglishTexts
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** The main screen's "On the glasses" line and its button (#145), by their English texts. */
class OnGlassesTest {
    @Before fun english() = EnglishTexts.install()

    private val stream = MoonlightScreens.Stream(pc = "Desk PC", app = "Desktop")
    private fun shown(film: FilmNow?, windows: Int?, stream: MoonlightScreens.Stream?) = onGlasses(film, windows, stream).let { it.line.toString() to it.button.toString() }

    @Test fun `a film comes first, also inside XR Space or during a stream`() {
        assertEquals("a film, paused" to "Open film remote", shown(FilmNow.Paused, 2, stream))
        assertEquals("a film, playing", shown(FilmNow.Playing, null, null).first)
        assertEquals("a film, starting", shown(FilmNow.Starting, null, null).first)
    }

    @Test fun `XR Space counts its windows`() {
        assertEquals("XR Space · no windows" to "Open XR Space remote", shown(null, 0, null))
        assertEquals("XR Space · 1 window", shown(null, 1, stream).first)
        assertEquals("XR Space · 3 windows", shown(null, 3, null).first)
    }

    @Test fun `a stream names its PC, else its app`() {
        assertEquals("Moonlight · Desk PC" to "Open trackpad", shown(null, null, stream))
        assertEquals("Moonlight · Desktop", shown(null, null, MoonlightScreens.Stream("", "Desktop")).first)
        assertEquals("Moonlight · stream", shown(null, null, MoonlightScreens.Stream("", "")).first)
    }

    @Test fun `else Glasses Home`() = assertEquals("Glasses Home" to "Open trackpad", shown(null, null, null))
}
