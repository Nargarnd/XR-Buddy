package dev.nargarnd.xrbuddy.glasses

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The raw IMU stream of Gen2 glasses over HID: recognising and decoding its reports, and the run's figures. */
class ImuStreamTest {

    /** A raw report as a Beast (fw 20.0.01.026) sent it at 500 Hz, lying still: 64 bytes, id 0x7309. */
    private val report = bytes(
        "10 00 09 73 38 00 99 12 b8 02 00 00 f8 52 80 00 bb 00 a0 12 7d bb 8a 2a da bb ed 59 2c 3c 00 00 " +
            "c0 bb 00 40 80 bf 00 80 18 3d 01 80 ee 42 67 66 1e 41 00 00 04 c1 88 09 00 88 1e 00 c0 11 00 00"
    )

    private fun bytes(hex: String) = hex.split(' ').map { it.toInt(16).toByte() }.toByteArray()

    private fun withId(id: Int) = report.copyOf().also { it[2] = id.toByte(); it[3] = (id shr 8).toByte() }

    @Test fun aRawReportDecodesToTheValuesTheSdkGave() {
        val out = FloatArray(HidLink.RAW_VALUES)
        val times = LongArray(2)
        assertTrue(HidLink.decodeRaw(report, report.size, out, times))
        // Gyro (rad/s) near zero, gravity on -Y in g, the magnetometer, 187 x 0.2 degrees C.
        assertEquals(-0.00386f, out[0], 1e-5f)
        assertEquals(-0.00666f, out[1], 1e-5f)
        assertEquals(0.01052f, out[2], 1e-5f)
        assertEquals(-0.00586f, out[3], 1e-5f)
        assertEquals(-1.00195f, out[4], 1e-5f)
        assertEquals(0.03723f, out[5], 1e-5f)
        assertEquals(119.25f, out[6], 1e-3f)
        assertEquals(9.9f, out[7], 1e-3f)
        assertEquals(-8.25f, out[8], 1e-3f)
        assertEquals(37.4f, out[9], 1e-3f)
        // 8 409 848 ms and 696 us, less the sample's age (2440 us) and the vsync's (4544 us).
        assertEquals(8_409_846_256_000L, times[0])
        assertEquals(8_409_844_152_000L, times[1])
    }

    @Test fun imuReportsAreToldFromRepliesAndStateReports() {
        assertTrue(HidLink.isImu(report, report.size))
        assertTrue(HidLink.isImu(withId(0x6309), 64))
        assertTrue(HidLink.isImu(withId(0x7308), 64)) // pose
        assertFalse(HidLink.isImu(withId(0x2301), 64)) // the reply to the open command
        assertFalse(HidLink.isImu(withId(0x7122), 64)) // brightness report
        assertFalse(HidLink.isImu(withId(0x0309), 64))
        assertFalse(HidLink.isImu(report, 7))
    }

    @Test fun onlyAWholeRawReportDecodes() {
        val out = FloatArray(HidLink.RAW_VALUES)
        val times = LongArray(2)
        assertFalse(HidLink.decodeRaw(withId(0x7308), 64, out, times)) // pose
        assertFalse(HidLink.decodeRaw(report, 40, out, times))         // cut short
        val shortPayload = report.copyOf().also { it[4] = 24 }
        assertFalse(HidLink.decodeRaw(shortPayload, 64, out, times))
    }

    @Test fun statsGiveTheRateTheGapsAndTheTurn() {
        val stats = ImuStats(500)
        val still = FloatArray(10).also { it[4] = -1f }
        // 500 samples 2 ms apart, turning at 0.5 rad/s about the first axis; one sample lost at 200.
        var t = 1_000_000_000L
        for (i in 0 until 500) {
            if (i == 200) t += 2_000_000L
            stats.add(still.copyOf().also { it[0] = 0.5f }, t)
            t += 2_000_000L
        }
        assertEquals(500, stats.count)
        assertEquals(1L, stats.lostSamples)
        assertEquals(499.0, stats.hz, 1.5)           // 499 intervals over 1.000 s
        assertEquals(0.5, stats.turned(0), 1e-3)     // 0.5 rad/s for 1.000 s
        assertEquals(0.0, stats.turned(1), 1e-9)
        assertEquals(-1.0, stats.mean(4), 1e-6)
        assertEquals(0.0, stats.stdev(4), 1e-6)
    }

    // The glasses send a few timestamps a minute that are earlier than the one before.
    @Test fun aTimestampThatGoesBackIsNotALostSample() {
        val stats = ImuStats(500)
        val d = FloatArray(10)
        var t = 1_000_000_000L
        for (i in 0 until 100) {
            stats.add(d, if (i == 50) t - 2_600_000L else t) // one sample stamped before its predecessor
            t += 2_000_000L
        }
        assertEquals(0L, stats.lostSamples)
        assertTrue(stats.summary().first().contains("backwards 1"))
    }

    @Test fun statsOfNothing() {
        val stats = ImuStats(60)
        assertEquals(0.0, stats.hz, 0.0)
        assertEquals(listOf("  0 sample(s)"), stats.summary())
    }
}
