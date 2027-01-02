package dev.nargarnd.xrbuddy.space

import dev.nargarnd.xrbuddy.space.input.SpacePointer
import dev.nargarnd.xrbuddy.space.input.SpacePointer.Hit
import dev.nargarnd.xrbuddy.space.render.SpaceCamera
import dev.nargarnd.xrbuddy.space.render.SpaceChromeAtlas
import dev.nargarnd.xrbuddy.space.render.SpaceChromeAtlas.Handle
import dev.nargarnd.xrbuddy.space.render.SpaceScene
import dev.nargarnd.xrbuddy.space.render.SpaceWindowLayout
import dev.nargarnd.xrbuddy.space.render.SpaceWindowLayout.MenuItem
import dev.nargarnd.xrbuddy.space.render.SpaceWindowLayout.Rect
import dev.nargarnd.xrbuddy.space.tracking.Quat
import dev.nargarnd.xrbuddy.space.windows.SpaceWindows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The places of a window's controls, and that a click where one is drawn is a click on it. */
class SpaceWindowLayoutTest {

    private fun window(width: Int, height: Int, scale: Float, left: Boolean = false, yaw: Float = 0f, pitch: Float = 0f) =
        SpaceScene.Window(7, width, height, yaw, pitch, scale, left = left)

    private fun assertRect(name: String, x: Float, y: Float, width: Float, height: Float, r: Rect) {
        assertEquals("$name x", x, r.x, 0.001f); assertEquals("$name y", y, r.y, 0.001f)
        assertEquals("$name width", width, r.width, 0.001f); assertEquals("$name height", height, r.height, 0.001f)
    }

    /** Written out as numbers, not with the atlas' constants: a change of a place or a size shows here. */
    private class Places(
        val w: SpaceScene.Window, val part: SpaceChromeAtlas.Part,
        val barY: Float, val barW: Float, val barH: Float,
        val back: Float, val rotate: Float, val close: Float, val handle: Float,
        val menuX: Float, val menuY: Float, val menuW: Float, val menuH: Float, val phoneX: Float, val appX: Float,
        val cornerX: Float, val cornerY: Float,
    )

    private val places = listOf(
        Places(window(1600, 900, 1f), SpaceChromeAtlas.BAR, -494f, 800f, 64f, -368f, 310f, 368f, 48f, 190f, -566f, 420f, 64f, 85f, 295f, 776f, 426f),
        Places(window(1600, 900, 0.5f), SpaceChromeAtlas.BAR, -247f, 400f, 32f, -184f, 155f, 184f, 24f, 95f, -283f, 210f, 32f, 42.5f, 147.5f, 376f, 201f),
        Places(window(1600, 900, 2f, left = true), SpaceChromeAtlas.BAR_LEFT, -988f, 1600f, 128f, -736f, 620f, 736f, 96f, 380f, -1132f, 840f, 128f, 170f, 590f, 1576f, 876f),
        Places(window(900, 1600, 1f), SpaceChromeAtlas.BAR_PORTRAIT, -844f, 856f, 64f, -396f, 338f, 396f, 48f, 218f, -916f, 420f, 64f, 113f, 323f, 426f, 776f),
        Places(window(900, 1600, 1.5f), SpaceChromeAtlas.BAR_PORTRAIT, -1266f, 1284f, 96f, -594f, 507f, 594f, 72f, 327f, -1374f, 630f, 96f, 169.5f, 484.5f, 651f, 1176f),
    )

