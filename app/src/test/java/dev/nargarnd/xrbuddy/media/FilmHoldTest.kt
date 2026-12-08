package dev.nargarnd.xrbuddy.media

import dev.nargarnd.xrbuddy.glasses.Canvas
import dev.nargarnd.xrbuddy.session.SessionManager.DisplayMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a film set aside, as kept in the preferences while it runs. */
class FilmHoldTest {

    @Test fun `a mode left for the film round-trips`() {
        val h = FilmHold(DisplayMode.Desktop3D, desktopSetting = false, revertTo = null)
        assertEquals(h, FilmHold.decode(h.encode()))
    }

    @Test fun `a held desktop setting and a canvas round-trip`() {
        val h = FilmHold(null, desktopSetting = true, revertTo = Canvas.Standard)
        assertEquals(h, FilmHold.decode(h.encode()))
    }

    @Test fun `nothing set aside is nothing to keep`() {
        val h = FilmHold(null, desktopSetting = false, revertTo = null)
        assertTrue(h.isEmpty)
        assertNull(FilmHold.decode(h.encode()))
    }

    @Test fun `nothing stored or a value this version can't read decodes to nothing`() {
        assertNull(FilmHold.decode(null))
        assertNull(FilmHold.decode("Desktop3D|true"))
        assertNull(FilmHold.decode("Holodeck|false|"))
        assertNull(FilmHold.decode("|maybe|Standard"))
        assertNull(FilmHold.decode("||Hyperwide"))
    }
}
