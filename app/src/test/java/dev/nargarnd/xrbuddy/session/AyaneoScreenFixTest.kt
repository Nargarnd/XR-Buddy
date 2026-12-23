package dev.nargarnd.xrbuddy.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AyaneoScreenFixTest {
    private val setting = AyaneoScreenFix.SETTING

    @Test fun `a setting that is not set reads as null`() {
        assertNull(AyaneoScreenFix.parse("null\n"))
        assertNull(AyaneoScreenFix.parse(""))
        assertEquals("1", AyaneoScreenFix.parse("1\n"))
        assertEquals("0", AyaneoScreenFix.parse(" 0 \r\n"))
    }

    @Test fun `revert removes the setting when the console had none`() {
        assertEquals("settings delete global $setting", AyaneoScreenFix.revertCommand(null))
        assertNull(AyaneoScreenFix.valueAfterRevert(null))
    }

    @Test fun `revert writes the console's own value back`() {
        assertEquals("settings put global $setting 1", AyaneoScreenFix.revertCommand("1"))
        assertEquals("1", AyaneoScreenFix.valueAfterRevert("1"))
        assertEquals("settings put global $setting 0", AyaneoScreenFix.revertCommand("0"))
    }

    @Test fun `revert never writes a value that is not a number into the command`() {
        assertEquals("settings delete global $setting", AyaneoScreenFix.revertCommand("1; reboot"))
        assertEquals("settings delete global $setting", AyaneoScreenFix.revertCommand(""))
        assertNull(AyaneoScreenFix.valueAfterRevert("on"))
    }

    @Test fun `AYANEO's consoles and its KONKR brand are AYANEO consoles`() {
        assertTrue(AyaneoScreenFix.isAyaneo("AYANEO", "AYANEO"))
        assertTrue(AyaneoScreenFix.isAyaneo("ayaneo", ""))
        assertTrue(AyaneoScreenFix.isAyaneo("", "KONKR"))
    }

    @Test fun `other makers are not`() {
        assertFalse(AyaneoScreenFix.isAyaneo("Xiaomi", "POCO"))
        assertFalse(AyaneoScreenFix.isAyaneo("samsung", "samsung"))
        assertFalse(AyaneoScreenFix.isAyaneo("", ""))
    }
}