    @Test fun `the controls are at their places, at each size and scale`() {
        val l = SpaceWindowLayout()
        for (p in places) {
            l.set(p.w)
            assertEquals(p.part, l.barPart)
            assertRect("bar", 0f, p.barY, p.barW, p.barH, l.bar)
            assertRect("back", p.back, p.barY, p.handle, p.handle, l.handle(Handle.Back))
            assertRect("rotate", p.rotate, p.barY, p.handle, p.handle, l.handle(Handle.Rotate))
            assertRect("close", p.close, p.barY, p.handle, p.handle, l.handle(Handle.Close))
            assertRect("menu", p.menuX, p.menuY, p.menuW, p.menuH, l.menu)
            assertRect("phone", p.phoneX, p.menuY, p.menuW / 2f, p.menuH, l.menuItem(MenuItem.Phone))
            assertRect("app", p.appX, p.menuY, p.menuW / 2f, p.menuH, l.menuItem(MenuItem.App))
            // The marker keeps its size at any scale.
            assertRect("top-left", -p.cornerX, p.cornerY, 48f, 48f, l.corner(0))
            assertRect("top-right", p.cornerX, p.cornerY, 48f, 48f, l.corner(1))
            assertRect("bottom-left", -p.cornerX, -p.cornerY, 48f, 48f, l.corner(2))
            assertRect("bottom-right", p.cornerX, -p.cornerY, 48f, 48f, l.corner(3))
        }
    }

    @Test fun `a click reaches this far past a control`() {
        val l = SpaceWindowLayout().set(window(1600, 900, 1f))
        // 12 pixels past a handle's circle (radius 24), 20 past Close's.
        assertEquals(Handle.Back, l.handleAt(-368f - 35.9f, -494f)); assertEquals(null, l.handleAt(-368f - 36.1f, -494f))
        assertEquals(Handle.Rotate, l.handleAt(310f, -494f + 35.9f)); assertEquals(null, l.handleAt(310f, -494f + 36.1f))
        assertEquals(Handle.Close, l.handleAt(368f + 43.9f, -494f)); assertEquals(null, l.handleAt(368f + 44.1f, -494f))
        // Between Rotate and Close, Rotate's reach goes first, up to 346: 2 pixels into Close's circle (from 344).
        assertEquals(Handle.Rotate, l.handleAt(345.9f, -494f)); assertEquals(Handle.Close, l.handleAt(346.1f, -494f))
        // The bar and the menu: as drawn, the edge included.
        assertTrue(l.bar.contains(-400f, -526f)); assertTrue(!l.bar.contains(-400.1f, -494f)); assertTrue(!l.bar.contains(0f, -526.1f))
        assertEquals(MenuItem.Phone, l.menuItemAt(-20f, -566f)); assertEquals(null, l.menuItemAt(-20.1f, -566f))
        assertEquals(MenuItem.Phone, l.menuItemAt(189.9f, -598f)); assertEquals(MenuItem.App, l.menuItemAt(190f, -534f))
        assertEquals(null, l.menuItemAt(190f, -598.1f)); assertEquals(null, l.menuItemAt(400.1f, -566f))
        // A corner: 40 pixels into the window, 16 out of it, from both edges.
        assertEquals(0, l.cornerAt(-815.9f, 465.9f)); assertEquals(0, l.cornerAt(-760.1f, 410.1f))
        assertEquals(null, l.cornerAt(-816.1f, 450f)); assertEquals(null, l.cornerAt(-759.9f, 450f)); assertEquals(null, l.cornerAt(-800f, 409.9f))
        assertEquals(1, l.cornerAt(800f, 450f)); assertEquals(2, l.cornerAt(-800f, -450f)); assertEquals(3, l.cornerAt(800f, -450f))

        // At half the scale a handle's reach halves with it; a corner's stays.
        val small = SpaceWindowLayout().set(window(1600, 900, 0.5f))
        assertEquals(Handle.Back, small.handleAt(-184f - 17.9f, -247f)); assertEquals(null, small.handleAt(-184f - 18.1f, -247f))
        assertEquals(3, small.cornerAt(415.9f, -240.9f)); assertEquals(3, small.cornerAt(360.1f, -185.1f)); assertEquals(null, small.cornerAt(359.9f, -225f))
    }

    private fun camera(yawDeg: Float, pitchDeg: Float) = SpaceCamera().apply {
        setLens(50f, 1920, 1200)
        val yaw = FloatArray(4); val pitch = FloatArray(4); val q = FloatArray(4)
        Quat.fromAxisAngle(0f, 1f, 0f, Math.toRadians(yawDeg.toDouble()).toFloat(), yaw)
        Quat.fromAxisAngle(1f, 0f, 0f, Math.toRadians(pitchDeg.toDouble()).toFloat(), pitch)
        Quat.mul(yaw, pitch, q)
        setPose(q)
        setShift(0.4f, -0.3f)
    }

