package dev.nargarnd.xrbuddy.glasses

import org.junit.Assert.assertEquals
import org.junit.Test
import java.lang.reflect.Proxy

/** Reading the glasses' values without losing what they report meanwhile, or waiting for glasses that don't answer (#253). */
class GlassesReadingTest {
    private val answers = mutableMapOf<String, Any>(
        "nativeGetMode" to Viture.MODE_NATIVE, "getBrightness" to 5, "getVolume" to 3, "getFilm" to 0f, "nativeGetDof" to 2,
        "nativeGetDisplaySize" to 4, "nativeGetDisplayDistance" to 6, "nativeGetSideMode" to 0, "getWearStatus" to 1,
    )
    private val asked = mutableListOf<String>()
    private val link = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(VitureLink::class.java)) { _, m, _ ->
        asked += m.name
        answers[m.name] ?: error("not expected: ${m.name}")
    } as VitureLink

    private fun read(stopAtSilence: Boolean = true, native: Boolean = true, last: Set<GlassesValue> = emptySet()) =
        GlassesReading.of(link, native, stopAtSilence, last) { asked += "displayMode"; answers["displayMode"] as Int? ?: 0x31 }

    @Test fun `every value goes in the state`() {
        val s = read().into(GlassesState(), emptySet())
        assertEquals(
            GlassesState(nativeMode = Viture.MODE_NATIVE, brightness = 5, volume = 3, film = 0, dof = 2, displaySize = 4,
                displayDistance = 6, sideMode = 0, wearStatus = 1, displayMode = 0x31), s,
        )
    }

    @Test fun `what the glasses reported during the read stays`() {
        val r = read()
        // The button and the wear sensor, after their values were read.
        val s = r.into(GlassesState(brightness = 6, wearStatus = 0, volume = 1), setOf(Viture.CB_BRIGHTNESS, Viture.CB_WEAR_STATUS))
        assertEquals(6, s.brightness)
        assertEquals(0, s.wearStatus)
        assertEquals("not reported: as read", 3, s.volume)
    }

    @Test fun `the first request with no reply is the last, and the values stay as they were`() {
        answers["getVolume"] = Viture.ERROR_NO_DATA
        val r = read()
        assertEquals(listOf("nativeGetMode", "getBrightness", "getVolume"), asked)
        assertEquals(setOf(GlassesValue.Volume), r.silent)
        val s = r.into(GlassesState(volume = 2, dof = 1, displayMode = 0x33), emptySet())
        assertEquals(GlassesState(nativeMode = Viture.MODE_NATIVE, brightness = 5, volume = 2, dof = 1, displayMode = 0x33), s)
    }

    @Test fun `a request these glasses never answer comes last and stops nothing`() {
        answers["getFilm"] = Viture.ERROR_NO_DATA.toFloat()
        val r = read(last = setOf(GlassesValue.Film))
        assertEquals("getFilm", asked.last())
        val s = r.into(GlassesState(), emptySet())
        assertEquals(-1, s.film)
        assertEquals(1, s.wearStatus)
        assertEquals(0x31, s.displayMode)
    }

    @Test fun `with no word of the native mode, only glasses without one are asked for the other display mode`() {
        answers["nativeGetMode"] = Viture.ERROR_NO_DATA
        answers["getDisplayModeSafe"] = 0x32
        assertEquals(null, read(stopAtSilence = false)[GlassesValue.DisplayMode])
        assertEquals(0x32, read(stopAtSilence = false, native = false)[GlassesValue.DisplayMode])
    }

    @Test fun `for a preset a value that was not read is unknown, not the old one`() {
        answers["getBrightness"] = Viture.ERROR_NO_DATA
        val s = read().into(GlassesState(brightness = 5, volume = 3), setOf(Viture.CB_VOLUME), unread = Viture.ERROR_NO_DATA)
        assertEquals(Viture.ERROR_NO_DATA, s.brightness)
        assertEquals("reported", 3, s.volume)
    }

    @Test fun `outside native mode the native values are unknown`() {
        answers["nativeGetMode"] = Viture.MODE_NATIVE + 1
        answers["getDisplayModeSafe"] = 0x32
        val s = read().into(GlassesState(dof = 2, displaySize = 4), emptySet())
        assertEquals(-1, s.dof)
        assertEquals(-1, s.displaySize)
        assertEquals(0x32, s.displayMode)
    }
}
