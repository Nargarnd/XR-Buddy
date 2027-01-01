package dev.nargarnd.xrbuddy.space

import dev.nargarnd.xrbuddy.session.GlassesDisplayMonitor.Info
import dev.nargarnd.xrbuddy.session.KnownGlasses
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpaceRulesTest {
    private val one = Info(
        displayId = 4, name = "HDMI", productName = "XREAL 1S", width = 1920, height = 1200,
        refreshRate = 60f, uniqueId = "local:4", key = "XREAL 1S", model = KnownGlasses.match("XREAL 1S"), plug = 2,
    )

    @Test fun keepsSpaceAcrossAnInternalRestartOnTheSame1s() {
        assertFalse(SpaceRules.closesOnStop(false, false, one, one))
        assertFalse(SpaceRules.closesOnStop(false, false, one, one.copy(refreshRate = 120f, height = 1080)))
        // Even without the hidden Display.uniqueId, a continuous attachment has id, key and plug.
        val noId = one.copy(uniqueId = null)
        assertFalse(SpaceRules.closesOnStop(false, false, noId, noId))
    }

    @Test fun stopsOnExitUnplugReplacementOrWideOutput() {
        assertTrue(SpaceRules.closesOnStop(true, false, one, one))
        assertTrue(SpaceRules.closesOnStop(false, false, one, null))
        for (changed in listOf(
            one.copy(displayId = 5), one.copy(plug = 3), one.copy(uniqueId = "local:5"),
            one.copy(key = "other"), one.copy(productName = "XREAL One"), one.copy(name = "replacement"),
            one.copy(width = 3840), one.copy(width = 2560), one.copy(width = 0), one.copy(height = 0),
        )) {
            assertTrue(changed.toString(), SpaceRules.closesOnStop(false, false, one, changed))
        }
        // A USB control interface appearing on another pair cannot keep the old 1S space alive.
        assertTrue(SpaceRules.closesOnStop(false, true, one, null))
    }

    @Test fun otherGlassesStillFollowTheirUsbLink() {
        assertTrue(SpaceRules.closesOnStop(true, true))
        assertTrue(SpaceRules.closesOnStop(false, false))
        assertFalse(SpaceRules.closesOnStop(false, true))
        assertTrue(SpaceRules.closesOnStop(false, false, opened1s = null, restart1s = one))
    }
}
