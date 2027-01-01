package dev.nargarnd.xrbuddy.space.tracking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnDiagnosticsTest {
    private val g = 9.80665f
    private val rate = (Math.PI / 2).toFloat()

    @Test fun returningBeforeTheEndDoesNotEraseThePeak() {
        val t = HeadCheck.Turn(floatArrayOf(0f, 0.001f, 0f))
        for (i in 0..2_000) {
            val yaw = when (i) {
                in 1..500 -> rate
                in 501..1000 -> -Math.toRadians(78.0).toFloat()
                else -> 0f
            }
            t.add(i * 2_000_000L, 0f, yaw + 0.001f, 0f)
        }
        val data = t.snapshot()
        assertEquals(90f, data.peakSize, 0.01f)
        assertEquals(12f, data.netSize, 0.01f)
        assertEquals(168.0, data.pathDegrees, 0.01)
        assertEquals(4.0, data.integratedSeconds, 0.0001)
        assertTrue(data.describe("test").contains("peakDeg=(+0.0,+90.0,+0.0)"))
    }

    @Test fun compareEndGravityToSeparateGyroScaleFromDeviceTime() {
        val before = HeadCheck.Turn(FloatArray(3))
        val t = HeadCheck.Turn(FloatArray(3))
        // The first still sample is #251. At 1 ms per sample, #501 ends 250 ms of stillness.
        for (i in 0..501) {
            before.add(i * 2_000_000L, 0f, 0f, 0f, 0f, g, 0f)
            val speed = if (i in 1..250) rate else 0f
            t.add(i * 1_000_000L, speed, 0f, 0f, 0f, g * 0.707107f, -g * 0.707107f, i * 2_000_000L)
            if (i == 500) assertNull(t.snapshot().gravity)
        }
        val stats = t.snapshot()
        assertEquals(0.501, stats.deviceSeconds, 1e-6)
        assertEquals(1.002, stats.arrivalSeconds, 1e-6)
        assertEquals(22.5f, stats.netSize, 0.01f)
        assertEquals(45.0, stats.tiltFrom(before.snapshot(), HeadCheck.Move.LookUp)!!, 0.01)
        assertNull(stats.tiltFrom(before.snapshot(), HeadCheck.Move.TurnLeft))
    }

    @Test fun clockGapsAndNonIncreasingTimestampsAreVisible() {
        val t = HeadCheck.Turn(FloatArray(3))
        for (ms in listOf(1L, 3L, 3L, 2L, 202L)) t.add(ms * 1_000_000, 1f, 0f, 0f)
        val s = t.snapshot()
        assertEquals(1, s.clipped)
        assertEquals(2, s.nonIncreasing)
        assertEquals(0.102, s.integratedSeconds, 0.00001)
        assertNull(s.gravity)
    }

    @Test fun countdownAndMotionAreIndependent() {
        fun measure(speed: Float) = HeadCheck.Turn(FloatArray(3)).also { t ->
            for (i in 0..500) t.add(i * 2_000_000L, 0f, 0f, speed)
        }.snapshot()
        val lead = measure(-rate)
        val move = measure(0f)
        assertEquals(-90f, lead.peak[2], 0.01f)
        assertEquals(0f, move.peakSize, 0f)
        assertNull(move.tiltFrom(lead, HeadCheck.Move.TiltLeft))
    }
}
