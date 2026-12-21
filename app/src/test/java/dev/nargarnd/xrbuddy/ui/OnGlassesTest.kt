package dev.nargarnd.xrbuddy.ui

import dev.nargarnd.xrbuddy.moonlight.MoonlightScreens
import org.junit.Assert.assertEquals
import org.junit.Test

/** The main screen's "On the glasses" line and its button (#145). */
class OnGlassesTest {
    private val stream = MoonlightScreens.Stream(pc = "Desk PC", app = "Desktop")

    @Test fun `a film comes first, also inside XR Space or during a stream`() =
        assertEquals(OnGlasses("a film, paused", "Open film remote"), onGlasses("paused", 2, stream))

    @Test fun `XR Space counts its windows`() {
        assertEquals(OnGlasses("XR Space · no windows", "Open XR Space remote"), onGlasses(null, 0, null))
        assertEquals("XR Space · 1 window", onGlasses(null, 1, stream).line)
        assertEquals("XR Space · 3 windows", onGlasses(null, 3, null).line)
    }

    @Test fun `a stream names its PC, else its app`() {
        assertEquals(OnGlasses("Moonlight · Desk PC", "Open trackpad"), onGlasses(null, null, stream))
        assertEquals("Moonlight · Desktop", onGlasses(null, null, MoonlightScreens.Stream("", "Desktop")).line)
    }

    @Test fun `else Glasses Home`() = assertEquals(OnGlasses("Glasses Home", "Open trackpad"), onGlasses(null, null, null))
}
