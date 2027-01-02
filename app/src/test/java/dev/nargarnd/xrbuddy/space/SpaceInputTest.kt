package dev.nargarnd.xrbuddy.space

import dev.nargarnd.xrbuddy.space.render.SpaceCamera
import dev.nargarnd.xrbuddy.space.render.SpaceChromeAtlas
import dev.nargarnd.xrbuddy.space.render.SpaceScene
import dev.nargarnd.xrbuddy.space.render.SpaceWindowLayout
import dev.nargarnd.xrbuddy.space.tracking.Quat
import dev.nargarnd.xrbuddy.space.windows.SpaceStore
import dev.nargarnd.xrbuddy.space.windows.SpaceWindows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** XR Space's pointer: rays from the cursor, and where they meet windows, handles and the dock. */
class SpaceInputTest {

    private fun camera(yawDeg: Float = 0f, pitchDeg: Float = 0f, rollDeg: Float = 0f, shiftX: Float = 0f, shiftY: Float = 0f) = SpaceCamera().apply {
        setLens(50f, 1920, 1200)
        val yaw = FloatArray(4); val pitch = FloatArray(4); val roll = FloatArray(4); val t = FloatArray(4); val q = FloatArray(4)
        Quat.fromAxisAngle(0f, 1f, 0f, Math.toRadians(yawDeg.toDouble()).toFloat(), yaw)
        Quat.fromAxisAngle(1f, 0f, 0f, Math.toRadians(pitchDeg.toDouble()).toFloat(), pitch)
        Quat.fromAxisAngle(0f, 0f, 1f, Math.toRadians(rollDeg.toDouble()).toFloat(), roll)
        Quat.mul(yaw, pitch, t); Quat.mul(t, roll, q)
        setPose(q)
        setShift(shiftX, shiftY)
    }

    /** The picture pixel where the point ([u], [v]) view pixels from a rectangle's centre is drawn. */
    private fun drawnAt(c: SpaceCamera, yaw: Float, pitch: Float, u: Float, v: Float, oy: Float = 0f, tilt: Float = 0f): Pair<Float, Float> {
        val m = FloatArray(16); val p = FloatArray(2)
        // A rectangle 2u x 2v pixels has its corner (1, 1) at (u, v) from its centre, tilted with it.
        c.windowMatrix(yaw, pitch, 2f * u, 2f * v, m, offsetYPx = oy, tiltDeg = tilt)
        assertTrue(SpaceCamera.projectWith(m, 1f, 1f, 0f, 1f, p))
        return (p[0] + 1f) / 2f * c.width to (1f - p[1]) / 2f * c.height
    }

    private fun assertRoundTrip(c: SpaceCamera, yaw: Float, pitch: Float, u: Float, v: Float, oy: Float = 0f, tilt: Float = 0f) {
        val (px, py) = drawnAt(c, yaw, pitch, u, v, oy, tilt)
        val ray = FloatArray(3); val hit = FloatArray(2)
        c.ray(px, py, ray)
        assertTrue(SpaceCamera.hitPlane(ray, yaw, pitch, c.pxPerRad, hit, offsetYPx = oy, tiltDeg = tilt))
        assertEquals("u at ($u, $v)", u, hit[0], 0.05f)
        assertEquals("v at ($u, $v)", v, hit[1], 0.05f)
    }

    @Test fun `the centre of the picture points straight ahead`() {
        val ray = FloatArray(3)
        camera().ray(960f, 600f, ray)
        assertEquals(0f, ray[0], 1e-5f); assertEquals(0f, ray[1], 1e-5f); assertEquals(-1f, ray[2], 1e-5f)
    }

    @Test fun `a ray from where a window's corner is drawn hits that corner`() {
        for (cam in listOf(camera(), camera(20f, -5f), camera(-30f, 10f, 4f), camera(0f, 0f, 0f, 0.4f, -0.3f))) {
            for ((yaw, pitch) in listOf(0f to 0f, 15f to 0f, -25f to 8f)) {
                assertRoundTrip(cam, yaw, pitch, 0f, 0f)
                assertRoundTrip(cam, yaw, pitch, -800f, 450f)
                assertRoundTrip(cam, yaw, pitch, 800f, -450f)
                // The handle bar, under the window in its plane.
                assertRoundTrip(cam, yaw, pitch, 300f, 10f, oy = -494f)
            }
        }
    }

    @Test fun `the tilted dock is hit where it is drawn`() {
        val c = camera(0f, -17f)
        assertRoundTrip(c, 0f, -17f, 0f, 0f, tilt = SpaceChromeAtlas.DOCK_TILT_DEG)
        assertRoundTrip(c, 0f, -17f, 300f, 40f, tilt = SpaceChromeAtlas.DOCK_TILT_DEG)
        assertRoundTrip(c, 0f, -17f, -350f, -50f, tilt = SpaceChromeAtlas.DOCK_TILT_DEG)
    }

    @Test fun `a window behind the head is not hit`() {
        val ray = FloatArray(3); val hit = FloatArray(2)
        camera().ray(960f, 600f, ray)
        assertFalse(SpaceCamera.hitPlane(ray, 180f, 0f, 2428f, hit))
        assertFalse(SpaceCamera.hitPlane(ray, 90f, 0f, 2428f, hit) && kotlin.math.abs(hit[0]) < 5000f)
    }

