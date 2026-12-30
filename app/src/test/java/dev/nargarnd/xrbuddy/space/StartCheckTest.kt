package dev.nargarnd.xrbuddy.space

import dev.nargarnd.xrbuddy.space.tracking.StartCheck
import dev.nargarnd.xrbuddy.text.Texts
import dev.nargarnd.xrbuddy.texts.EnglishTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

class StartCheckTest {
    @Before fun english() = EnglishTexts.install()
    private val g = 9.80665f

    /** 500 Hz for [seconds]: the accelerometer at [ax], [ay], [az], the glasses' clock at [clock] times the phone's. */
    private fun run(ax: Float, ay: Float, az: Float, seconds: Double = 1.2, clock: Double = 1.0, fault: StartCheck.Fault? = null): StartCheck.Verdict {
        val c = StartCheck().also { it.fault = fault }
        val n = (seconds * 500).toInt()
        for (i in 0 until n) {
            val phone = 1_000_000_000L + i * 2_000_000L
            c.add((5_000_000_000L + i * 2_000_000L * clock).toLong(), ax, ay, az, phone)
        }
        return c.verdict()
    }

    @Test fun `glasses worn level pass`() = assertTrue(run(0.1f, g, -0.2f) is StartCheck.Verdict.Passed)

    @Test fun `a head looking well down still passes`() {
        val a = Math.toRadians(60.0)
        assertTrue(run(0f, (g * cos(a)).toFloat(), (g * sin(a)).toFloat()) is StartCheck.Verdict.Passed)
    }

    @Test fun `glasses lying lenses down on a table pass`() = assertTrue(run(0f, 0f, g) is StartCheck.Verdict.Passed)

    @Test fun `less than a second of samples has no verdict yet`() = assertEquals(StartCheck.Verdict.Pending, run(0f, g, 0f, seconds = 0.5))

    @Test fun `a wrong scaling fails`() {
        val v = run(0f, g * 2, 0f)
        assertTrue(v is StartCheck.Verdict.Failed && v.reason.toString().contains("not 1 g"))
    }

    @Test fun `gravity pointing down fails`() {
        val v = run(0f, -g, 0f)
        assertTrue(v is StartCheck.Verdict.Failed && v.reason.toString().contains("Put the glasses on"))
    }

    /** #195: about 1 g, 150° from up, as on a worn Beast whose sensor is turned: the check that finds the axes is named. */
    @Test fun `gravity the wrong way at 1 g names Check head tracking`() {
        val a = Math.toRadians(150.0)
        val v = run(0f, (g * cos(a)).toFloat(), (g * sin(a)).toFloat())
        assertTrue(v.toString(), v is StartCheck.Verdict.Failed && "150° from up" in v.reason.toString() && "Settings › Diagnostics & logs › Check head tracking" in v.reason.toString())
        // The wrong size keeps its own message.
        val scale = run(0f, -g * 2, 0f)
        assertTrue(scale.toString(), scale is StartCheck.Verdict.Failed && "not 1 g" in scale.reason.toString() && "Check head tracking" !in scale.reason.toString())
    }

    @Test fun `a clock at twice the phone's rate fails`() {
        val v = run(0f, g, 0f, clock = 2.0)
        assertTrue(v is StartCheck.Verdict.Failed && v.reason.toString().contains("clock"))
    }

    @Test fun `the diag's faults make a good stream fail`() {
        assertTrue(run(0f, g, 0f, fault = StartCheck.Fault.Scale) is StartCheck.Verdict.Failed)
        assertTrue(run(0f, g, 0f, fault = StartCheck.Fault.Axes) is StartCheck.Verdict.Failed)
        assertTrue(run(0f, g, 0f, fault = StartCheck.Fault.Clock) is StartCheck.Verdict.Failed)
    }

    @Test fun `the tilt limit is 100 degrees from up`() {
        fun at(deg: Double) = Math.toRadians(deg).let { run(0f, (g * cos(it)).toFloat(), (g * sin(it)).toFloat()) }
        // Lying on one side and looking a little down, as on a sofa.
        assertTrue(at(95.0) is StartCheck.Verdict.Passed)
        assertTrue(at(105.0) is StartCheck.Verdict.Failed)
    }

    @Test fun `a restart judges only what comes after it`() {
        val c = StartCheck()
        var t = 5_000_000_000L; var phone = 1_000_000_000L
        fun feed(ay: Float, samples: Int) = repeat(samples) { c.add(t, 0f, ay, 0f, phone); t += 2_000_000L; phone += 2_000_000L }
        feed(-g, 600) // upside down on a table while calibration had the tracker
        assertTrue(c.verdict() is StartCheck.Verdict.Failed)
        c.restart(null)
        assertEquals(StartCheck.Verdict.Pending, c.verdict())
        feed(g, 600) // worn
        assertTrue(c.verdict() is StartCheck.Verdict.Passed)
    }

    @Test fun `a clock that restarts in the window starts the window again`() {
        val c = StartCheck()
        var phone = 1_000_000_000L
        repeat(300) { i -> c.add(9_000_000_000L + i * 2_000_000L, 0f, g, 0f, phone); phone += 2_000_000L }
        // The glasses' clock starts from 0 again; a ratio over the jump would be negative.
        repeat(600) { i -> c.add(i * 2_000_000L, 0f, g, 0f, phone); phone += 2_000_000L }
        val v = c.verdict()
        assertTrue("$v", v is StartCheck.Verdict.Passed)
    }

    /** The screen follows the user's language, the log keeps the point (#226). */
    @Test fun `a reason's number follows the language it is shown in`() {
        val reason = (run(0f, g, 0f, fault = StartCheck.Fault.Scale) as StartCheck.Verdict.Failed).reason
        val spanish = object : Texts by EnglishTexts {
            override fun string(id: Int, args: Array<Any>) = String.format(Locale.forLanguageTag("es"), "%1$.2f g", *args)
        }
        assertEquals("2,00 g", reason.text(spanish))
        assertTrue(reason.toString(), "reads 2.00 g" in reason.toString())
    }
}
