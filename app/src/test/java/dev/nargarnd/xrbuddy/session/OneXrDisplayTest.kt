package dev.nargarnd.xrbuddy.session

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OneXrDisplayTest {
    private val hdmi = GlassesDisplayMonitor.Info(2, "HDMI", "", 1920, 1200, 60f, null, "HDMI", null, 1)

    @Test fun manualSelectionOnlyForAnUnidentifiedDisplay() {
        assertTrue(hdmi.canTry1s)
        assertFalse(hdmi.xreal1s)
        assertTrue(hdmi.copy(productName = "XREAL").canTry1s)
        assertTrue(hdmi.copy(name = "XREAL 1S").xreal1s)
        assertFalse(hdmi.copy(name = "XREAL 1S").canTry1s)
        for (product in listOf("XREAL One", "XREAL Air", "XREAL One Pro", "VITURE Beast", "Rokid")) {
            assertFalse(hdmi.copy(productName = product).canTry1s)
            assertFalse(hdmi.copy(name = product).canTry1s)
        }
    }

    @Test fun selectionLastsOnlyForThisPlug() {
        assertTrue(hdmi.samePlugAs(hdmi.copy(refreshRate = 120f)))
        assertFalse(hdmi.samePlugAs(null))
        assertFalse(hdmi.samePlugAs(hdmi.copy(plug = 2)))
        assertFalse(hdmi.samePlugAs(hdmi.copy(displayId = 3)))
        assertFalse(hdmi.samePlugAs(hdmi.copy(productName = "different display")))
    }

    @Test fun aKnownDifferentModelCannotInheritThe1sDriverThroughAnAlias() {
        for (other in listOf("XREAL Air", "XREAL One", "XREAL One Pro", "Rokid", "VITURE Beast")) {
            val pair = listOf(hdmi.copy(productName = other, name = "XREAL 1S"),
                hdmi.copy(productName = "XREAL 1S", name = other))
            for (display in pair) {
                assertFalse(display.xreal1s)
                assertFalse(display.canTry1s)
            }
        }
        assertTrue(hdmi.copy(productName = "XREAL", name = "XREAL 1S").xreal1s)
        assertTrue(hdmi.copy(productName = "XREAL 1S", name = "XREAL One S").xreal1s)
    }

    @Test fun identical1sModelNamesDoNotMakeAReplacementTheSameConnection() {
        val initial = hdmi.copy(productName = "XREAL 1S", uniqueId = "local:2")
        assertTrue(initial.samePlugAs(initial.copy(refreshRate = 120f, height = 1080)))
        assertFalse(initial.samePlugAs(initial.copy(plug = initial.plug + 1)))
        assertFalse(initial.samePlugAs(initial.copy(uniqueId = "local:3")))
    }
}
