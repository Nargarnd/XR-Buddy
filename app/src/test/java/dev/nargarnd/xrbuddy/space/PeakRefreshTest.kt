package dev.nargarnd.xrbuddy.space

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PeakRefreshTest {
    @Test fun `the setting's value is written down only when it is one`() {
        assertEquals(PeakRefresh.UNSET, PeakRefresh.readValue("null\n"))
        assertEquals("120.0", PeakRefresh.readValue("120.0"))
        assertEquals("Infinity", PeakRefresh.readValue("Infinity"))
        assertNull(PeakRefresh.readValue("[timeout after 30s]"))
        assertNull(PeakRefresh.readValue("[exec failed: java.io.IOException]"))
        assertNull(PeakRefresh.readValue("Error: something"))
        assertNull(PeakRefresh.readValue(""))
    }

    @Test fun `a journal is read back only when it holds a value`() {
        assertNull(PeakRefresh.stored("null"))
        assertEquals(PeakRefresh.UNSET, PeakRefresh.stored("unset"))
        assertEquals("60.0", PeakRefresh.stored("60.0\n"))
        assertNull(PeakRefresh.stored("[timeout after 30s]"))
    }

    @Test fun `a put works when it prints nothing, a delete when it counts rows`() {
        assertTrue(PeakRefresh.putOk(""))
        assertFalse(PeakRefresh.putOk("[timeout after 30s]"))
        assertFalse(PeakRefresh.putOk("Error: no permission"))
        assertTrue(PeakRefresh.deleteOk("Deleted 1 rows\n"))
        assertTrue(PeakRefresh.deleteOk("Deleted 0 rows"))
        assertFalse(PeakRefresh.deleteOk("[timeout after 30s]"))
    }
}
