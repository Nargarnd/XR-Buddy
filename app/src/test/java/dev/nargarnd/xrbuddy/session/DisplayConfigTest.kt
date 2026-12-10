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
}
