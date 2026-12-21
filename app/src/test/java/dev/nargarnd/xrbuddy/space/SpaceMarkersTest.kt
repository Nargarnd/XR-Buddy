package dev.nargarnd.xrbuddy.space

import dev.nargarnd.xrbuddy.space.render.SpaceMarkers
import dev.nargarnd.xrbuddy.space.render.SpaceMarkers.Off
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.hypot

class SpaceMarkersTest {
    private val w = 1920; private val h = 1200

    @Test fun `a window to the left gets a marker at the middle of the left edge, its arrow to the left`() {
        val m = SpaceMarkers.place(listOf(Off(1, -5f, 0f)), w, h).single()
        assertEquals(1, m.windowId)
        assertEquals(SpaceMarkers.INSET_PX, m.x, 0.01f)
        assertEquals(h / 2f, m.y, 0.01f)
        assertEquals(PI.toFloat(), kotlin.math.abs(m.angleRad), 1e-4f)
    }

    @Test fun `a window above gets its marker under the status line, a window below at the bottom`() {
        val (up, down) = SpaceMarkers.place(listOf(Off(1, 0f, 3f), Off(2, 0f, -3f)), w, h)
        assertEquals(SpaceMarkers.TOP_INSET_PX, up.y, 0.01f)
        assertEquals(w / 2f, up.x, 0.01f)
        assertEquals(h - SpaceMarkers.INSET_PX, down.y, 0.01f)
    }

    @Test fun `a window up and to the right goes where its line meets the edge`() {
        val m = SpaceMarkers.place(listOf(Off(1, 1000f, 100f)), w, h).single()
        assertEquals(w - SpaceMarkers.INSET_PX, m.x, 0.01f)
        // The line from the middle, 100 up for 1000 across, meets the right edge 888 px out.
        assertEquals(h / 2f - 88.8f, m.y, 0.1f)
    }

    @Test fun `windows in the same direction get markers apart from each other`() {
        val ms = SpaceMarkers.place(listOf(Off(1, -1f, 0f), Off(2, -1f, 0.01f), Off(3, -1f, -0.01f)), w, h)
        for (i in ms.indices) for (j in i + 1 until ms.size) {
            assertTrue("${ms[i]} and ${ms[j]}", hypot(ms[i].x - ms[j].x, ms[i].y - ms[j].y) >= SpaceMarkers.SIZE_PX)
        }
        for (m in ms) assertEquals(SpaceMarkers.INSET_PX, m.x, 0.01f)
    }

    @Test fun `a window straight behind gets a marker all the same`() {
        assertEquals(1, SpaceMarkers.place(listOf(Off(1, 0f, 0f)), w, h).size)
    }

    @Test fun `the cursor hits a marker within its circle and a little past it`() {
        val ms = SpaceMarkers.place(listOf(Off(4, -1f, 0f)), w, h)
        val m = ms.single()
        assertNotNull(SpaceMarkers.at(ms, m.x + SpaceMarkers.SIZE_PX / 2f + 4f, m.y))
        assertNull(SpaceMarkers.at(ms, m.x + SpaceMarkers.SIZE_PX, m.y))
    }
}