    @Test fun `the handles sit where the handle bar draws them`() {
        // Back on the left, Rotate and Close on the right, 48-pixel circles 8 pixels in, 10 apart.
        assertEquals(32f, SpaceChromeAtlas.handleX(SpaceChromeAtlas.Handle.Back, 800), 0f)
        assertEquals(768f, SpaceChromeAtlas.handleX(SpaceChromeAtlas.Handle.Close, 800), 0f)
        assertEquals(710f, SpaceChromeAtlas.handleX(SpaceChromeAtlas.Handle.Rotate, 800), 0f)
        val bar = SpaceChromeAtlas.BAR
        val close = SpaceChromeAtlas.handlePart(bar, SpaceChromeAtlas.Handle.Close)
        assertEquals(bar.x + 744, close.x); assertEquals(bar.y + 8, close.y); assertEquals(48, close.width)
    }

    @Test fun `the dock's buttons are centred, the separator skipped`() {
        // Moonlight (#132) after the favourites; then "+" (all apps) and Recenter: all always there,
        // also with no favourites.
        val own = listOf(SpaceChromeAtlas.DockItem.Add, SpaceChromeAtlas.DockItem.Recenter)
        val none = SpaceChromeAtlas.dockItems(0)
        assertEquals(listOf(SpaceChromeAtlas.DockItem.Moonlight) + own, none.map { it.first })
        // 72-pixel buttons 18 apart; the 1-pixel separator after Moonlight takes one gap more.
        assertEquals(72f + 18f + 1f + 18f, none[1].second - none[0].second, 0f)
        assertEquals(90f, none[2].second - none[1].second, 0f)
        assertEquals(-none.first().second, none.last().second, 0.01f)
        val two = SpaceChromeAtlas.dockItems(2)
        assertEquals(listOf(SpaceChromeAtlas.DockItem.App(0), SpaceChromeAtlas.DockItem.App(1), SpaceChromeAtlas.DockItem.Moonlight) + own, two.map { it.first })
        assertEquals(90f, two[1].second - two[0].second, 0f)
        assertEquals(90f, two[2].second - two[1].second, 0f)
        assertEquals(72f + 18f + 1f + 18f, two[3].second - two[2].second, 0f)
        assertEquals(-two.first().second, two.last().second, 0.01f)
        // The fullest dock (6 favourites) fits its part of the texture, with the pointer's reach past the last button.
        val full = SpaceChromeAtlas.dockItems(6)
        assertEquals(6 + 1 + own.size, full.size)
        assertTrue(full.all { kotlin.math.abs(it.second) + 36 + SpaceChromeAtlas.DOCK_PAD_PX <= SpaceChromeAtlas.DOCK.width / 2 })
    }

    @Test fun `while paused the dock is at the bottom of the picture, under a window's handle bar`() {
        // The Beast's picture; a window at scale 1 in its middle: its handle bar ends this low.
        val w = 1920; val h = 1200
        val bar = SpaceWindowLayout().set(SpaceScene.Window(1, 1600, SpaceWindows.HEIGHT, 0f, 0f, 1f)).bar
        val barBottom = h / 2f - bar.y + bar.height / 2f
        val s = SpaceChromeAtlas.PAUSED_DOCK_SCALE
        val y = SpaceChromeAtlas.pausedDockY(h)
        // The dock's pill (the buttons and their padding) is under the bar and inside the picture.
        val pillHalf = (SpaceChromeAtlas.DOCK_BUTTON_PX / 2f + SpaceChromeAtlas.DOCK_PAD_Y_PX) * s
        assertTrue("pill top ${y - pillHalf} over the bar's bottom $barBottom", y - pillHalf >= barBottom)
        assertTrue(y + SpaceChromeAtlas.DOCK.height * s / 2f <= h)
        // Each button is found at its own place, and the gap between two buttons hits nothing.
        val items = SpaceChromeAtlas.dockItems(2)
        for ((item, cx) in items) {
            assertEquals(item, SpaceChromeAtlas.pausedDockItemAt(w / 2f + cx * s, y, w, h, 2, 6f))
        }
        val between = (items[0].second + items[1].second) / 2f
        assertEquals(null, SpaceChromeAtlas.pausedDockItemAt(w / 2f + between * s, y, w, h, 2, 6f))
        // Above the dock (on the bar): no button.
        assertEquals(null, SpaceChromeAtlas.pausedDockItemAt(w / 2f + items[0].second * s, barBottom - 10f, w, h, 2, 6f))
    }

    @Test fun `a recenter while paused gives the frozen picture one new pose`() {
        val scene = dev.nargarnd.xrbuddy.space.render.SpaceScene()
        assertFalse(scene.takeRepose())
        scene.reposeOnce()
        assertTrue(scene.takeRepose())
        // Once: the picture stays frozen after it.
        assertFalse(scene.takeRepose())
    }

    @Test fun `the store keeps whether a window is upright, and reads lines from before`() {
        val r = SpaceStore.Record("a/.A", 10f, 0f, 0.7f, 1, portrait = true)
        assertEquals(listOf(r), SpaceStore.decode(SpaceStore.encode(listOf(r))))
        assertEquals(listOf(SpaceStore.Record("a/.A", 0f, 0f, 1f, 1)), SpaceStore.decode("v1\na/.A\t0\t0\t1\t1"))
    }

    @Test fun `the new atlas parts fit and do not overlap`() {
        val parts = SpaceChromeAtlas.PARTS
        for (a in parts) assertTrue(a.y + a.height <= SpaceChromeAtlas.HEIGHT && a.x + a.width <= SpaceChromeAtlas.WIDTH)
        for (i in parts.indices) for (j in i + 1 until parts.size) {
            val a = parts[i]; val b = parts[j]
            assertFalse("${a} overlaps ${b}", a.x < b.x + b.width && b.x < a.x + a.width && a.y < b.y + b.height && b.y < a.y + a.height)
        }
    }
}
