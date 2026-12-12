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

    // Up to Android 15, wm density -d N answers for display 0 (#34): the override is read from dumpsys window.

    @Test fun wmReadsTheDisplayFromAndroid16() {
        assertFalse(DisplayConfig.wmReadsTheDisplay(35))
        assertTrue(DisplayConfig.wmReadsTheDisplay(36))
        assertTrue(DisplayConfig.wmReadsTheDisplay(37))
    }

    @Test fun android15LineWithAnOverride() = assertEquals(
        213 to 260,
        DisplayConfig.windowDensities("  Display: mDisplayId=132 (organized)\n    init=1920x1200 213dpi mMinSizeOfResizeableTaskDp=220 base=1920x1200 260dpi cur=1920x1200 app=1920x1200 rng=1200x1200-1920x1920"),
    )

    @Test fun android15LineWithoutAnOverride() = assertEquals(
        213 to null,
        DisplayConfig.windowDensities("  Display: mDisplayId=132 (organized)\r\n    init=1920x1200 213dpi mMinSizeOfResizeableTaskDp=220 cur=1920x1200 app=1920x1200 rng=1200x1200-1920x1920\r\n"),
    )

    @Test fun android12LineWithTheBaseRightAfterInit() =
        assertEquals(320 to 240, DisplayConfig.windowDensities("    init=1080x2400 320dpi base=1080x2400 240dpi cur=1080x2400"))

    @Test fun noDensitiesInSomethingElse() {
        assertNull(DisplayConfig.windowDensities(""))
        assertNull(DisplayConfig.windowDensities("Can't find display 99"))
        // A base= without an init= on its line is not a display line.
        assertNull(DisplayConfig.windowDensities("    base=1920x1200 260dpi"))
    }

    // Two panels of a foldable, as `grep -A2` gives them (a `--` between the groups); the inner one
    // took an override.
    @Test fun android15PanelsAreReadEachFromItsOwnLine() = assertEquals(
        mapOf(0 to null, 1 to 240),
        DisplayConfig.windowOverrides(
            "  Display: mDisplayId=0 (organized)\r\n" +
                "    init=1080x2400 480dpi mMinSizeOfResizeableTaskDp=220 cur=1080x2400 app=1080x2400 rng=1080x1080-2400x2400\r\n" +
                "    deferred=false mLayoutNeeded=false\r\n" +
                "--\r\n" +
                "  Display: mDisplayId=1 (organized)\r\n" +
                "    init=2156x2344 480dpi mMinSizeOfResizeableTaskDp=220 base=2156x2344 240dpi cur=2156x2344 app=2156x2344 rng=2156x2156-2344x2344\r\n"
        )
    )

    // As a Galaxy Tab S8 (Android 15) gave it for display 0 and a simulated display 139 with an override of 200.
    @Test fun android15DisplaysReadAsTheTabletGaveThem() = assertEquals(
        mapOf(139 to 200, 0 to null),
        DisplayConfig.windowOverrides(
            "  Display: mDisplayId=139 (organized)\n" +
                "    init=1280x720 160dpi mMinSizeOfResizeableTaskDp=220 base=1280x720 200dpi cur=1280x720 app=1280x720 rng=720x720-1280x1280\n" +
                "    deferred=false mLayoutNeeded=false\n" +
                "--\n" +
                "  Display: mDisplayId=0 (organized)\n" +
                "    init=1600x2560 340dpi mMinSizeOfResizeableTaskDp=220 cur=2560x1600 app=2560x1600 rng=1600x1600-2560x2560\n" +
                "    deferred=false mLayoutNeeded=false\n"
        )
    )

    @Test fun android15PanelWithoutItsDensityLineIsLeftOut() {
        assertEquals(mapOf(1 to 240), DisplayConfig.windowOverrides(
            "  Display: mDisplayId=0 (organized)\n--\n  Display: mDisplayId=1 (organized)\n    init=2156x2344 480dpi base=2156x2344 240dpi\n"
        ))
        assertEquals(emptyMap<Int, Int?>(), DisplayConfig.windowOverrides(""))
    }
}
