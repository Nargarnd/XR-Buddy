package dev.nargarnd.xrbuddy.space.tracking

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * The gyroscope's bias: the rate it reports while nothing turns. Left in, it turns the picture
 * slowly by itself, and nothing else corrects the heading.
 *
 * It is estimated in the background, with no step from the user (the offset correction of x-io's
 * Fusion): while every axis of the corrected rate stays under [threshold] for [timeoutS], the
 * glasses are taken to be still, and the bias follows the rate through a slow low-pass
 * ([cutoffHz]). A head that is worn is never that still for long, so this mostly learns while the
 * glasses lie on a table or the wearer reads.
 *
 * A bias larger than [threshold] never looks still to it. [needsManual] says so: the rate is
 * steady (so nothing is turning) and yet above the threshold. The manual capture ([BiasCapture])
 * then measures it. One thread feeds it.
 *
 * @param threshold rad/s (Fusion's 3 degrees a second)
 */
class GyroBias(
    private val threshold: Float = 0.05236f,
    private val timeoutS: Float = 5f,
    private val cutoffHz: Float = 0.02f,
) {
    /** The bias on x, y, z in rad/s. */
    val value = FloatArray(3)

    private var stillFor = 0f

    // A second look at stillness that does not depend on the bias: how far the raw rate strays
    // from its own running mean.
    private val mean = FloatArray(3)
    private var steadyFor = 0f
    private var seen = false

    /** True while the glasses are taken to be still and the bias is being refined. */
    val learning: Boolean get() = stillFor >= timeoutS

    /** For how long the bias has been refined in all, in seconds: what it learned is worth as much. */
    @Volatile var learnedS = 0f
        private set

    /** True when the rate has been steady for [timeoutS] and yet too high for the estimate to start: capture it by hand. */
    @Volatile var needsManual = false
        private set

    fun set(x: Float, y: Float, z: Float) {
        value[0] = x; value[1] = y; value[2] = z
        stillFor = 0f; steadyFor = 0f; needsManual = false; learnedS = 0f
    }

    /**
     * Takes the bias off the raw rate ([gx], [gy], [gz], rad/s) into [out] (3 values), and refines
     * the bias when the glasses are still. [dt] in seconds.
     */
    fun correct(dt: Float, gx: Float, gy: Float, gz: Float, out: FloatArray) {
        val x = gx - value[0]; val y = gy - value[1]; val z = gz - value[2]
        out[0] = x; out[1] = y; out[2] = z
        if (dt <= 0f) return

        if (abs(x) > threshold || abs(y) > threshold || abs(z) > threshold) {
            stillFor = 0f
        } else if (stillFor < timeoutS) {
            stillFor += dt
        } else {
            val k = (2 * Math.PI * cutoffHz * dt).toFloat()
            value[0] += x * k; value[1] += y * k; value[2] += z * k
            learnedS += dt
        }

        // Steady: within STEADY_TOLERANCE of a mean that follows the rate over about half a second.
        if (!seen) { mean[0] = gx; mean[1] = gy; mean[2] = gz; seen = true }
        val steady = abs(gx - mean[0]) < STEADY_TOLERANCE && abs(gy - mean[1]) < STEADY_TOLERANCE && abs(gz - mean[2]) < STEADY_TOLERANCE
        val a = (dt / MEAN_S).coerceAtMost(1f)
        mean[0] += (gx - mean[0]) * a; mean[1] += (gy - mean[1]) * a; mean[2] += (gz - mean[2]) * a
        steadyFor = if (steady) steadyFor + dt else 0f
        needsManual = steadyFor >= timeoutS && stillFor < timeoutS
    }

    private companion object {
        /** rad/s: well above the sensor's noise (under 0.001), well under any movement of a head. */
        const val STEADY_TOLERANCE = 0.02f
        const val MEAN_S = 0.5f
    }
}

/**
 * The manual measurement of the gyroscope's bias: the glasses lie still for [durationS], and the
 * bias is the mean of the rate over that time.
 *
 * Only the gyroscope is measured. A still accelerometer reads gravity, not its own bias, and a
 * magnetometer's bias needs the glasses turned about, so neither can be found this way.
 *
 * Movement restarts the capture. It is told from the samples' distance to their own running mean,
 * not from the rate itself: the bias can be larger than any fixed limit on the rate. One thread
 * feeds it; [progress], [restarts] and [moving] are for a screen to show.
 *
 * @param gyroTolerance rad/s that an axis may stray from the capture's mean
 * @param accelTolerance m/s² that the accelerometer's length may stray from its mean
 * @param graceS how long a sample may be out before the capture restarts
 */
class BiasCapture(
    private val durationS: Float = 5f,
    private val minSamples: Int = 50,
    private val gyroTolerance: Float = 0.02f,
    private val accelTolerance: Float = 0.3f,
    private val graceS: Float = 0.1f,
) {
    /** The result on x, y, z in rad/s, once [add] has returned true. */
    val bias = FloatArray(3)

    @Volatile var progress = 0f
        private set
    @Volatile var restarts = 0
        private set
    @Volatile var moving = false
        private set
    @Volatile var samples = 0
        private set
    @Volatile var done = false
        private set

    private val sum = DoubleArray(3)
    private var accelSum = 0.0
    private var elapsed = 0f
    private var outFor = 0f

    /** One raw sample (rad/s and m/s², [dt] seconds after the one before). True when the capture is complete. */
    fun add(dt: Float, gx: Float, gy: Float, gz: Float, ax: Float, ay: Float, az: Float): Boolean {
        if (done) return true
        val accel = sqrt(ax * ax + ay * ay + az * az)
        if (samples >= SETTLE_SAMPLES) {
            val out = abs(gx - sum[0] / samples) > gyroTolerance || abs(gy - sum[1] / samples) > gyroTolerance ||
                abs(gz - sum[2] / samples) > gyroTolerance || abs(accel - accelSum / samples) > accelTolerance
            outFor = if (out) outFor + dt else 0f
            moving = out
            if (outFor > graceS) { restart(); return false }
            if (out) return false // not part of the mean, and not yet a restart
        }
        sum[0] += gx; sum[1] += gy; sum[2] += gz; accelSum += accel
        samples++
        elapsed += dt
        progress = (elapsed / durationS).coerceAtMost(1f)
        if (elapsed >= durationS && samples >= minSamples) {
            bias[0] = (sum[0] / samples).toFloat(); bias[1] = (sum[1] / samples).toFloat(); bias[2] = (sum[2] / samples).toFloat()
            done = true
        }
        return done
    }

    private fun restart() {
        sum.fill(0.0); accelSum = 0.0
        samples = 0; elapsed = 0f; outFor = 0f; progress = 0f
        restarts++
    }

    private companion object {
        /** Samples before the mean is trusted enough to judge the next ones by. */
        const val SETTLE_SAMPLES = 20
    }
}
