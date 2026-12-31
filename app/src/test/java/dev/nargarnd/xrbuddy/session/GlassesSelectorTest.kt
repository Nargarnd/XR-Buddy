package dev.nargarnd.xrbuddy.session

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassesSelectorTest {
    /**
     * The app reads the glasses only through [GlassesSelector]. A member of
     * [dev.nargarnd.xrbuddy.glasses.XrGlasses] with a default that the selector doesn't override gives
     * that default for every pair of glasses (#195: the IMU axes read "not known" on the Beast).
     * Read from the sources: the compiled selector has a bridge for each default member, so
     * reflection can't tell.
     */
    @Test
    fun selectorOverridesEveryMember() {
        val api = File("../glasses-sdk/src/main/java/dev/nargarnd/xrbuddy/glasses/XrGlasses.kt").readText()
            .substringAfter("interface XrGlasses {").substringBefore("companion object")
        val members = Regex("""^ {4}(?:val|var|fun) (\w+)""", RegexOption.MULTILINE).findAll(api).map { it.groupValues[1] }.toSet()
        assertTrue("no members read from XrGlasses.kt", members.size > 20)
        val selector = File("src/main/java/dev/nargarnd/xrbuddy/session/GlassesSelector.kt").readText()
        val overridden = Regex("""override (?:val|var|fun) (\w+)""").findAll(selector).map { it.groupValues[1] }.toSet()
        val missing = members - overridden
        assertTrue("GlassesSelector does not override: $missing", missing.isEmpty())
    }

    private fun display(product: String, id: Int = 2) =
        GlassesDisplayMonitor.Info(id, "HDMI Screen", product, 1920, 1080, 60f, null, product.ifEmpty { "id$id" }, KnownGlasses.match(product))

    /** XREAL One glasses on USB (#210) don't take the app from VITURE glasses or from another display. */
    @Test
    fun xrealOnUsbIsInUseWithItsOwnDisplay() {
        fun xreal(d: GlassesDisplayMonitor.Info?, viture: Boolean = false, simulated: Boolean = false) = GlassesSelector.isXreal(d, viture, simulated)
        assertTrue(xreal(null))
        assertTrue(xreal(display("XREAL One Pro")))
        assertTrue(xreal(display("")))
        assertFalse(xreal(display("VITURE Beast")))
        assertFalse(xreal(display("Rokid Max")))
        assertFalse(xreal(display("XREAL One"), viture = true))
        assertTrue(xreal(display("VITURE Beast"), viture = true, simulated = true))
    }

    @Test
    fun theGlassesDisplayAmongOthers() {
        val monitor = display("DELL U2720Q", 1)
        val unnamed = display("", 2)
        val one = display("XREAL One", 3)
        val beast = display("VITURE Beast", 4)
        fun chosen(vararg d: GlassesDisplayMonitor.Info, usb: String?, accepted: Set<String> = emptySet(), rejected: Set<String> = emptySet()) =
            GlassesDisplayMonitor.choose(d.toList(), usb, accepted, rejected)
        // As before XREAL glasses were controlled.
        assertEquals(beast, chosen(monitor, beast, usb = null))
        assertEquals(unnamed, chosen(unnamed, one, usb = KnownGlasses.VITURE))
        assertEquals(one, chosen(monitor, one, usb = null))
        assertNull(chosen(monitor, usb = null))
        assertEquals(monitor, chosen(monitor, usb = null, accepted = setOf(monitor.key)))
        // XREAL One glasses on USB: their display by its name, then one nobody ruled out.
        assertEquals(one, chosen(monitor, one, usb = KnownGlasses.XREAL))
        assertEquals(unnamed, chosen(monitor, unnamed, usb = KnownGlasses.XREAL, rejected = setOf(monitor.key)))
        assertNull(chosen(monitor, usb = KnownGlasses.XREAL, rejected = setOf(monitor.key)))
    }
}
