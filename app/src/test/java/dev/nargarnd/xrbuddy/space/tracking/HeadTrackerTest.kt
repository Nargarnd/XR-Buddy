package dev.nargarnd.xrbuddy.space.tracking

import dev.nargarnd.xrbuddy.glasses.ImuSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** The head tracker against a simulated IMU that knows where the glasses really point. */
class HeadTrackerTest {

    /**
     * Glasses whose true orientation is [truth]: each [step] turns them at a rate given in their
     * own frame and hands the sink what a perfect sensor would read, plus a bias and noise.
     */
    private class Sim(val hz: Int = 500, seed: Long = 1) {
        val truth = floatArrayOf(1f, 0f, 0f, 0f)
        var tNs = 1_000_000_000L
        var lastArrivedNs = 0L
        var biasX = 0f; var biasY = 0f; var biasZ = 0f
        var gyroNoise = 0f
        var accelNoise = 0f
        /** Phone clock minus glasses clock, and what a sample takes to arrive. */
        var clockOffsetNs = 123_456_789L
        var delayNs = 300_000L
        private val rnd = java.util.Random(seed)
        private val q = FloatArray(4)
        private val up = FloatArray(3)
        private val periodNs = 1_000_000_000L / hz

        fun start(yawDeg: Float = 0f, pitchDeg: Float = 0f, rollDeg: Float = 0f) {
            Quat.fromAxisAngle(0f, 1f, 0f, Math.toRadians(yawDeg.toDouble()).toFloat(), truth)
            Quat.fromAxisAngle(1f, 0f, 0f, Math.toRadians(pitchDeg.toDouble()).toFloat(), q); Quat.mul(truth, q, truth)
            Quat.fromAxisAngle(0f, 0f, 1f, Math.toRadians(rollDeg.toDouble()).toFloat(), q); Quat.mul(truth, q, truth)
        }

        private fun noise(scale: Float) = if (scale == 0f) 0f else (rnd.nextGaussian() * scale).toFloat()

        fun step(sink: ImuSink, wx: Float = 0f, wy: Float = 0f, wz: Float = 0f) {
            val dt = periodNs / 1e9f
            Quat.fromRotationVector(wx * dt, wy * dt, wz * dt, q)
            Quat.mul(truth, q, truth); Quat.normalize(truth)
            Quat.conj(truth, q)
            Quat.rotate(q, 0f, 1f, 0f, up) // the world's up, in the glasses' frame
            lastArrivedNs = tNs + clockOffsetNs + delayNs
            sink.onSample(
                tNs, wx + biasX + noise(gyroNoise), wy + biasY + noise(gyroNoise), wz + biasZ + noise(gyroNoise),
                up[0] * G + noise(accelNoise), up[1] * G + noise(accelNoise), up[2] * G + noise(accelNoise),
                36f, 0L, lastArrivedNs,
            )
            tNs += periodNs
        }

        fun run(sink: ImuSink, seconds: Float, wx: Float = 0f, wy: Float = 0f, wz: Float = 0f) {
            repeat((seconds * hz).toInt()) { step(sink, wx, wy, wz) }
        }
    }

    private fun angles(t: HeadTracker): FloatArray {
        val q = FloatArray(4)
        assertTrue(t.pose(q, FloatArray(4)))
        return FloatArray(3).also { Quat.yawPitchRollDeg(q, it) }
    }

    private fun yawAt(t: HeadTracker, atNs: Long): Float {
        val q = FloatArray(4)
        t.predictedPose(atNs, q, FloatArray(4))
        return FloatArray(3).also { Quat.yawPitchRollDeg(q, it) }[0]
    }

    @Test fun anglesHaveTheSignsOfTheAppsFrame() {
        val q = FloatArray(4); val a = FloatArray(3)
        Quat.fromAxisAngle(0f, 1f, 0f, Math.toRadians(30.0).toFloat(), q); Quat.yawPitchRollDeg(q, a)
        assertEquals(30f, a[0], 1e-3f); assertEquals(0f, a[1], 1e-3f); assertEquals(0f, a[2], 1e-3f) // to the left
        Quat.fromAxisAngle(1f, 0f, 0f, Math.toRadians(20.0).toFloat(), q); Quat.yawPitchRollDeg(q, a)
        assertEquals(0f, a[0], 1e-3f); assertEquals(20f, a[1], 1e-3f); assertEquals(0f, a[2], 1e-3f) // up
        Quat.fromAxisAngle(0f, 0f, 1f, Math.toRadians(10.0).toFloat(), q); Quat.yawPitchRollDeg(q, a)
        assertEquals(0f, a[0], 1e-3f); assertEquals(0f, a[1], 1e-3f); assertEquals(10f, a[2], 1e-3f) // toward the left shoulder
    }

    @Test fun aSteadyTurnReachesItsAngle() {
        val sim = Sim(); val t = HeadTracker()
        sim.run(t, 1f)                      // still: straight ahead is taken
        sim.run(t, 2f, wy = 0.5f)           // 0.5 rad/s to the left for 2 s
        val a = angles(t)
        assertEquals(57.3f, a[0], 0.3f)
        assertEquals(0f, a[1], 0.3f); assertEquals(0f, a[2], 0.3f)
    }

