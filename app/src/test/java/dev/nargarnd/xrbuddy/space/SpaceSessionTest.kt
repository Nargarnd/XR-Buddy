package dev.nargarnd.xrbuddy.space

import dev.nargarnd.xrbuddy.space.render.SpaceCamera
import dev.nargarnd.xrbuddy.space.render.SpaceGrid
import dev.nargarnd.xrbuddy.space.render.SpaceScene
import dev.nargarnd.xrbuddy.space.tracking.Quat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

/** XR Space's session rules, and the camera that turns the empty scene with the head. */
class SpaceSessionTest {

    private val p = FloatArray(2)
    private val dir = FloatArray(3)

    private fun camera(yawDeg: Float = 0f, pitchDeg: Float = 0f) = SpaceCamera().apply {
        setLens(58f, 1920, 1200)
        val yaw = FloatArray(4); val pitch = FloatArray(4); val q = FloatArray(4)
        Quat.fromAxisAngle(0f, 1f, 0f, Math.toRadians(yawDeg.toDouble()).toFloat(), yaw)
        Quat.fromAxisAngle(1f, 0f, 0f, Math.toRadians(pitchDeg.toDouble()).toFloat(), pitch)
        Quat.mul(yaw, pitch, q)
        setPose(q)
    }

    private fun projected(c: SpaceCamera, yawDeg: Float, pitchDeg: Float): FloatArray? {
        SpaceGrid.direction(yawDeg, pitchDeg, dir)
        return if (c.project(dir[0], dir[1], dir[2], p)) p.copyOf() else null
    }

    @Test fun `the Beast's 58 degree diagonal gives about 50 by 33 degrees`() {
        val c = camera()
        assertEquals(50.4, Math.toDegrees(2 * kotlin.math.atan(c.tanHalfH.toDouble())), 0.2)
        assertEquals(32.7, Math.toDegrees(2 * kotlin.math.atan(c.tanHalfV.toDouble())), 0.2)
    }

    @Test fun `straight ahead is the centre of the picture`() {
        val at = projected(camera(), 0f, 0f)!!
        assertEquals(0f, at[0], 1e-5f); assertEquals(0f, at[1], 1e-5f)
    }

    @Test fun `left and up in the world are left and up in the picture`() {
        val c = camera()
        assertTrue(projected(c, 10f, 0f)!![0] < 0f)
        assertTrue(projected(c, 0f, 10f)!![1] > 0f)
    }

    @Test fun `the edge of the field of view is the edge of the picture`() {
        val c = camera()
        val half = Math.toDegrees(kotlin.math.atan(c.tanHalfH.toDouble())).toFloat()
        assertEquals(-1f, projected(c, half, 0f)!![0], 1e-3f)
        assertEquals(1f, projected(c, -half, 0f)!![0], 1e-3f)
    }

    @Test fun `a head turned left sees the world move right`() {
        // A line at 10 degrees left comes to the centre when the head turns 10 degrees left.
        val c = camera(yawDeg = 10f)
        val at = projected(c, 10f, 0f)!!
        assertEquals(0f, at[0], 1e-4f); assertEquals(0f, at[1], 1e-4f)
        assertTrue(projected(c, 0f, 0f)!![0] > 0f)
    }

    @Test fun `a head looking up sees the horizon lower`() {
        val c = camera(pitchDeg = 10f)
        assertEquals(0f, projected(c, 0f, 10f)!![1], 1e-4f)
        assertTrue(projected(c, 0f, 0f)!![1] < 0f)
    }

    @Test fun `what is behind the wearer is not drawn`() {
        assertNull(projected(camera(), 180f, 0f))
    }

    @Test fun `the grid lies on the unit sphere and keeps the accent lines apart`() {
        val g = SpaceGrid.build()
        for (i in g.vertices.indices step 3) {
            val r = sqrt(g.vertices[i] * g.vertices[i] + g.vertices[i + 1] * g.vertices[i + 1] + g.vertices[i + 2] * g.vertices[i + 2])
            assertEquals(1f, r, 1e-5f)
        }
        assertEquals(g.vertices.size / 3, g.gridCount + g.accentCount)
        assertEquals(g.gridCount, g.accentFirst)
        // Straight ahead and the horizon are accent lines: their points have yaw 0 or pitch 0.
        for (v in g.accentFirst until g.accentFirst + g.accentCount) {
            val x = g.vertices[v * 3]; val y = g.vertices[v * 3 + 1]
            assertTrue(abs(x) < 1e-5f || abs(y) < 1e-5f)
        }
    }

    /** Where the window's corner (±1, ±1) lands, in pixels from the picture's centre (x right, y up). */
    private fun cornerPx(c: SpaceCamera, yaw: Float, pitch: Float, w: Float, h: Float, cx: Float, cy: Float): FloatArray {
        val m = FloatArray(16)
        c.windowMatrix(yaw, pitch, w, h, m)
        assertTrue(SpaceCamera.projectWith(m, cx, cy, 0f, 1f, p))
        return floatArrayOf(p[0] * c.width / 2f, p[1] * c.height / 2f)
    }

