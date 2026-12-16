package dev.nargarnd.xrbuddy.space

import dev.nargarnd.xrbuddy.space.tracking.StartCheck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class StartCheckTest {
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
        assertTrue(v is StartCheck.Verdict.Failed && v.reason.contains("not 1 g"))
    }

    @Test fun `gravity pointing down fails`() {
        val v = run(0f, -g, 0f)
        assertTrue(v is StartCheck.Verdict.Failed && v.reason.contains("Put the glasses on"))
    }

    @Test fun `a clock at twice the phone's rate fails`() {
        val v = run(0f, g, 0f, clock = 2.0)
        assertTrue(v is StartCheck.Verdict.Failed && v.reason.contains("clock"))
    }

    @Test fun `the diag's faults make a good stream fail`() {
        assertTrue(run(0f, g, 0f, fault = StartCheck.Fault.Scale) is StartCheck.Verdict.Failed)
        assertTrue(run(0f, g, 0f, fault = StartCheck.Fault.Axes) is StartCheck.Verdict.Failed)
        assertTrue(run(0f, g, 0f, fault = StartCheck.Fault.Clock) is StartCheck.Verdict.Failed)
    }
}
