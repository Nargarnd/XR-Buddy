package dev.nargarnd.xrbuddy.space.tracking

import dev.nargarnd.xrbuddy.glasses.HostImuAxes
import dev.nargarnd.xrbuddy.glasses.ImuAxes
import dev.nargarnd.xrbuddy.glasses.ImuAxesStore
import dev.nargarnd.xrbuddy.glasses.VitureModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** The axes that Check head tracking's moves give (#195). */
class ImuAxesFitTest {
    private val beast = VitureModel.of(0x1201)!!.imu!!.axes

    /** The user's Beast of #195: its sensor turned 180° about the forward axis against ours (x and y reversed). */
    private val turnedBeast = ImuAxes(-1, 2, -3)

    /** The app's [v] as the sensor of glasses whose true axes are [truth] gives it. */
    private fun sensor(truth: ImuAxes, v: FloatArray): FloatArray {
        val s = FloatArray(3)
        for (i in 0..2) { val a = truth.axis(i); s[abs(a) - 1] = if (a < 0) -v[i] else v[i] }
        return s
    }

    /** [s] read with [read]. */
    private fun read(read: ImuAxes, s: FloatArray) = floatArrayOf(read.x(s[0], s[1], s[2]), read.y(s[0], s[1], s[2]), read.z(s[0], s[1], s[2]))

    /**
     * The three moves on glasses whose true axes are [truth], read with [with]: a turn left of 80°,
     * a look up of 40° and a tilt left of 30°, each with a little of the other axes.
     */
    private fun moves(truth: ImuAxes, with: ImuAxes, tiltSign: Float = 1f, lookAbout: Int = 0, turnSign: Float = 1f, lookSign: Float = 1f): Map<HeadCheck.Move, FloatArray> {
        fun move(v: FloatArray) = read(with, sensor(truth, v))
        val look = FloatArray(3).also { it[lookAbout] = 40f * lookSign; it[(lookAbout + 1) % 3] += 4f }
        return mapOf(
            HeadCheck.Move.TurnLeft to move(floatArrayOf(5f, 80f * turnSign, -3f)),
            HeadCheck.Move.LookUp to move(look),
            HeadCheck.Move.TiltLeft to move(floatArrayOf(2f, -6f, 30f * tiltSign)),
        )
    }

    /** Gravity as the still part reads it on glasses whose true axes are [truth], lying as worn, read with [with]. */
    private fun up(truth: ImuAxes, with: ImuAxes) = read(with, sensor(truth, floatArrayOf(0f, 9.8f, 0f)))

    private fun found(r: ImuAxesFit.Result): ImuAxes = (r as? ImuAxesFit.Result.Found)?.axes ?: throw AssertionError("not found: $r")

    @Test fun `our Beast gives the model's axes`() {
        assertEquals(ImuAxes(1, -2, -3), beast)
        assertEquals(beast, found(ImuAxesFit.fit(beast, moves(beast, beast), up(beast, beast))))
    }

    @Test fun `the turned Beast of 195 fails turn and look up, passes tilt, and gives x and y reversed`() {
        val m = moves(turnedBeast, beast)
        assertFalse(HeadCheck.judge(HeadCheck.Move.TurnLeft, m.getValue(HeadCheck.Move.TurnLeft)).ok)
        assertFalse(HeadCheck.judge(HeadCheck.Move.LookUp, m.getValue(HeadCheck.Move.LookUp)).ok)
        assertTrue(HeadCheck.judge(HeadCheck.Move.TiltLeft, m.getValue(HeadCheck.Move.TiltLeft)).ok)
        assertEquals(turnedBeast, found(ImuAxesFit.fit(beast, m, up(turnedBeast, beast))))
    }

    @Test fun `with the found axes stored, the moves give them again`() {
        val m = moves(turnedBeast, turnedBeast)
        HeadCheck.Move.entries.forEach { assertTrue(HeadCheck.judge(it, m.getValue(it)).ok) }
        assertEquals(turnedBeast, found(ImuAxesFit.fit(turnedBeast, m, up(turnedBeast, turnedBeast))))
    }

    @Test fun `every rotation is found, whatever axes the moves were read with`() {
        val all = ArrayList<ImuAxes>()
        for (x in -3..3) for (y in -3..3) for (z in -3..3) ImuAxes.orNull(x, y, z)?.let { all += it }
        assertEquals(24, all.size)
        for (truth in all) for (with in all) assertEquals("$truth read with $with", truth, found(ImuAxesFit.fit(with, moves(truth, with), up(truth, with))))
    }

    @Test fun `a move made the wrong way gives a mirror, and no axes`() {
        val r = ImuAxesFit.fit(beast, moves(beast, beast, tiltSign = -1f), up(beast, beast))
        assertTrue(r.toString(), r is ImuAxesFit.Result.NotFound && "mirror" in r.reason)
    }

