package dev.nargarnd.xrbuddy.glasses

import dev.nargarnd.xrbuddy.texts.EnglishTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Head tracking by the app: which glasses offer it, and how a model's IMU axes map to the app's frame. */
class HostImuTest {
    @Before fun english() = EnglishTexts.install()
    private val beast = VitureModel.of(0x1201)!!

    @Test fun axesPickTheSensorAxisWithItsSign() {
        val a = ImuAxes(1, -2, -3)
        assertEquals(1f, a.x(1f, 2f, 3f), 0f)
        assertEquals(-2f, a.y(1f, 2f, 3f), 0f)
        assertEquals(-3f, a.z(1f, 2f, 3f), 0f)
        val swapped = ImuAxes(3, 1, 2)
        assertEquals(3f, swapped.x(1f, 2f, 3f), 0f)
        assertEquals(1f, swapped.y(1f, 2f, 3f), 0f)
        assertEquals(2f, swapped.z(1f, 2f, 3f), 0f)
    }

    @Test fun onlyARotationIsAValidMapping() {
        ImuAxes(1, 2, 3)
        ImuAxes(-1, -2, 3)
        assertThrows(IllegalArgumentException::class.java) { ImuAxes(1, 2, -3) }  // a mirror
        assertThrows(IllegalArgumentException::class.java) { ImuAxes(1, 1, 3) }   // an axis used twice
        assertThrows(IllegalArgumentException::class.java) { ImuAxes(0, 2, 3) }
        assertThrows(IllegalArgumentException::class.java) { ImuAxes(1, 2, 4) }
    }

    /** What the Beast sent, standing as worn: 1 g on the sensor's -y, and a turn to the left negative on its y. */
    @Test fun theBeastAtRestReadsGravityUpAndALeftTurnPositive() {
        val a = beast.imu!!.axes
        assertEquals(1f, a.y(-0.0065f, -0.9996f, 0.0373f), 0.01f)       // up
        assertEquals(0f, a.x(-0.0065f, -0.9996f, 0.0373f), 0.01f)
        assertTrue(a.y(0f, -0.5f, 0f) > 0f)                              // rad/s about up, turning left
    }

    @Test fun aSampleReachesTheSinkInTheAppsFrameAndInMetresPerSecondSquared() {
        // As the Beast sends it at rest: gyro, accel in g (1 g on the sensor's -y), mag, temperature.
        val raw = floatArrayOf(0.01f, 0.02f, 0.03f, 0f, -1f, 0.5f, 7f, 8f, 9f, 36.5f)
        var got: List<Number>? = null
        beast.imu!!.deliver(raw, 111L, 222L, 333L) { tNs, gx, gy, gz, ax, ay, az, tempC, vsyncNs, arrivedNs ->
            got = listOf(tNs, gx, gy, gz, ax, ay, az, tempC, vsyncNs, arrivedNs)
        }
        val g = got!!
        assertEquals(111L, g[0]); assertEquals(222L, g[8]); assertEquals(333L, g[9])
        assertEquals(0.01f, g[1].toFloat(), 0f); assertEquals(-0.02f, g[2].toFloat(), 0f); assertEquals(-0.03f, g[3].toFloat(), 0f)
        assertEquals(0f, g[4].toFloat(), 0f)
        assertEquals(9.80665f, g[5].toFloat(), 1e-4f)          // up
        assertEquals(-4.903325f, g[6].toFloat(), 1e-4f)
        assertEquals(36.5f, g[7].toFloat(), 0f)                // the temperature, not the magnetometer
    }

    @Test fun theRateIsTheHighestTheGlassesGiveNotAboveTheOneAskedFor() {
        val beastRates = { code: Int -> code <= Viture.IMU_500HZ } // the Beast refuses 1000 Hz
        assertEquals(Viture.IMU_500HZ, Viture.imuRateCode(500, beastRates))
        assertEquals(Viture.IMU_500HZ, Viture.imuRateCode(1000, beastRates))
        assertEquals(Viture.IMU_240HZ, Viture.imuRateCode(499, beastRates))
        assertEquals(Viture.IMU_60HZ, Viture.imuRateCode(60, beastRates))
        assertEquals(-1, Viture.imuRateCode(59, beastRates))
        assertEquals(-1, Viture.imuRateCode(500) { false })
    }

    @Test fun hostImuNeedsTheStreamAndTheAxes() {
        assertTrue(beast.capabilities(camera = true, imuStream = true).hostImu)
        assertFalse(beast.capabilities(camera = true, imuStream = false).hostImu)
        assertFalse(beast.capabilities(camera = true).hostImu)
        // A model with no stream in the table has no head tracking by the app, whatever the link says.
        val noStream = beast.copy(imu = null)
        assertNull(noStream.imu)
        assertFalse(noStream.capabilities(camera = false, imuStream = true).hostImu)
        assertFalse(GlassesCapabilities.NONE.hostImu)
        assertNotNull(beast.fovDiagonalDeg)
    }

    @Test fun glassesWithNoControlSayWhyThereIsNoHeadTracking() {
        val g = DisplayOnlyGlasses()
        assertEquals(XrGlasses.NO_HOST_IMU, g.hostImuUnavailable)
        assertEquals("These glasses have no motion sensor XR Buddy can read", g.hostImuUnavailable.toString())
        assertFalse(g.openImu(500, { _, _, _, _, _, _, _, _, _, _ -> }))
    }

    /** #105: the rates to try, fastest first, within what was asked and what the SDK lists. */
    @Test fun `the rates to try go down from the one asked for`() {
        val beast = { code: Int -> code <= Viture.IMU_1000HZ } // the SDK lists 1000 Hz for the Beast
        assertEquals(listOf(Viture.IMU_500HZ, Viture.IMU_240HZ, Viture.IMU_120HZ, Viture.IMU_90HZ, Viture.IMU_60HZ), Viture.imuRateCodes(500, beast))
        val proOnly240 = { code: Int -> code <= Viture.IMU_240HZ }
        assertEquals(listOf(Viture.IMU_240HZ, Viture.IMU_120HZ, Viture.IMU_90HZ, Viture.IMU_60HZ), Viture.imuRateCodes(500, proOnly240))
        assertEquals(emptyList<Int>(), Viture.imuRateCodes(500) { false })
        assertEquals(Viture.imuRateCodes(500, beast).first(), Viture.imuRateCode(500, beast))
    }

    /** #105: a stream keeps its rate when it brings at least half its samples. */
    @Test fun `a stream that brings half its samples keeps its rate`() {
        assertEquals(true, Viture.imuRateOk(1000, 500, 2_000))
        assertEquals(true, Viture.imuRateOk(500, 500, 2_000))
        assertEquals(false, Viture.imuRateOk(499, 500, 2_000))
        assertEquals(false, Viture.imuRateOk(0, 60, 2_000))
    }
}