    @Test fun aNodAndATiltShowOnTheirOwnAxes() {
        val sim = Sim(); val t = HeadTracker()
        sim.run(t, 1f)
        sim.run(t, 1f, wx = -0.5f)          // look down
        assertEquals(-28.65f, angles(t)[1], 0.3f)
        sim.run(t, 1f, wx = 0.5f)
        sim.run(t, 1f, wz = -0.5f)          // toward the right shoulder
        val a = angles(t)
        assertEquals(-28.65f, a[2], 0.3f); assertEquals(0f, a[1], 0.3f); assertEquals(0f, a[0], 0.3f)
    }

    @Test fun theTiltIsFoundFromAnyStartAndStraightAheadKeepsTheHorizon() {
        val sim = Sim().apply { gyroNoise = 0.001f; accelNoise = 0.02f; start(yawDeg = 40f, pitchDeg = 20f, rollDeg = 10f) }
        val t = HeadTracker()
        sim.run(t, 1.5f)
        val a = angles(t)
        assertEquals(0f, a[0], 0.5f)        // straight ahead is wherever the head points
        assertEquals(20f, a[1], 0.7f)       // the tilt is the true one, not zeroed
        assertEquals(10f, a[2], 0.7f)
    }

    @Test fun recenterTakesTheHeadingAndLeavesTheTilt() {
        val sim = Sim().apply { start(pitchDeg = -15f) }
        val t = HeadTracker()
        sim.run(t, 1f)
        sim.run(t, 1f, wy = 0.8f)
        assertTrue(abs(angles(t)[0]) > 30f)
        t.recenter()
        sim.step(t)
        val a = angles(t)
        // The glasses turned about their own tilted axis, so the true tilt changed with the turn.
        val truth = FloatArray(3).also { Quat.yawPitchRollDeg(sim.truth, it) }
        assertEquals(0f, a[0], 0.2f)
        assertEquals(truth[1], a[1], 0.7f)
        assertEquals(truth[2], a[2], 0.7f)
        assertTrue(abs(truth[1]) > 5f)
    }

    @Test fun aBiasTurnsTheGyroAloneAndNotTheTrackerThatLearnsIt() {
        // 0.01 rad/s about the vertical: what the Beast showed at rest (0.6 degrees a second).
        val neverLearns = GyroBias(timeoutS = Float.MAX_VALUE)
        val plain = HeadTracker(GyroOnly(), neverLearns)
        val tracker = HeadTracker()
        val a = Sim().apply { biasY = 0.01f; gyroNoise = 0.0008f; accelNoise = 0.01f }
        val b = Sim().apply { biasY = 0.01f; gyroNoise = 0.0008f; accelNoise = 0.01f }
        a.run(plain, 60f); b.run(tracker, 60f)
        assertEquals(34.4f, abs(angles(plain)[0]), 1.5f)            // 0.573 degrees a second for 60 s
        assertTrue(tracker.bias.learning)
        assertEquals(0.01f, tracker.bias.value[1], 0.001f)
        val before = angles(tracker)[0]
        b.run(tracker, 60f)
        assertEquals(before, angles(tracker)[0], 0.5f)              // under 1 degree a minute
    }

    @Test fun theBackgroundEstimateStartsFromTheStoredBias() {
        val t = HeadTracker().apply { bias.set(0f, 0.02f - 0.0175f, 0f) } // one degree a second off
        val sim = Sim().apply { biasY = 0.02f; gyroNoise = 0.0008f }
        sim.run(t, 60f)
        assertEquals(0.02f, t.bias.value[1], 0.002f)
        assertFalse(t.bias.needsManual)
    }

    @Test fun aBiasTooLargeForTheBackgroundEstimateAsksForTheManualCapture() {
        val t = HeadTracker()
        val sim = Sim().apply { biasX = 0.1f; gyroNoise = 0.0008f } // 5.7 degrees a second
        sim.run(t, 7f)
        assertFalse(t.bias.learning)
        assertTrue(t.bias.needsManual)
        assertEquals(0f, t.bias.value[0], 1e-6f)
        // A head that moves is not asked to calibrate.
        val moving = HeadTracker()
        val sim2 = Sim()
        repeat(7 * 500) { i -> sim2.step(moving, wy = if (i / 250 % 2 == 0) 0.6f else -0.6f) }
        assertFalse(moving.bias.needsManual)
    }

    @Test fun theManualCaptureMeasuresTheBiasAndStartsAgainOnMovement() {
        val t = HeadTracker()
        val sim = Sim().apply { biasX = 0.087f; biasY = -0.03f; biasZ = 0.01f; gyroNoise = 0.0008f; accelNoise = 0.01f }
        sim.run(t, 1f)
        var captured: BiasCapture? = null
        t.onCaptured = { captured = it }
        val capture = BiasCapture()
        t.capture = capture
        sim.run(t, 2f)
        assertTrue(capture.progress in 0.35f..0.45f)
        sim.run(t, 0.3f, wy = 0.5f)                                 // the glasses are picked up
        assertEquals(1, capture.restarts)
        sim.run(t, 5.2f)
        assertTrue(capture.done)
        assertTrue(captured === capture)
        assertEquals(null, t.capture)
        assertEquals(0.087f, t.bias.value[0], 0.0005f)
        assertEquals(-0.03f, t.bias.value[1], 0.0005f)
        assertEquals(0.01f, t.bias.value[2], 0.0005f)
        assertTrue(capture.samples >= 50)
    }

