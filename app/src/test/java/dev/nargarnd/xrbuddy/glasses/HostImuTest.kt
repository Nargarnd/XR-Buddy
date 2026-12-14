package dev.nargarnd.xrbuddy.glasses

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Head tracking by the app: which glasses offer it, and how a model's IMU axes map to the app's frame. */
class HostImuTest {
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
        val a = beast.imuAxes!!
        assertEquals(1f, a.y(-0.0065f, -0.9996f, 0.0373f), 0.01f)       // up
        assertEquals(0f, a.x(-0.0065f, -0.9996f, 0.0373f), 0.01f)
        assertTrue(a.y(0f, -0.5f, 0f) > 0f)                              // rad/s about up, turning left
    }

    @Test fun hostImuNeedsTheStreamAndTheAxes() {
        assertTrue(beast.capabilities(camera = true, imuStream = true).hostImu)
        assertFalse(beast.capabilities(camera = true, imuStream = false).hostImu)
        assertFalse(beast.capabilities(camera = true).hostImu)
        // The Pro 2 sends the same stream, but nobody has found where its sensor's axes point.
        val pro2 = VitureModel.of(0x1301)!!
        assertNull(pro2.imuAxes)
        assertFalse(pro2.capabilities(camera = false, imuStream = true).hostImu)
        assertFalse(GlassesCapabilities.NONE.hostImu)
        assertNotNull(beast.fovDiagonalDeg)
    }

    @Test fun glassesWithNoControlSayWhyThereIsNoHeadTracking() {
        val g = DisplayOnlyGlasses()
        assertEquals(XrGlasses.NO_HOST_IMU, g.hostImuUnavailable)
        assertFalse(g.openImu(500, { _, _, _, _, _, _, _, _, _, _ -> }))
    }
}
