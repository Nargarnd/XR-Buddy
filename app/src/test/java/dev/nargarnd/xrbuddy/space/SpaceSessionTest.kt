package dev.nargarnd.xrbuddy.space

import dev.nargarnd.xrbuddy.space.render.SpaceCamera
import dev.nargarnd.xrbuddy.space.render.SpaceChromeAtlas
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
        setLens(50f, 1920, 1200)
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

    @Test fun `the Beast's 50 degree diagonal gives about 43 by 28 degrees`() {
        val c = camera()
        assertEquals(43.2, Math.toDegrees(2 * kotlin.math.atan(c.tanHalfH.toDouble())), 0.2)
        assertEquals(27.8, Math.toDegrees(2 * kotlin.math.atan(c.tanHalfV.toDouble())), 0.2)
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
        assertEquals(2428f, c.pxPerRad, 5f)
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

    /** Like [cornerPx], for a rectangle moved in its plane or tilted. */
    private fun partPx(c: SpaceCamera, pitch: Float, w: Float, h: Float, cx: Float, cy: Float, offsetY: Float = 0f, tilt: Float = 0f): FloatArray {
        val m = FloatArray(16)
        c.windowMatrix(0f, pitch, w, h, m, offsetYPx = offsetY, tiltDeg = tilt)
        assertTrue(SpaceCamera.projectWith(m, cx, cy, 0f, 1f, p))
        return floatArrayOf(p[0] * c.width / 2f, p[1] * c.height / 2f)
    }

    @Test fun `a handle bar is 12 pixels under its window, in the window's plane`() {
        val c = camera()
        val bar = SpaceChromeAtlas.BAR
        val below = 900f / 2f + SpaceChromeAtlas.BAR_GAP_PX + bar.height / 2f
        val top = partPx(c, 0f, bar.width.toFloat(), bar.height.toFloat(), 1f, 1f, offsetY = -below)
        assertEquals(-450f - 12f, top[1], 0.05f)
        assertEquals(bar.width / 2f, top[0], 0.05f)
        // Half the width of a 1600-pixel window (the plan, 4.2).
        assertEquals(800, bar.width)
    }

    @Test fun `the dock leans back, under the handle bars, in view at a look down`() {
        val c = camera()
        val d = SpaceChromeAtlas.DOCK
        val w = d.width.toFloat(); val h = d.height.toFloat(); val pitch = SpaceChromeAtlas.DOCK_PITCH_DEG
        val centre = partPx(c, pitch, w, h, 0f, 0f, tilt = SpaceChromeAtlas.DOCK_TILT_DEG)
        val flatTop = partPx(c, pitch, w, h, 0f, 1f)
        val top = partPx(c, pitch, w, h, 0f, 1f, tilt = SpaceChromeAtlas.DOCK_TILT_DEG)
        val bottom = partPx(c, pitch, w, h, 0f, -1f, tilt = SpaceChromeAtlas.DOCK_TILT_DEG)
        // Its top goes away from the wearer: it looks shorter than flat.
        assertTrue(top[1] - centre[1] < flatTop[1] - centre[1])
        // Its top is under the handle bar of a window straight ahead at scale 1.
        val bar = SpaceChromeAtlas.BAR
        val barBottom = -(900f / 2f + SpaceChromeAtlas.BAR_GAP_PX + bar.height)
        assertTrue("dock top at ${top[1]}, bar bottom at $barBottom", top[1] < barBottom)
        // Looking 10 degrees down, all of it is on the picture (1200 pixels tall).
        val down = camera(pitchDeg = -10f)
        val t = partPx(down, pitch, w, h, 1f, 1f, tilt = SpaceChromeAtlas.DOCK_TILT_DEG)
        val b = partPx(down, pitch, w, h, -1f, -1f, tilt = SpaceChromeAtlas.DOCK_TILT_DEG)
        assertTrue("dock at ${b[1]}..${t[1]}", b[1] > -600f && t[1] < 600f && b[0] > -960f && t[0] < 960f)
    }

    @Test fun `the status line is fixed on the picture`() {
        val c = camera(yawDeg = 30f, pitchDeg = 10f)
        val m = FloatArray(16)
        c.screenMatrix(40f, 36f, 520f, 40f, m)
        assertTrue(SpaceCamera.projectWith(m, -1f, 1f, 0f, 1f, p))
        // Its top-left corner, in pixels from the picture's top-left corner.
        assertEquals(40f, (p[0] + 1f) / 2f * c.width, 0.01f)
        assertEquals(36f, (1f - p[1]) / 2f * c.height, 0.01f)
    }

    @Test fun `the controls' parts fit their texture and do not overlap`() {
        val parts = SpaceChromeAtlas.PARTS
        for (a in parts) {
            assertTrue(a.x >= 0 && a.y >= 0 && a.x + a.width <= SpaceChromeAtlas.WIDTH && a.y + a.height <= SpaceChromeAtlas.HEIGHT)
            for (b in parts) if (a !== b) {
                val apart = a.x + a.width <= b.x || b.x + b.width <= a.x || a.y + a.height <= b.y || b.y + b.height <= a.y
                assertTrue("$a and $b overlap", apart)
            }
        }
        // The texture's rows start at the bottom: the top part's rectangle ends at 1.
        val uv = FloatArray(4)
        SpaceChromeAtlas.STATUS.uvRect(uv)
        assertEquals(1f, uv[1] + uv[3], 1e-6f)
        assertEquals(1f, uv[2], 1e-6f)
    }

    @Test fun `the roll offset turns the picture about the line of sight whichever way the head looks`() {
        // Glasses that sit tilted: with the head turned 90 degrees left, the point straight ahead of
        // it stays at the centre, and the horizon tilts as it does looking straight ahead.
        for (headYaw in listOf(0f, 90f, 180f)) {
            val c = camera(yawDeg = headYaw)
            val q = FloatArray(4)
            Quat.fromAxisAngle(0f, 1f, 0f, Math.toRadians(headYaw.toDouble()).toFloat(), q)
            c.setPose(q, rollOffsetDeg = 5f)
            val centre = projected(c, headYaw, 0f)!!
            assertEquals("centre at yaw $headYaw", 0f, centre[1] * c.height / 2f, 0.01f)
            val right = projected(c, headYaw - 10f, 0f)!!
            val tilt = Math.toDegrees(kotlin.math.atan2((right[1] * c.height / 2f).toDouble(), (right[0] * c.width / 2f).toDouble()))
            assertEquals("tilt at yaw $headYaw", -5.0, tilt, 0.5)
        }
    }

    @Test fun `the shaders that sample a window's texture are highp`() {
        // At mediump (FP16) a coordinate in a 1600-pixel texture rounds to whole texels.
        val s = dev.nargarnd.xrbuddy.space.render.SpaceShaders
        for (fs in listOf(s.windowFragment(true), s.windowFragment(false), s.COPY_FRAGMENT)) {
            assertTrue(fs.contains("precision highp float;") && !fs.contains("precision mediump"))
        }
    }

    @Test fun `the angle between two head poses is exact for a tremble`() {
        fun yaw(deg: Double) = FloatArray(4).also { Quat.fromAxisAngle(0f, 1f, 0f, Math.toRadians(deg).toFloat(), it) }
        val base = FloatArray(4); val q = FloatArray(4)
        Quat.fromAxisAngle(1f, 0f, 0f, Math.toRadians(12.0).toFloat(), base)
        // 0.01 degrees, about a third of a pixel on the Beast: acos of the dot product reads 0 or 0.03.
        Quat.mul(base, yaw(0.01), q)
        assertEquals(0.01f, SpaceCamera.angleDeg(base, q), 2e-4f)
        assertEquals(0f, SpaceCamera.angleDeg(q, q), 1e-6f)
        Quat.mul(base, yaw(30.0), q)
        assertEquals(30f, SpaceCamera.angleDeg(base, q), 1e-3f)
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

    @Test fun `Glasses Home's entry says what a tap would do`() {
        fun e(open: Boolean = false, shown: Boolean = false, windows: Int = 0, starting: Boolean = false, why: String? = null, restore: Boolean = true, stored: Int = 0) =
            SpaceRules.entry(open, shown, windows, starting, why, restore, stored)
        assertEquals(SpaceEntryState.Running(2), e(open = true, shown = true, windows = 2))
        // Open with its host gone for a restart: no tap that does nothing.
        assertEquals(SpaceEntryState.Unavailable("XR Space is coming back"), e(open = true, shown = false, windows = 2))
        assertEquals(SpaceEntryState.Unavailable("The session is starting"), e(starting = true, why = "Start a session first"))
        assertEquals(SpaceEntryState.Unavailable("Turn off HUD first"), e(why = "Turn off HUD first", stored = 3))
        assertEquals(SpaceEntryState.Ready(3), e(stored = 3))
        // Restore last space off: nothing comes back with it.
        assertEquals(SpaceEntryState.Ready(0), e(restore = false, stored = 3))
        // Windows kept since an Exit come back whatever Restore last space says.
        assertEquals(SpaceEntryState.Ready(2), SpaceRules.entry(false, false, 2, false, null, restore = false, stored = 5, kept = 2))
        assertEquals(SpaceEntryState.Unavailable("Turn off HUD first"), SpaceRules.entry(false, false, 2, false, "Turn off HUD first", true, 0, kept = 2))
        // Why the last open was refused (#101) goes with Ready; a reason the space is unavailable wins.
        assertEquals(SpaceEntryState.Ready(3, "Didn't open: x"), SpaceRules.entry(false, false, 0, false, null, true, 3, refused = "Didn't open: x"))
        assertEquals(SpaceEntryState.Unavailable("Turn off HUD first"), SpaceRules.entry(false, false, 0, false, "Turn off HUD first", true, 3, refused = "Didn't open: x"))
    }

    @Test fun `the lead follows the display's rate`() {
        // Galaxy Tab S8 with the Beast (#100): space:mtp p50 about 25 ms at 120 Hz, 40 ms at 60 Hz.
        assertEquals(25.0, SpaceRules.leadNs(120f) / 1e6, 0.1)
        assertEquals(40.0, SpaceRules.leadNs(60f) / 1e6, 0.1)
        assertEquals(30.0, SpaceRules.leadNs(90f) / 1e6, 0.1)
        // A rate the display does not give: held to 30..240 Hz, not a lead of seconds or of none.
        assertEquals(SpaceRules.leadNs(30f), SpaceRules.leadNs(0f))
        assertEquals(SpaceRules.leadNs(240f), SpaceRules.leadNs(1000f))
    }

    /** #102: the glasses' button puts them in 3D SBS under the space. */
    @Test fun `an open on 3D SBS goes back to 2D once`() {
        assertEquals(SpaceRules.On3D.Open, SpaceRules.on3D(sbs = false, askedAlready = false))
        assertEquals(SpaceRules.On3D.Open, SpaceRules.on3D(sbs = false, askedAlready = true))
        assertEquals(SpaceRules.On3D.BackTo2D, SpaceRules.on3D(sbs = true, askedAlready = false))
        // Still in 3D after the switch was asked: no loop of re-plugs.
        assertEquals(SpaceRules.On3D.GiveUp, SpaceRules.on3D(sbs = true, askedAlready = true))
    }

    /** #133: the dock's settings button. */
    @Test fun `the dock's settings button opens nothing on a locked phone, and says why`() {
        assertNull(SpaceRules.settingsRefusal(locked = false, keyguard = false))
        // Lock phone: the unlock is the trackpad's (hold Volume Down), as its own screen says.
        assertEquals("Unlock the phone to see the settings (hold Volume Down)", SpaceRules.settingsRefusal(locked = true, keyguard = false))
        assertEquals(SpaceRules.SETTINGS_LOCKED, SpaceRules.settingsRefusal(locked = true, keyguard = true))
        // Android's lock screen: Volume Down does not open it.
        assertEquals("Unlock the phone to see the settings", SpaceRules.settingsRefusal(locked = false, keyguard = true))
    }

    @Test fun `the dock's settings button opens one page, above the trackpad`() {
        val open = SpaceRules::settingsOpen
        // The trackpad, another app or the main screen in front: the trackpad comes first, the page above it.
        assertEquals(SpaceRules.SettingsOpen.AboveTrackpad, open(false, false, false))
        // A screen above the trackpad shows (the page itself, or the calibration): it takes the request.
        assertEquals(SpaceRules.SettingsOpen.InShownScreen, open(false, false, true))
        // Locked: nothing opens, whatever is in front (a screen over the trackpad would end Lock phone).
        assertEquals(SpaceRules.SettingsOpen.Refused(SpaceRules.SETTINGS_LOCKED), open(true, false, false))
        assertEquals(SpaceRules.SettingsOpen.Refused(SpaceRules.SETTINGS_LOCKED), open(true, false, true))
        assertEquals(SpaceRules.SettingsOpen.Refused(SpaceRules.SETTINGS_KEYGUARD), open(false, true, false))
    }

    /** #116: XR Space opens on a model whose head tracking is not verified, and its entry says so. */
    @Test fun `a Ready entry says when the model's head tracking is not verified`() {
        assertEquals("Ready", SpaceRules.readyStatus(0, unverified = false))
        assertEquals("Ready · last space: 1 window", SpaceRules.readyStatus(1, unverified = false))
        assertEquals("Ready · last space: 3 windows", SpaceRules.readyStatus(3, unverified = false))
        assertEquals("Ready · head tracking not verified on these glasses", SpaceRules.readyStatus(0, unverified = true))
        assertEquals("Ready · head tracking not verified on these glasses · last space: 2 windows", SpaceRules.readyStatus(2, unverified = true))
    }
}