    @Test fun `two moves about one axis give no axes`() {
        val r = ImuAxesFit.fit(beast, moves(beast, beast, lookAbout = 1), up(beast, beast))
        assertTrue(r.toString(), r is ImuAxesFit.Result.NotFound && "same axis" in r.reason)
    }

    @Test fun `a mixed move, a small one and a missing one give no axes`() {
        val good = moves(beast, beast)
        val mixed = ImuAxesFit.fit(beast, good + (HeadCheck.Move.LookUp to floatArrayOf(40f, 30f, 0f)), up(beast, beast))
        assertTrue(mixed.toString(), mixed is ImuAxesFit.Result.NotFound && "two axes at once" in mixed.reason)
        val small = ImuAxesFit.fit(beast, good + (HeadCheck.Move.LookUp to floatArrayOf(5f, 0f, 0f)), up(beast, beast))
        assertTrue(small.toString(), small is ImuAxesFit.Result.NotFound && "no turn seen" in small.reason)
        val missing = ImuAxesFit.fit(beast, good - HeadCheck.Move.TiltLeft, up(beast, beast))
        assertTrue(missing.toString(), missing is ImuAxesFit.Result.NotFound && "not made" in missing.reason)
    }

    /** The review of #195: a turn right and a look down on a normal unit also give a rotation, the #195 one. Gravity tells. */
    @Test fun `two moves made the wrong way on our Beast give no axes, as gravity is not up with them`() {
        val wrong = moves(beast, beast, turnSign = -1f, lookSign = -1f)
        val r = ImuAxesFit.fit(beast, wrong, up(beast, beast))
        assertTrue(r.toString(), r is ImuAxesFit.Result.NotFound && "do not agree with gravity" in r.reason && "180°" in r.reason)
    }

    @Test fun `the turned Beast reads gravity down with the model's axes, and its found axes put it back up`() {
        val g = up(turnedBeast, beast)
        assertTrue(g.joinToString(), g[1] < -9f) // 180° from up, as XR Space's start check saw it
        assertEquals(turnedBeast, found(ImuAxesFit.fit(beast, moves(turnedBeast, beast), g)))
        // A still part with no accelerometer gives no axes.
        val none = ImuAxesFit.fit(beast, moves(turnedBeast, beast), FloatArray(3))
        assertTrue(none.toString(), none is ImuAxesFit.Result.NotFound && "read nothing" in none.reason)
    }

    @Test fun `the offer is made only for other axes, and stored ones can go`() {        val standard = HostImuAxes(beast, null, beast)
        val same = HeadCheckRunner.Axes(standard, ImuAxesFit.Result.Found(beast))
        assertNull(same.offer)
        assertFalse(same.canReset)
        val turned = HeadCheckRunner.Axes(standard, ImuAxesFit.Result.Found(turnedBeast))
        assertEquals(turnedBeast, turned.offer)
        val stored = HeadCheckRunner.Axes(HostImuAxes(beast, turnedBeast, turnedBeast), ImuAxesFit.Result.Found(turnedBeast))
        assertNull(stored.offer)
        assertTrue(stored.canReset)
        assertNull(HeadCheckRunner.Axes(standard, ImuAxesFit.Result.NotFound("x")).offer)
        assertFalse(turned.offerIsStandard)
        // Wrong axes stored (diag axes:set): the moves give the model's, and only going back applies.
        val wrongStored = HeadCheckRunner.Axes(HostImuAxes(beast, turnedBeast, turnedBeast), ImuAxesFit.Result.Found(beast))
        assertEquals(beast, wrongStored.offer)
        assertTrue(wrongStored.offerIsStandard)
        assertTrue(wrongStored.canReset)
    }

    @Test fun `axes are written and read back, and a pair's entry holds no serial`() {
        assertEquals("1,-2,-3", beast.encode())
        assertEquals("(1, -2, -3)", beast.text)
        assertEquals(beast, ImuAxes.parse(beast.encode()))
        assertEquals(turnedBeast, ImuAxes.parse("(-1, 2, -3)"))
        assertNull(ImuAxes.parse("1,2,-3")) // a mirror
        assertNull(ImuAxes.parse("1,1,3"))
        assertNull(ImuAxes.parse("1,2"))
        assertNull(ImuAxes.parse("a,b,c"))
        assertNull(ImuAxes.parse(null))
        assertEquals("0x1201:abc", ImuAxesStore.key(0x1201, "abc"))
        assertEquals("0x1211:no-serial", ImuAxesStore.key(0x1211, ""))
    }

    @Test fun `the description says which axes are in use and whether they are stored`() {
        assertEquals("(1, -2, -3), the model's; none stored for these glasses", HostImuAxes(beast, null, beast).describe())
        assertEquals("(-1, 2, -3), stored for these glasses (the model's: (1, -2, -3))", HostImuAxes(beast, turnedBeast, turnedBeast).describe())
        assertTrue(HostImuAxes(beast, turnedBeast, beast).describe().endsWith("; the samples are read with (1, -2, -3) now"))
    }
}
