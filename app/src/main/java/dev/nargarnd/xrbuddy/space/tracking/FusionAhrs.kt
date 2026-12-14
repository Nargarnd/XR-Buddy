/*
 * The attitude algorithm of Fusion by x-io Technologies (https://github.com/xioTechnologies/Fusion),
 * written again in Kotlin for XR Buddy: its gyroscope and accelerometer path, with a y-up frame,
 * rad/s, and no magnetometer.
 *
 * Fusion's licence:
 *
 * The MIT License (MIT)
 *
 * Copyright (c) 2021 x-io Technologies
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy of this software and
 * associated documentation files (the "Software"), to deal in the Software without restriction,
 * including without limitation the rights to use, copy, modify, merge, publish, distribute,
 * sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all copies or
 * substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT
 * NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
 * NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM,
 * DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
 */
package dev.nargarnd.xrbuddy.space.tracking

import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Gyroscope and accelerometer fused into an orientation: the gyroscope is integrated, and the
 * accelerometer pulls the tilt toward where gravity says "up" is. Nothing corrects the heading (no
 * magnetometer): it holds as well as the gyroscope's bias is known ([GyroBias]).
 *
 * - For the first [INITIALISATION_S] the pull is strong ([INITIAL_GAIN]), so that the tilt is found
 *   in a fraction of a second from any start, then it eases down to [gain].
 * - An accelerometer that disagrees with the gyroscope by more than [accelerationRejectionDeg] is
 *   the head being moved, not gravity: it is ignored, unless it has disagreed for most of
 *   [recoverySamples] samples, which means the estimate is the one that is wrong.
 * - A rate beyond [gyroRange] is a sensor at its limit: the tilt is found again as at the start.
 *
 * @param gain how strongly the accelerometer pulls once settled (Fusion's default, 0.5)
 * @param gyroRange the gyroscope's range in rad/s (2000 degrees a second)
 * @param recoverySamples about 2 s of samples at the stream's rate
 */
class FusionAhrs(
    private val gain: Float = 0.5f,
    gyroRange: Float = 34.9f,
    accelerationRejectionDeg: Float = 10f,
    private val recoverySamples: Int = 1000,
) : ImuFilter {
    override val q = floatArrayOf(1f, 0f, 0f, 0f)

    private val gyroLimit = 0.98f * gyroRange
    /** The rejection angle as the squared length of half the error vector, which is what is compared. */
    private val rejection = (0.5f * sin(Math.toRadians(accelerationRejectionDeg.toDouble())).toFloat()).let { it * it }
    private val rampStep = (INITIAL_GAIN - gain) / INITIALISATION_S

    private var initialising = true
    private var rampedGain = INITIAL_GAIN
    private var recoveryTrigger = 0
    private var recoveryTimeout = recoverySamples

    /** True while the tilt is still being found, after a start or a reset. */
    val settling: Boolean get() = initialising

    /** True when the last sample's accelerometer was ignored as movement. */
    var accelerometerIgnored = false
        private set

    override fun reset() {
        Quat.identity(q)
        initialising = true
        rampedGain = INITIAL_GAIN
        recoveryTrigger = 0
        recoveryTimeout = recoverySamples
    }

    override fun update(dt: Float, gx: Float, gy: Float, gz: Float, ax: Float, ay: Float, az: Float) {
        if (abs(gx) > gyroLimit || abs(gy) > gyroLimit || abs(gz) > gyroLimit) {
            // Keep the orientation, find the tilt again with the strong pull.
            initialising = true
            rampedGain = INITIAL_GAIN
            recoveryTrigger = 0
            recoveryTimeout = recoverySamples
        }
        if (initialising) {
            rampedGain -= rampStep * dt
            if (rampedGain < gain || gain == 0f) { rampedGain = gain; initialising = false }
        }

        // Half of "up" as the estimate has it, in the glasses' frame.
        val w = q[0]; val x = q[1]; val y = q[2]; val z = q[3]
        val ux = x * y + w * z
        val uy = w * w - 0.5f + y * y
        val uz = y * z - w * x

        // The accelerometer's error: the turn that takes its "up" to the estimate's, halved.
        var ex = 0f; var ey = 0f; var ez = 0f
        accelerometerIgnored = true
        val norm = sqrt(ax * ax + ay * ay + az * az)
        if (norm > 0f) {
            val nx = ax / norm; val ny = ay / norm; val nz = az / norm
            var cx = ny * uz - nz * uy
            var cy = nz * ux - nx * uz
            var cz = nx * uy - ny * ux
            if (nx * ux + ny * uy + nz * uz < 0f) {
                // More than 90 degrees apart: the cross product shrinks again, so take its direction.
                val c = sqrt(cx * cx + cy * cy + cz * cz)
                if (c > 0f) { cx /= c; cy /= c; cz /= c }
            }
            if (initialising || cx * cx + cy * cy + cz * cz <= rejection) {
                accelerometerIgnored = false
                recoveryTrigger -= 9
            } else {
                recoveryTrigger += 1
            }
            if (recoveryTrigger > recoveryTimeout) {
                recoveryTimeout = 0
                accelerometerIgnored = false
            } else {
                recoveryTimeout = recoverySamples
            }
            recoveryTrigger = recoveryTrigger.coerceIn(0, recoverySamples)
            if (!accelerometerIgnored) { ex = cx; ey = cy; ez = cz }
        }

        // Half the rate, corrected by the error, integrated into the orientation.
        val hx = (gx * 0.5f + ex * rampedGain) * dt
        val hy = (gy * 0.5f + ey * rampedGain) * dt
        val hz = (gz * 0.5f + ez * rampedGain) * dt
        q[0] = w + (-x * hx - y * hy - z * hz)
        q[1] = x + (w * hx + y * hz - z * hy)
        q[2] = y + (w * hy - x * hz + z * hx)
        q[3] = z + (w * hz + x * hy - y * hx)
        Quat.normalize(q)
    }

    companion object {
        const val INITIAL_GAIN = 10f
        const val INITIALISATION_S = 3f
    }
}