    /** The ray of a cursor on the picture's pixel where the centre of [r] is drawn, through the matrix that draws it. */
    private fun rayAt(c: SpaceCamera, w: SpaceScene.Window, r: Rect): FloatArray {
        val m = FloatArray(16); val p = FloatArray(2); val ray = FloatArray(3)
        c.windowMatrix(w.yawDeg, w.pitchDeg, r.width, r.height, m, offsetXPx = r.x, offsetYPx = r.y)
        assertTrue(SpaceCamera.projectWith(m, 0f, 0f, 0f, 1f, p))
        c.ray((p[0] + 1f) / 2f * c.width, (1f - p[1]) / 2f * c.height, ray)
        return ray
    }

    @Test fun `a click on the centre of each drawn control is a click on that control`() {
        val drawn = SpaceWindowLayout(); val clicked = SpaceWindowLayout(); val local = FloatArray(2)
        for ((width, height) in listOf(1600 to 900, 900 to 1600, 1200 to 1200, 2560 to 1080, 640 to 480))
            for (scale in listOf(SpaceScene.MIN_SCALE, 0.8f, 1f, SpaceScene.MAX_SCALE))
                for (left in listOf(false, true))
                    for ((yaw, pitch) in listOf(0f to 0f, 25f to 8f))
                        for (c in listOf(camera(0f, 0f), camera(15f, -12f))) {
                            val w = window(width, height, scale, left, yaw, pitch)
                            val name = "$w"
                            drawn.set(w)
                            fun hit(r: Rect, controls: Boolean = true) = SpacePointer.hitWindow(rayAt(c, w, r), w, clicked.set(w), c.pxPerRad, controls, local)
                            fun menuHit(r: Rect) = SpacePointer.hitCloseMenu(rayAt(c, w, r), w, clicked.set(w), c.pxPerRad, local)
                            for (h in Handle.entries) assertEquals(name, Hit.Handle(7, h), hit(drawn.handle(h)))
                            assertEquals(name, Hit.Bar(7), hit(drawn.bar))
                            for (corner in 0 until 4) assertEquals(name, corner, (hit(drawn.corner(corner)) as? Hit.Corner)?.corner)
                            assertEquals(name, Hit.Menu(7, SpaceWindows.Close.Phone), menuHit(drawn.menuItem(MenuItem.Phone)))
                            assertEquals(name, Hit.Menu(7, SpaceWindows.Close.App), menuHit(drawn.menuItem(MenuItem.App)))
                            // Controls that are not drawn are not hit.
                            assertEquals(name, null, hit(drawn.bar, controls = false))
                            assertEquals(name, null, hit(drawn.handle(Handle.Back), controls = false))
                        }
    }

    @Test fun `a click on the window's content gives its app's pixel`() {
        val w = window(1600, 900, 0.5f, yaw = 10f)
        val c = camera(5f, 0f); val l = SpaceWindowLayout().set(w); val ray = FloatArray(3); val p = FloatArray(2); val m = FloatArray(16)
        // 200 view pixels right of the centre and 100 up: 400 and 200 of the app's at scale 0.5.
        c.windowMatrix(w.yawDeg, w.pitchDeg, 0f, 0f, m, offsetXPx = 200f, offsetYPx = 100f)
        assertTrue(SpaceCamera.projectWith(m, 0f, 0f, 0f, 1f, p))
        c.ray((p[0] + 1f) / 2f * c.width, (1f - p[1]) / 2f * c.height, ray)
        val hit = SpacePointer.hitWindow(ray, w, l, c.pxPerRad, true, FloatArray(2)) as Hit.Content
        assertEquals(1200f, hit.ax, 0.05f); assertEquals(250f, hit.ay, 0.05f)
    }
}
