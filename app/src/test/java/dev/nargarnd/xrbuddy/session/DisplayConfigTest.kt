package dev.nargarnd.xrbuddy.session

import dev.nargarnd.xrbuddy.session.DisplayConfig.Journal
import dev.nargarnd.xrbuddy.session.DisplayConfig.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a session start keeps the display configuration a restart left in place (#14). */
class DisplayConfigTest {
    private val glasses = "local:4636794538446137348"
    private val prefs = Prefs()
    private val journal = Journal(displayId = 84, uniqueId = glasses, applied = prefs)

    private fun keeps(j: Journal? = journal, id: String? = glasses, p: Prefs = prefs, density: Int? = prefs.density) =
        DisplayConfig.keeps(j, id, p, density)

    @Test fun theSameGlassesWithTheSameSettingsKeepIt() = assertTrue(keeps())

    @Test fun otherGlassesRestoreFirst() = assertFalse(keeps(id = "local:1"))

    @Test fun changedSettingsApplyAgain() {
        assertFalse(keeps(p = prefs.copy(density = 280), density = 280))
        assertFalse(keeps(p = prefs.copy(ignoreOrientation = false)))
    }

    @Test fun aJournalFromBeforeAppliedWasRecordedNeverMatches() = assertFalse(keeps(j = journal.copy(applied = null)))

    @Test fun noJournalOrNoUniqueIdApplies() {
        assertFalse(keeps(j = null))
        assertFalse(keeps(id = null))
        assertFalse(keeps(j = journal.copy(uniqueId = null), id = null))
    }

    @Test fun aDensityAndroidDidNotKeepIsAppliedAgain() {
        // WindowManager kept it on One UI 7; elsewhere a re-plug could reset it to the physical density.
        assertFalse(keeps(density = 213))
        assertFalse(keeps(density = null))
    }

    @Test fun theUniqueIdIsReadFromADumpsysLine() {
        val line = """    mBaseDisplayInfo=DisplayInfo{"HDMI Screen", displayId 83, displayGroupId 0, FLAG_SECURE, real 1920 x 1200, """ +
            """largest app 1920 x 1200, uniqueId "local:4636794538446137348", app 1920 x 1200, density 240 (213.0 x 213.0) dpi}"""
        assertEquals(glasses, DisplayConfig.uniqueIdIn(line))
        // dumpsys's own complaint when grep stops reading early carries no id.
        assertNull(DisplayConfig.uniqueIdIn("Failed to write while dumping service display: Broken pipe"))
    }

    // The phone's own panels around a density command (MagicOS copies an external display's override).

    @Test fun panelIdsAreReadOnceEachInOrder() =
        assertEquals(listOf(0, 1), DisplayConfig.panelIds("displayId 0\ndisplayId 0\r\ndisplayId 1\n"))

    @Test fun noPanelIdsFromAnEmptyOrFailedRead() {
        assertEquals(emptyList<Int>(), DisplayConfig.panelIds(""))
        assertEquals(emptyList<Int>(), DisplayConfig.panelIds("Error: shell not ready"))
    }

    @Test fun panelsAreReadWithAndWithoutAnOverride() = assertEquals(
        mapOf(0 to null, 1 to 240),
        DisplayConfig.panelDensities("display 0\nPhysical density: 480\ndisplay 1\nPhysical density: 480\nOverride density: 240\n"),
    )

    @Test fun aPanelThatCannotBeReadIsLeftOut() = assertEquals(
        mapOf(1 to null),
        DisplayConfig.panelDensities("display 0\nError: the display id is invalid\ndisplay 1\nPhysical density: 480"),
    )

    @Test fun noPanelsWhenTheDumpHasNone() {
        assertEquals(emptyMap<Int, Int?>(), DisplayConfig.panelDensities(""))
        assertEquals(emptyMap<Int, Int?>(), DisplayConfig.panelDensities("Physical density: 480\nOverride density: 240"))
    }

    @Test fun windowsLineEndingsAreRead() =
        assertEquals(mapOf(1 to 240), DisplayConfig.panelDensities("display 1\r\nPhysical density: 480\r\nOverride density: 240\r\n"))

    @Test fun aPanelThatTookTheGlassesDensityIsReset() =
        assertEquals(mapOf(1 to null), DisplayConfig.strays(mapOf(0 to null, 1 to null), mapOf(0 to null, 1 to 240), target = 4))

    @Test fun aPanelsOwnOverrideIsPutBack() =
        assertEquals(mapOf(1 to 420), DisplayConfig.strays(mapOf(1 to 420), mapOf(1 to 240), target = 4))

    @Test fun unchangedPanelsAreLeftAlone() =
        assertEquals(emptyMap<Int, Int?>(), DisplayConfig.strays(mapOf(0 to null, 1 to 420), mapOf(0 to null, 1 to 420), target = 4))

    @Test fun theTargetIsNeverPutBack() =
        assertEquals(emptyMap<Int, Int?>(), DisplayConfig.strays(mapOf(0 to null), mapOf(0 to 240), target = 0))

    @Test fun aPanelMissingFromOneReadingIsLeftAlone() {
        assertEquals(emptyMap<Int, Int?>(), DisplayConfig.strays(mapOf(0 to null, 1 to null), mapOf(0 to null), target = 4))
        assertEquals(emptyMap<Int, Int?>(), DisplayConfig.strays(mapOf(0 to null), mapOf(0 to null, 1 to 240), target = 4))
    }
}
