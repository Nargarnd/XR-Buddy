package dev.nargarnd.xrbuddy.ui

import dev.nargarnd.xrbuddy.texts.EnglishTexts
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
}
