package dev.nargarnd.xrbuddy.ui

import dev.nargarnd.xrbuddy.glasses.GlassesState
import dev.nargarnd.xrbuddy.glasses.OneSBrightness
import dev.nargarnd.xrbuddy.texts.EnglishTexts
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class HeadTrackingReasonTest {
    @Before fun english() = EnglishTexts.install()

    @Test fun builtInTrackingHasNoReason() = assertNull(headTrackingReason("Beast", builtIn = true, appTracking = true))

    @Test fun appTrackingPointsToXrSpace() = assertEquals(
        "No built-in head tracking on Pro. For windows that stay in place, open XR Space.",
        headTrackingReason("Pro", builtIn = false, appTracking = true).toString(),
    )

    @Test fun noTrackingKeepsThePlainReason() =
        assertEquals("Not available on Pro", headTrackingReason("Pro", builtIn = false, appTracking = false).toString())

    @Test fun anUnknownModelIsASentenceOfItsOwn() {
        assertEquals("Not available on these glasses", notAvailableOn("").toString())
        assertEquals(
            "No built-in head tracking on these glasses. For windows that stay in place, open XR Space.",
            headTrackingReason("", builtIn = false, appTracking = true).toString(),
        )
    }
}

/** The built-in presets (#222): stored under their English names, shown in the user's language. */
class PresetNamesTest {
    @Test fun eachBuiltInPresetHasAName() = assertEquals(PresetStore.DEFAULTS.map { it.name }.toSet(), PresetStore.BUILT_IN.keys)

    /** The chips in Spanish: built-in names translated, the user's own as written. */
    private fun spanish(p: GlassesPreset) = if (p.own) p.name else mapOf("Work" to "Trabajo", "Movie" to "Cine")[p.name] ?: p.name
    private fun named(name: String, own: Boolean, volume: Int = -1) = PresetStore.DEFAULTS[0].copy(name = name, own = own, volume = volume)
    private fun titles(list: List<GlassesPreset>) = list.map(::spanish)

    @Test fun savingUnderTheShownNameReplacesTheBuiltInOne() {
        val there = PresetStore.shownAs(PresetStore.DEFAULTS, "Trabajo", ::spanish)!!
        assertEquals("Work", there.name)
        val list = with(PresetStore) { PresetStore.DEFAULTS.with(named(there.name, there.own, volume = 7)) }
        assertEquals(titles(PresetStore.DEFAULTS), titles(list))
        assertEquals(7, list[0].volume)
    }

    @Test fun anOwnPresetWithABuiltInsStoredNameIsAnother() {
        assertNull(PresetStore.shownAs(PresetStore.DEFAULTS, "Work", ::spanish))
        val list = with(PresetStore) { PresetStore.DEFAULTS.with(named("Work", own = true)) }
        assertEquals(PresetStore.DEFAULTS.size + 1, list.size)
        assertEquals(listOf("Trabajo", "Work"), listOf(titles(list).first(), titles(list).last()))
        assertEquals(list.size, list.map { it.id }.toSet().size)
    }

    @Test fun aListStoredBeforeKeepsItsPresets() {
        val old = """{"name":"Work","dof":1,"brightness":5,"film":0,"size":2}"""
        val preset = Json.decodeFromString<GlassesPreset>(old)
        assertEquals(false, preset.own)
        assertEquals(-1, preset.brightness1s)
        assertEquals(6, OneSBrightness.target(preset.brightness, preset.brightness1s))
    }

    @Test fun savedOneSBrightnessDistinguishesLevelsThatShareAnOldStep() {
        val high = GlassesPreset("High", -1, 8, -1, -1, brightness1s = 13)
        val saved = Json.decodeFromString<GlassesPreset>(Json.encodeToString(high))
        assertEquals(13, saved.brightness1s)
        val capped = GlassesState(brightness = 8, oneSBrightness = OneSBrightness(count = 10, level = 9))
        assertEquals(true, matches(saved, capped))
        assertEquals(false, matches(saved, capped.copy(oneSBrightness = OneSBrightness(count = 14, level = 9))))
        val state = GlassesState(brightness = 8, oneSBrightness = OneSBrightness(level = 13))
        assertEquals(true, matches(saved, state))
        assertEquals(false, matches(saved.copy(brightness1s = 10), state))
        assertEquals(false, matches(saved.copy(brightness1s = -1), state))
        assertEquals(true, matches(saved, GlassesState(brightness = 8)))
    }
}
