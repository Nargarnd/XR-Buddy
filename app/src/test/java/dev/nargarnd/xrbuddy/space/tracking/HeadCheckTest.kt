package dev.nargarnd.xrbuddy.space.tracking

import dev.nargarnd.xrbuddy.glasses.ImuAxes
import dev.nargarnd.xrbuddy.glasses.VitureModel
import dev.nargarnd.xrbuddy.text.UiText
import dev.nargarnd.xrbuddy.texts.EnglishTexts
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** #118: Check head tracking, for the owner of a model nobody here has. */
class HeadCheckTest {
    @Before fun english() = EnglishTexts.install()
    private val g = 9.80665f
    private val quarter = (Math.PI / 2).toFloat()

    /** [seconds] lying still at [hz]: the gyroscope reads [bias], gravity is [ay] on the app's y. */
    private fun still(seconds: Double = 10.0, hz: Int = 500, ay: Float = g, bias: Float = 0.004f) = HeadCheck.Still().also { s ->
        val step = 1_000_000_000L / hz
        for (i in 0..(seconds * hz).toInt()) s.add(i * step, bias, -bias, bias, 0f, ay, 0f)
    }

    /** A turn of [rad] about each axis in a second and a half, then held, with the gyroscope's rest value [bias] on top. */
    private fun turn(rad: FloatArray, bias: FloatArray = FloatArray(3), hz: Int = 500): FloatArray {
        val t = HeadCheck.Turn(bias)
        val step = 1_000_000_000L / hz
        val moving = (1.5 * hz).toInt()
        for (i in 0..(4 * hz)) {
            val on = if (i in 1..moving) 1f else 0f
            t.add(i * step, bias[0] + on * rad[0] / 1.5f, bias[1] + on * rad[1] / 1.5f, bias[2] + on * rad[2] / 1.5f)
        }
        return t.degrees()
    }

    @Test fun `glasses lying still pass the still part`() {
        val lines = still().lines()
        assertEquals(4, lines.size)
        assertTrue(lines.toString(), lines.all { it.ok })
        assertEquals("5001 samples", lines[0].text.toString())
        assertEquals("500.0 samples a second (the 500 Hz rate)", lines[1].text.toString())
        assertEquals("accelerometer 1.000 g", lines[2].text.toString())
        assertTrue(lines[3].text.toString(), lines[3].text.toString().startsWith("gyroscope at rest 0.0040 -0.0040 0.0040 rad/s"))
    }

    @Test fun `a slower rate that the glasses offer passes, another does not`() {
        assertTrue(still(hz = 240).lines()[1].ok)
        assertTrue(still(hz = 60).lines()[1].ok)
        val odd = still(hz = 170).lines()[1]
        assertFalse(odd.ok)
        assertTrue(odd.text.toString(), "not one of the glasses' rates" in odd.text.toString())
    }

    @Test fun `no stream is one finding, and the rest is not measured`() {
        val lines = HeadCheck.Still().lines()
        assertEquals(4, lines.size)
        assertTrue(lines.none { it.ok })
        assertTrue(lines[0].text.toString(), "0 samples: too few" in lines[0].text.toString())
        assertEquals(listOf("rate: not measured", "accelerometer: not measured", "gyroscope at rest: not measured"), lines.drop(1).map { it.text.toString() })
    }

    @Test fun `a gap between two samples counts for a tenth of a second at most`() {
        // The stream stood still for 5 s in the middle of a move: that is not 5 s of turning.
        val t = HeadCheck.Turn(FloatArray(3))
        t.add(0L, 0f, 1f, 0f)
        t.add(5_000_000_000L, 0f, 1f, 0f)
        assertEquals(Math.toDegrees(0.1).toFloat(), t.degrees()[1], 0.01f)
    }

    @Test fun `an accelerometer in metres per second squared is named`() {
        val line = still(ay = g * g).lines()[2]
        assertFalse(line.ok)
        assertTrue(line.text.toString(), "accelerometer 9.807 g: this model sends m/s², not g" in line.text.toString())
        assertTrue(still(ay = g * 0.5f).lines()[2].text.toString(), "wrong units or a wrong report layout" in still(ay = g * 0.5f).lines()[2].text.toString())
    }

    @Test fun `a gyroscope that is not near zero at rest fails`() {
        val line = still(bias = 0.2f).lines()[3]
        assertFalse(line.ok)
        assertTrue(line.text.toString(), "not near zero" in line.text.toString())
    }