    @Test fun `at scale 1 a window straight ahead is its own size in pixels`() {
        val c = camera()
        assertEquals(2040f, c.pxPerRad, 5f)
        val tr = cornerPx(c, 0f, 0f, 1600f, 900f, 1f, 1f)
        assertEquals(800f, tr[0], 0.01f); assertEquals(450f, tr[1], 0.01f)
        val bl = cornerPx(c, 0f, 0f, 1600f, 900f, -1f, -1f)
        assertEquals(-800f, bl[0], 0.01f); assertEquals(-450f, bl[1], 0.01f)
    }

    @Test fun `a window sits at its direction`() {
        // Its centre lands where that direction does, left and up for positive yaw and pitch.
        val c = camera()
        val centre = cornerPx(c, 20f, 10f, 1600f, 900f, 0f, 0f)
        val at = projected(c, 20f, 10f)!!
        assertEquals(at[0] * c.width / 2f, centre[0], 0.01f)
        assertEquals(at[1] * c.height / 2f, centre[1], 0.01f)
        assertTrue(centre[0] < 0f && centre[1] > 0f)
        // Turning the head to it brings it to the centre.
        val there = cornerPx(camera(yawDeg = 20f, pitchDeg = 10f), 20f, 10f, 1600f, 900f, 0f, 0f)
        assertEquals(0f, there[0], 0.01f); assertEquals(0f, there[1], 0.01f)
    }

    @Test fun `the shift moves the whole picture by pixels`() {
        val c = camera()
        c.setShift(0.25f, -0.5f)
        val at = projected(c, 0f, 0f)!!
        // x right is +; y down is +, and NDC y is up.
        assertEquals(0.25f, at[0] * c.width / 2f, 1e-3f)
        assertEquals(0.5f, at[1] * c.height / 2f, 1e-3f)
    }

    @Test fun `the pitch offset raises the picture as if the head looked up`() {
        val c = camera()
        c.setPose(floatArrayOf(1f, 0f, 0f, 0f), pitchOffsetDeg = 10f)
        assertEquals(0f, projected(c, 0f, 10f)!![1], 1e-4f)
    }

    @Test fun `window scales are clamped and snap to 1`() {
        assertEquals(0.5f, SpaceScene.clampScale(0.1f), 0f)
        assertEquals(2.2f, SpaceScene.clampScale(9f), 0f)
        assertEquals(1f, SpaceScene.clampScale(1.04f), 0f)
        assertEquals(1.2f, SpaceScene.clampScale(1.2f), 0f)
    }

    @Test fun `the window shader comes in both sampler kinds`() {
        val oes = dev.nargarnd.xrbuddy.space.render.SpaceShaders.windowFragment(external = true)
        val flat = dev.nargarnd.xrbuddy.space.render.SpaceShaders.windowFragment(external = false)
        assertTrue(oes.contains("samplerExternalOES uTex") && oes.contains("GL_OES_EGL_image_external_essl3"))
        assertTrue(flat.contains("sampler2D uTex") && !flat.contains("#extension"))
    }

    @Test fun `a uniform in both stages of a program has one precision`() {
        // A vertex shader's floats are highp; a fragment shader that shares a uniform with it must be
        // too, or the link fails on the phone ("precision mismatch"), as the cursor's once did.
        val s = dev.nargarnd.xrbuddy.space.render.SpaceShaders
        val pairs = listOf(
            s.LINE_VERTEX to s.LINE_FRAGMENT,
            s.WINDOW_VERTEX to s.windowFragment(true),
            s.WINDOW_VERTEX to s.windowFragment(false),
            s.COPY_VERTEX to s.COPY_FRAGMENT,
            s.CURSOR_VERTEX to s.CURSOR_FRAGMENT,
        )
        val uniform = Regex("""uniform\s+\w+\s+(\w+)\s*;""")
        for ((vs, fs) in pairs) {
            val shared = uniform.findAll(vs).map { it.groupValues[1] }.toSet() intersect uniform.findAll(fs).map { it.groupValues[1] }.toSet()
            if (shared.isNotEmpty()) assertTrue("$shared needs a highp fragment shader", fs.contains("precision highp float;"))
        }
    }

    @Test fun `the reasons come in the plan's order`() {
        assertEquals("Start a session first", SpaceRules.unavailable(false, "imu", "sib", true, true, true))
        assertEquals("imu", SpaceRules.unavailable(true, "imu", "sib", true, true, true))
        assertEquals("sib", SpaceRules.unavailable(true, null, "sib", true, true, true))
        assertEquals("Turn off HUD first", SpaceRules.unavailable(true, null, null, true, true, true))
        assertEquals("Turn off the 3D desktop first", SpaceRules.unavailable(true, null, null, false, true, true))
        assertEquals("Stop the film first", SpaceRules.unavailable(true, null, null, false, false, true))
        assertNull(SpaceRules.unavailable(true, null, null, false, false, false))
    }

    @Test fun `the host follows whether the glasses display hosts apps`() {
        assertEquals(XrSpace.Host.Overlay, SpaceRules.host(glassesHostApps = false))
        assertEquals(XrSpace.Host.Activity, SpaceRules.host(glassesHostApps = true))
    }

    @Test fun `only a stop asked for or an unplug closes the space`() {
        assertTrue(SpaceRules.closesOnStop(userRequested = true, usbPresent = true))
        assertTrue(SpaceRules.closesOnStop(userRequested = false, usbPresent = false))
        assertFalse(SpaceRules.closesOnStop(userRequested = false, usbPresent = true))
    }
}
