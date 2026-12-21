package dev.nargarnd.xrbuddy.space

import dev.nargarnd.xrbuddy.space.render.SpaceCamera
import dev.nargarnd.xrbuddy.space.render.SpaceChromeAtlas
import dev.nargarnd.xrbuddy.space.render.SpaceMarkers
import dev.nargarnd.xrbuddy.space.render.SpaceMarkers.Off
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test fun `markers near a corner and at the end of an edge stay apart and inside`() {
        // Two on the left near the top, one on the top near the left, three at the bottom of the right edge.
        val ms = SpaceMarkers.place(
            listOf(Off(1, -1000f, 470f), Off(2, -1000f, 475f), Off(3, -830f, 480f), Off(4, 1000f, -900f), Off(5, 1000f, -905f), Off(6, 1000f, -910f)),
            w, h,
        )
        for (i in ms.indices) for (j in i + 1 until ms.size) {
            assertTrue("${ms[i]} and ${ms[j]}", hypot(ms[i].x - ms[j].x, ms[i].y - ms[j].y) >= SpaceMarkers.SIZE_PX)
        }
        for (m in ms) assertTrue("$m", m.x in SpaceMarkers.INSET_PX..(w - SpaceMarkers.INSET_PX) && m.y in SpaceMarkers.TOP_INSET_PX..(h - SpaceMarkers.INSET_PX))
    }

    @Test fun `the way to a window comes from its matrix, also behind the wearer and with the head rolled`() {
        val c = SpaceCamera().apply { setLens(50f, w, h); setPose(floatArrayOf(1f, 0f, 0f, 0f)) }
        val m = FloatArray(16)
        // Yaw + is left: 170 degrees is behind, a little to the left.
        c.windowMatrix(170f, 0f, 1600f, 900f, m)
        assertTrue(SpaceMarkers.off(1, m, w, h).dx < 0f)
        c.windowMatrix(-100f, 0f, 1600f, 900f, m)
        assertTrue(SpaceMarkers.off(1, m, w, h).dx > 0f)
        c.windowMatrix(0f, 60f, 1600f, 900f, m)
        val up = SpaceMarkers.off(1, m, w, h)
        assertTrue(up.dy > 0f && kotlin.math.abs(up.dx) < 1e-3f)
        // The head rolled 90 degrees toward the left shoulder: a window to the left is now above.
        c.setPose(floatArrayOf(1f, 0f, 0f, 0f), rollOffsetDeg = 90f)
        c.windowMatrix(60f, 0f, 1600f, 900f, m)
        val rolled = SpaceMarkers.off(1, m, w, h)
        assertTrue("$rolled", kotlin.math.abs(rolled.dy) > kotlin.math.abs(rolled.dx) * 10f)
    }

    @Test fun `a window with a far corner behind the wearer and a strip in view counts as in view`() {
        val c = SpaceCamera().apply { setLens(50f, w, h); setPose(floatArrayOf(1f, 0f, 0f, 0f)) }
        val m = FloatArray(16)
        // 1920 px wide at scale 2.2, 60 degrees to the right: its near edge is in view, its far corners behind.
        c.windowMatrix(-60f, 0f, 1920f * 2.2f, 1080f * 2.2f, m)
        assertFalse(SpaceCamera.projectWith(m, 1f, 1f, 0f, 1f, FloatArray(2)))
        assertTrue(SpaceCamera.quadOverlaps(m, w, h, 0f, 0f, w.toFloat(), h.toFloat()))
        // Far to the right, it is out of view.
        c.windowMatrix(-120f, 0f, 1600f, 900f, m)
        assertFalse(SpaceCamera.quadOverlaps(m, w, h, 0f, 0f, w.toFloat(), h.toFloat()))
    }

    @Test fun `a window keeps its marker slot, a closed one frees it, a new one takes the lowest free`() {
        val slots = SpaceChromeAtlas.markerSlots(List(6) { null }, listOf(1, 2, 3))
        assertEquals(listOf(1, 2, 3, null, null, null), slots)
        val closed = SpaceChromeAtlas.markerSlots(slots, listOf(1, 3))
        assertEquals(listOf(1, null, 3, null, null, null), closed)
        assertEquals(listOf(1, 4, 3, null, null, null), SpaceChromeAtlas.markerSlots(closed, listOf(1, 3, 4)))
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
