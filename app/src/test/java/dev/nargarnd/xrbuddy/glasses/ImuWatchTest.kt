package dev.nargarnd.xrbuddy.glasses

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** #117: what the head tracking stream logs for a user's report: the figures, the warnings and the end. */
class ImuWatchTest {
    private val logged = ArrayList<String>()
    private val header = listOf("Host IMU stream: Test pid 0x0 (Gen2, V2 packet)", "  native DoF no: no DoF step")
    private val g = ImuAxes.STANDARD_GRAVITY

    private var figuresKept = 0

    private fun watch(hz: Int = 500, deviceClock: Boolean = true, checkAxes: Boolean = true) =
        ImuWatch(header, hz, deviceClock, checkAxes, log = { logged += it }, onFigures = { figuresKept++ })

    /** [seconds] of samples at [hz], at rest: gravity on ([ax], [ay], [az]) in m/s²; the glasses' clock runs [clock] times the phone's. */
    private fun feed(w: ImuWatch, seconds: Double, hz: Int = 500, ax: Float = 0f, ay: Float = g, az: Float = 0f, clock: Double = 1.0, from: Long = 0L, skipEvery: Int = 0): Long {
        val step = 1_000_000_000L / hz
        val n = (seconds * hz).toInt()
        for (i in 0..n) {
            if (skipEvery > 0 && i % skipEvery == skipEvery - 1) continue
            val arrived = from + i * step
            w.onSample((arrived * clock).toLong(), 0.001f, -0.002f, 0.003f, ax, ay, az, 36.5f, arrived)
        }
        return from + (n + 1) * step
    }

    private fun warnings() = logged.filter { "WARNING" in it }

    @Test fun `a good stream logs its figures after 2 s, with no warning`() {
        val w = watch()
        feed(w, 2.1)
        val first = logged.first { it.startsWith("Host IMU figures, first 2 s") }
        assertTrue(first, "500.0 Hz (asked 500)" in first)
        assertTrue(first, "lost 0 in 0 gap(s), out of order 0, clock restarts 0" in first)
        assertTrue(first, "glasses' clock x1.00000 of the phone's" in first)
        val third = logged.first { "accelerometer" in it && "gravity" in it }
        assertTrue(third, "accelerometer 1.000 g" in third)
        assertTrue(third, "gravity on (0.00, 1.00, 0.00)" in third && "0° from up" in third)
        assertTrue(third, "temperature 36.5 °C" in third && "magnetometer not seen" in third)
        assertEquals(emptyList<String>(), warnings())
    }

    @Test fun `each minute's figures are kept for the report, and the magnetometer shows once it is seen`() {
        val w = watch(hz = 60)
        w.sawMagnetometer()
        feed(w, 125.0, hz = 60)
        assertEquals(3, figuresKept) // the first 2 s, and two minutes
        assertTrue(w.report().any { it.startsWith("Host IMU figures, last 60 s") })
        assertTrue(w.report().any { "magnetometer present" in it })
    }

    @Test fun `a quiet minute is logged only each tenth time, so that the app's log keeps its other lines`() {
        val w = watch(hz = 60)
        feed(w, 2.0 + 60.0 * 21 + 5, hz = 60)
        assertEquals(1, logged.count { it.startsWith("Host IMU figures, first 2 s") })
        assertEquals(2, logged.count { it.startsWith("Host IMU figures, last 60 s") }) // the 10th and the 20th minute
        assertEquals(22, figuresKept)
    }

    @Test fun `a minute with something off is logged at once`() {
        val w = watch(hz = 60)
        val next = feed(w, 2.1, hz = 60)
        feed(w, 61.0, hz = 60, from = next, skipEvery = 600)
        val minute = logged.single { it.startsWith("Host IMU figures, last 60 s") }
        assertTrue(minute, Regex("lost [1-9]").containsMatchIn(minute))
    }

    @Test fun `lost samples and the glasses' clock rate are in the figures`() {
        val w = watch()
        feed(w, 2.1, clock = 1.001, skipEvery = 100)
        val first = logged.first { it.startsWith("Host IMU figures, first 2 s") }
        assertTrue(first, Regex("lost 1\\d in 1\\d gap\\(s\\)").containsMatchIn(first))
        assertTrue(first, "glasses' clock x1.00100 of the phone's" in first)
    }

    @Test fun `samples timed by the phone say so, and no lost samples are counted from their jitter`() {
        val w = watch(deviceClock = false)
        feed(w, 2.1, skipEvery = 50)
        assertTrue(logged.first(), "samples timed by the phone" in logged.first())
        assertFalse(logged.first(), "lost" in logged.first())
        w.end("asked to stop")
        assertFalse(logged.last(), "lost" in logged.last())
    }

    @Test fun `an accelerometer in metres per second squared is named`() {
        val w = watch()
        feed(w, 2.1, ay = g * g) // read as g when the glasses send m/s²
        val warning = warnings().single()
        assertTrue(warning, "reads 9.807 g" in warning && "is in m/s², not in g: wrong scaling in the model table" in warning)
    }