    @Test fun aSampleStampedEarlierIsDroppedAndASilenceHoldsThePose() {
        val sim = Sim(); val t = HeadTracker()
        sim.run(t, 1f)
        sim.run(t, 0.5f, wy = 1f)
        val yaw = angles(t)[0]
        // One sample stamped before its predecessor, with a rate that would show if it went in.
        t.onSample(sim.tNs - 3_000_000L, 0f, 50f, 0f, 0f, G, 0f, 36f, 0L, sim.lastArrivedNs)
        assertEquals(1L, t.outOfOrder)
        assertEquals(yaw, angles(t)[0], 1e-4f)
        // 0.4 s with no samples, the head turning on: the next sample stands for 20 ms, not 400.
        sim.tNs += 400_000_000L
        sim.step(t, wy = 1f)
        assertEquals(1L, t.gaps)
        assertEquals(yaw + Math.toDegrees(0.02).toFloat(), angles(t)[0], 0.2f)
    }

    @Test fun aClockThatStartsAgainIsANewStreamAndThePoseGoesOn() {
        val sim = Sim(); val t = HeadTracker()
        sim.run(t, 1f)
        sim.run(t, 0.5f, wy = 1f)
        val yaw = angles(t)[0]
        // Unplugged for a while, plugged again: the glasses' clock starts near zero.
        sim.tNs = 2_000_000L
        sim.clockOffsetNs += 7_000_000_000L
        sim.run(t, 0.5f, wy = 1f)
        assertEquals(1L, t.restarts)
        assertEquals(0L, t.outOfOrder)
        assertEquals(yaw + 28.65f, angles(t)[0], 0.5f)              // the turn goes on being tracked
        // On the new time base: a pose is carried ahead again, not held as stale.
        assertEquals(angles(t)[0] + 0.573f, yawAt(t, sim.lastArrivedNs + 10_000_000L), 0.05f)
    }

    @Test fun thePoseIsCarriedAheadByTheHeadsRateButNotFar() {
        val sim = Sim(); val t = HeadTracker()
        sim.run(t, 1f)
        sim.run(t, 0.5f, wy = 1f)                                   // one radian a second to the left
        val now = sim.lastArrivedNs
        val yaw = yawAt(t, now)
        assertEquals(yaw + 0.573f, yawAt(t, now + 10_000_000L), 0.02f)   // 10 ms ahead
        assertEquals(yaw + 2.865f, yawAt(t, now + 60_000_000L), 0.05f)   // not further than 50 ms
        assertEquals(yaw, yawAt(t, now + 150_000_000L), 1e-4f)           // a stale sample: the pose holds
        assertEquals(yaw, yawAt(t, now - 5_000_000L), 1e-4f)             // never backwards
    }

    @Test fun pauseFreezesThePoseAndTheTrackingGoesOn() {
        val sim = Sim(); val t = HeadTracker()
        sim.run(t, 1f)
        t.paused = true
        sim.run(t, 1f, wy = 0.5f)
        assertEquals(0f, angles(t)[0], 0.2f)
        t.paused = false
        sim.step(t)
        assertEquals(28.65f, angles(t)[0], 0.4f)
    }

    @Test fun theClockTakesTheFastestSamplesAndFollowsADriftingClock() {
        val clock = SampleClock()
        val rnd = java.util.Random(7)
        var t = 5_000_000_000L
        val offset = 987_654_321L
        // 3 s of samples that take 0.2 to 2.2 ms to arrive.
        repeat(1500) { clock.add(t, t + offset + 200_000L + rnd.nextInt(2_000_000)); t += 2_000_000L }
        assertTrue(clock.known)
        assertEquals((offset + 200_000L).toDouble(), clock.offsetNs.toDouble(), 20_000.0)
        assertTrue(clock.lastLateNs in 0..2_000_000L)
        // The glasses' clock runs 100 ppm fast for 20 s: the offset falls by 2 ms, and is followed.
        var drift = 0L
        repeat(10_000) { drift += 200L; clock.add(t, t + offset - drift + 200_000L + rnd.nextInt(2_000_000)); t += 2_000_000L }
        assertEquals((offset - drift + 200_000L).toDouble(), clock.offsetNs.toDouble(), 600_000.0)
    }

    @Test fun noPoseBeforeTheFirstSample() {
        val q = FloatArray(4)
        assertFalse(HeadTracker().predictedPose(123L, q, FloatArray(4)))
        assertEquals(1f, q[0], 0f)
    }

    private companion object {
        const val G = 9.80665f
    }
}