    @Test fun `each move is a positive turn about its own axis`() {
        assertEquals(1, HeadCheck.Move.TurnLeft.axis)  // about up
        assertEquals(0, HeadCheck.Move.LookUp.axis)    // about the right
        assertEquals(2, HeadCheck.Move.TiltLeft.axis)  // about the back
        HeadCheck.Move.entries.forEach { move ->
            val rad = FloatArray(3).also { it[move.axis] = quarter * 0.6f }
            val line = HeadCheck.judge(move, turn(rad))
            assertTrue(line.text.toString(), line.ok)
            assertTrue(line.text.toString(), "as expected (+${"xyz"[move.axis]})" in line.text.toString())
        }
    }

    @Test fun `the gyroscope's rest value is taken off a move`() {
        val bias = floatArrayOf(0.02f, -0.03f, 0.01f)
        val deg = turn(floatArrayOf(0f, quarter, 0f), bias)
        assertArrayEquals(floatArrayOf(0f, 90f, 0f), deg, 0.5f)
    }

    @Test fun `the right axis the wrong way names the sign`() {
        val line = HeadCheck.judge(HeadCheck.Move.TurnLeft, turn(floatArrayOf(0f, -quarter, 0f)))
        assertFalse(line.ok)
        assertTrue(line.text.toString(), "The right axis, the wrong way: the sign of y is wrong in the model table (expected +y)" in line.text.toString())
    }

    @Test fun `another axis is named with what it means`() {
        val line = HeadCheck.judge(HeadCheck.Move.TurnLeft, turn(floatArrayOf(-quarter, 0f, 0f)))
        assertFalse(line.ok)
        assertTrue(line.text.toString(), "It turned about -x (look up), expected +y: the axes are wrong in the model table" in line.text.toString())
    }

    /** The debug fault of #117 (`imu_fault:axes`): the Beast read a quarter turn about z off. */
    @Test fun `the Beast read with turned axes fails the turn and the look, and names them`() {
        val beast = VitureModel.of(0x1201)!!.imu!!
        val turned = beast.copy(axes = ImuAxes(beast.axes.y, -beast.axes.x, beast.axes.z))
        // A turn to the left as the Beast's sensor gives it: a negative rate about the sensor's y.
        fun app(sensor: FloatArray): FloatArray {
            var out = FloatArray(3)
            turned.deliver(floatArrayOf(sensor[0], sensor[1], sensor[2], 0f, -1f, 0f, 0f, 0f, 0f, 30f), 0L, 0L, 0L) { _, gx, gy, gz, _, _, _, _, _, _ -> out = floatArrayOf(gx, gy, gz) }
            return out
        }
        val left = HeadCheck.judge(HeadCheck.Move.TurnLeft, turn(app(floatArrayOf(0f, -quarter, 0f))))
        assertFalse(left.text.toString(), left.ok)
        assertTrue(left.text.toString(), "It turned about +x (look up), expected +y" in left.text.toString())
        // The tilt is about z, which the fault leaves alone.
        val tilt = HeadCheck.judge(HeadCheck.Move.TiltLeft, turn(app(floatArrayOf(0f, 0f, -quarter))))
        assertTrue(tilt.text.toString(), tilt.ok)
    }

    @Test fun `no move, and a move no head can make`() {
        val none = HeadCheck.judge(HeadCheck.Move.LookUp, turn(floatArrayOf(0.05f, 0f, 0f)))
        assertFalse(none.ok)
        assertTrue(none.text.toString(), "net turn under 15° (x +3°, y +0°, z +0°)" in none.text.toString()) // whole degrees, and no "-0"
        // A gyroscope in deg/s read as rad/s: a 30° look up reads 57 times too large.
        val degrees = HeadCheck.judge(HeadCheck.Move.LookUp, turn(floatArrayOf(30f, 0f, 0f)))
        assertFalse(degrees.ok)
        assertTrue(degrees.text.toString(), "more than a head can turn: the gyroscope is in another unit" in degrees.text.toString())
    }

    @Test fun `the summary says passed or how many checks failed`() {
        val ok = HeadCheck.Line(true, UiText.plain("fine"))
        val bad = HeadCheck.Line(false, UiText.plain("wrong"))
        assertEquals(listOf("Check head tracking on Pro: PASSED", "  ok   fine", "  ok   fine"), HeadCheck.summary("Pro", listOf(ok), listOf(ok)))
        val failed = HeadCheck.summary("Pro", listOf(ok, bad), listOf(bad))
        assertEquals("Check head tracking on Pro: FAILED (2 of 3 checks)", failed[0])
        assertEquals("  FAIL wrong", failed[2])
        assertEquals(listOf("Check head tracking on Pro: not run"), HeadCheck.summary("Pro", emptyList(), emptyList()))
    }
}