    @Test fun `another wrong size names the scaling or the layout`() {
        val w = watch()
        feed(w, 2.1, ay = g * 0.3f)
        assertTrue(warnings().single(), "wrong scaling or a wrong report layout" in warnings().single())
        logged.clear()
        val zero = watch()
        feed(zero, 2.1, ay = 0f)
        assertTrue(warnings().single(), "wrong report layout" in warnings().single())
    }

    @Test fun `gravity that is not up names the axis mapping`() {
        val w = watch()
        feed(w, 2.1, ax = g, ay = 0f)
        val warning = warnings().single()
        assertTrue(warning, "gravity is on (1.00, 0.00, 0.00), 90° from the app's up" in warning && "wrong axis mapping" in warning)
    }

    @Test fun `on a verified model gravity that is not up is no finding - the wearer may lie down`() {
        val w = watch(checkAxes = false)
        feed(w, 2.1, ax = g, ay = 0f)
        assertEquals(emptyList<String>(), warnings())
    }

    @Test fun `gravity near up is not warned about`() {
        val w = watch()
        feed(w, 2.1, ax = g * 0.5f, ay = g * 0.866f) // 30° off: the glasses on a nose that looks down
        assertEquals(emptyList<String>(), warnings())
    }

    @Test fun `a rate far from the one asked for is warned about`() {
        val w = watch(hz = 500)
        feed(w, 2.1, hz = 240)
        assertTrue(warnings().first(), "240 samples a second arrive, 500 were asked for" in warnings().first())
    }

    @Test fun `no sample at all is the finding`() {
        val w = watch()
        w.afterStart()
        assertTrue(warnings().single(), "no samples in the first 2 s" in warnings().single())
        logged.clear()
        val ok = watch()
        feed(ok, 0.5)
        ok.afterStart()
        assertEquals(emptyList<String>(), warnings())
    }

    @Test fun `the end gives the reason and the totals, once`() {
        val w = watch()
        feed(w, 3.0, skipEvery = 500)
        w.end("the link to the glasses closed: unplugged, or let go")
        w.end("asked to stop")
        val ends = logged.filter { it.startsWith("Host IMU ended") }
        assertEquals(1, ends.size)
        assertTrue(ends[0], "(the link to the glasses closed: unplugged, or let go): 1498 samples in all, 3 lost" in ends[0])
    }

    @Test fun `a clock that starts again is a restart, not samples out of order`() {
        val w = watch()
        val next = feed(w, 3.0)
        feed(w, 1.2, from = next, clock = 0.0001) // the glasses' time is back near zero
        w.end("asked to stop")
        assertTrue(logged.last(), "0 out of order, 1 clock restart(s)" in logged.last())
    }

    @Test fun `the report is the start, the last figures, the warnings and the end`() {
        val w = watch()
        assertEquals(header + "  no figures yet (0 samples)", w.report())
        feed(w, 2.1, ax = g, ay = 0f)
        w.end("asked to stop")
        val r = w.report()
        assertEquals(header, r.take(2))
        assertTrue(r.any { it.startsWith("Host IMU figures, first 2 s") })
        assertTrue(r.any { "WARNING" in it })
        assertTrue(r.last().startsWith("Host IMU ended (asked to stop)"))
        // The smoke test matches "Host IMU: <n> samples" for the diag's own line: no line here may look like it.
        assertFalse(r.any { Regex("Host IMU: [1-9][0-9]* samples").containsMatchIn(it) })
    }

    @Test fun `the checksums of both packet formats are checked`() {
        val v2 = ("10 00 09 73 38 00 99 12 b8 02 00 00 f8 52 80 00 bb 00 a0 12 7d bb 8a 2a da bb ed 59 2c 3c 00 00 " +
            "c0 bb 00 40 80 bf 00 80 18 3d 01 80 ee 42 67 66 1e 41 00 00 04 c1 88 09 00 88 1e 00 c0 11 00 00")
            .split(' ').map { it.toInt(16).toByte() }.toByteArray()
        assertTrue(HidLink.v2ChecksumOk(v2, v2.size)) // a real Beast report
        assertFalse(HidLink.v2ChecksumOk(v2.copyOf().also { it[30] = (it[30] + 1).toByte() }, v2.size))
        assertFalse(HidLink.v2ChecksumOk(v2, 20))
        val v1 = HidLink.buildV1(0x0307, ByteArray(46) { it.toByte() }).also { it[1] = 0xFC.toByte() }
        assertTrue(HidLink.v1ChecksumOk(v1, v1.size))
        assertFalse(HidLink.v1ChecksumOk(v1.copyOf().also { it[40] = 0 }, v1.size))
        assertFalse(HidLink.v1ChecksumOk(v1, 17))
    }
}
