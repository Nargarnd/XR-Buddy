package dev.nargarnd.xrbuddy.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AyaneoScreenFixTest {
    private val setting = AyaneoScreenFix.SETTING

    /** The console's `settings` command for the one setting; [failAfter] commands, the next ones throw (the shell died). */
    private class Console(var value: String?) {
        var failAfter = Int.MAX_VALUE
        var ignoreWrites = false
        val commands = mutableListOf<String>()
        fun exec(command: String): String {
            if (commands.size >= failAfter) throw IllegalStateException("shell gone")
            commands += command
            val words = command.split(' ')
            when (words[1]) {
                "get" -> return (value ?: "null") + "\n"
                "put" -> if (!ignoreWrites) value = words[4]
                "delete" -> if (!ignoreWrites) value = null
            }
            return ""
        }
    }

    private class MemoryStore : AyaneoScreenFix.Store {
        override var recorded = false
        override var previous: String? = null
        override fun record(previous: String?) { this.previous = previous; recorded = true }
        override fun clear() { previous = null; recorded = false }
    }

    private val store = MemoryStore()
    private val fix = AyaneoScreenFix(store) {}

    // ---- the commands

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
    }

    @Test fun `revert never writes a value that is not a number into the command`() {
        assertEquals("settings delete global $setting", AyaneoScreenFix.revertCommand("1; reboot"))
        assertEquals("settings delete global $setting", AyaneoScreenFix.revertCommand(""))
        assertNull(AyaneoScreenFix.valueAfterRevert("on"))
    }

    // ---- which devices

    @Test fun `AYANEO's consoles and its KONKR brand are AYANEO consoles, by any of the build's names`() {
        assertTrue(AyaneoScreenFix.isAyaneo("AYANEO", "AYANEO", "Pocket_DS", "AYANEO_PocketDS", "PocketDS"))
        assertTrue(AyaneoScreenFix.isAyaneo("ayaneo", null))
        assertTrue(AyaneoScreenFix.isAyaneo("", "KONKR"))
        assertTrue(AyaneoScreenFix.isAyaneo("QUALCOMM", "qti", "Pocket", "AYANEO_PocketFit", "pocketfit"))
    }

    @Test fun `other makers are not`() {
        assertFalse(AyaneoScreenFix.isAyaneo("Xiaomi", "POCO", "25102PCBEG", "myron_eea", "myron"))
        assertFalse(AyaneoScreenFix.isAyaneo("samsung", "samsung"))
        assertFalse(AyaneoScreenFix.isAyaneo(null, ""))
    }

    // ---- apply and revert

    @Test fun `apply sets 0 and revert removes it when the console had no value`() {
        val console = Console(null)
        assertNull(fix.apply(console::exec))
        assertEquals("0", console.value)
        assertTrue(fix.status.value!!.applied)
        assertNull(fix.revert(console::exec))
        assertNull(console.value)
        assertFalse(store.recorded)
        assertFalse(fix.status.value!!.on)
    }

    @Test fun `revert puts the console's own value back`() {
        val console = Console("1")
        assertNull(fix.apply(console::exec))
        assertNull(fix.revert(console::exec))
        assertEquals("1", console.value)
    }

    @Test fun `a setting that is 0 already is not XR Buddy's change`() {
        // After a reinstall, or set in AYANEO's settings: no record, so Revert has nothing false to put back.
        val console = Console("0")
        assertNull(fix.apply(console::exec))
        assertFalse(store.recorded)
        assertTrue(fix.status.value!!.on)
        assertFalse(fix.status.value!!.applied)
        assertEquals(listOf("settings get global $setting"), console.commands)
    }

    @Test fun `revert with nothing recorded does nothing`() {
        val console = Console("0")
        assertNull(fix.revert(console::exec))
        assertEquals("0", console.value)
        assertTrue(console.commands.isEmpty())
    }

    @Test fun `reset removes a 0 that XR Buddy has no record of`() {
        val console = Console("0")
        assertNull(fix.reset(console::exec))
        assertNull(console.value)
        assertFalse(fix.status.value!!.on)
    }

    @Test fun `a second apply keeps the console's first value`() {
        val console = Console("1")
        assertNull(fix.apply(console::exec))
        console.value = "1" // the user chose "external display only" again in the console's settings
        assertNull(fix.refresh(console::exec))
        assertFalse(fix.status.value!!.applied)
        assertNull(fix.apply(console::exec))
        assertEquals("1", store.previous)
        assertNull(fix.revert(console::exec))
        assertEquals("1", console.value)
    }

    @Test fun `a console that does not take the setting is left as it was, with no record`() {
        val console = Console("1").apply { ignoreWrites = true }
        assertNotNull(fix.apply(console::exec))
        assertEquals("1", console.value)
        assertFalse(store.recorded)
    }

    @Test fun `the shell dies after the write - the record stays, so revert still works`() {
        val console = Console("1").apply { failAfter = 2 } // the first read and the write pass, the read-back throws
        assertNotNull(fix.apply(console::exec))
        assertEquals("0", console.value)
        assertTrue("the console's own value is kept", store.recorded)
        assertEquals("1", store.previous)
        console.failAfter = Int.MAX_VALUE
        assertNull(fix.revert(console::exec))
        assertEquals("1", console.value)
    }

    @Test fun `the shell dies before the write - nothing changed and nothing is recorded`() {
        val console = Console("1").apply { failAfter = 0 }
        assertNotNull(fix.apply(console::exec))
        assertEquals("1", console.value)
        assertFalse(store.recorded)
    }

    @Test fun `a value that is not a number is not taken as the console's own`() {
        val console = Console("[timeout after 5000 ms]")
        assertNotNull(fix.apply(console::exec))
        assertFalse(store.recorded)
        assertEquals(1, console.commands.size)
    }

    @Test fun `a failed revert keeps the record`() {
        val console = Console("1")
        assertNull(fix.apply(console::exec))
        console.ignoreWrites = true
        assertNotNull(fix.revert(console::exec))
        assertTrue(store.recorded)
        assertEquals("0", console.value)
    }
}
