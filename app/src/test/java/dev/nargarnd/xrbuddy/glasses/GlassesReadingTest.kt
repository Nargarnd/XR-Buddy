package dev.nargarnd.xrbuddy.glasses

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    private fun read(stopAtSilence: Boolean = true) =
        GlassesReading.of(link, stopAtSilence) { asked += "displayMode"; answers["displayMode"] as Int? ?: 0x31 }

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
        assertEquals(1, r.silent)
        val s = r.into(GlassesState(volume = 2, dof = 1, displayMode = 0x33), emptySet())
        assertEquals(GlassesState(nativeMode = Viture.MODE_NATIVE, brightness = 5, volume = 2, dof = 1, displayMode = 0x33), s)
    }

    @Test fun `glasses that never answer one request give all the others`() {
        answers["getFilm"] = Viture.ERROR_NO_DATA.toFloat()
        val r = read(stopAtSilence = false)
        assertTrue(r.answeredAfterSilence)
        val s = r.into(GlassesState(), emptySet())
        assertEquals(-1, s.film)
        assertEquals(1, s.wearStatus)
        assertEquals(0x31, s.displayMode)
    }

    @Test fun `glasses that answer nothing are not taken for ones that skip a request`() {
        for (k in answers.keys.toList()) answers[k] = if (k == "getFilm") Viture.ERROR_NO_DATA.toFloat() else Viture.ERROR_NO_DATA
        answers["displayMode"] = Viture.ERROR_NO_DATA
        assertFalse(read(stopAtSilence = false).answeredAfterSilence)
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
