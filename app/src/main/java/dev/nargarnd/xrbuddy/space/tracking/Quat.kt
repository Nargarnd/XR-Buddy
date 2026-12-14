package dev.nargarnd.xrbuddy.space.tracking

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Quaternion arithmetic on `FloatArray(4)` as `[w, x, y, z]`, with no object made per call (the
 * tracker runs it 500 times a second). A quaternion here turns a vector of the glasses' frame into
 * the world's: x to the right, y up, z back toward the wearer, so forward is -z.
 */
object Quat {
    fun identity(out: FloatArray) { out[0] = 1f; out[1] = 0f; out[2] = 0f; out[3] = 0f }

    /** [out] = [a] x [b]; [out] may be [a] or [b]. */
    fun mul(a: FloatArray, b: FloatArray, out: FloatArray) {
        val w = a[0] * b[0] - a[1] * b[1] - a[2] * b[2] - a[3] * b[3]
        val x = a[0] * b[1] + a[1] * b[0] + a[2] * b[3] - a[3] * b[2]
        val y = a[0] * b[2] - a[1] * b[3] + a[2] * b[0] + a[3] * b[1]
        val z = a[0] * b[3] + a[1] * b[2] - a[2] * b[1] + a[3] * b[0]
        out[0] = w; out[1] = x; out[2] = y; out[3] = z
    }

    /** [out] = the inverse of the unit quaternion [q]; [out] may be [q]. */
    fun conj(q: FloatArray, out: FloatArray) { out[0] = q[0]; out[1] = -q[1]; out[2] = -q[2]; out[3] = -q[3] }

    fun normalize(q: FloatArray) {
        val n = sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3])
        if (n < 1e-12f) { identity(q); return }
        q[0] /= n; q[1] /= n; q[2] /= n; q[3] /= n
    }

    /** A turn of [angle] radians about the unit axis ([ax], [ay], [az]). */
    fun fromAxisAngle(ax: Float, ay: Float, az: Float, angle: Float, out: FloatArray) {
        val s = sin(angle / 2)
        out[0] = cos(angle / 2); out[1] = ax * s; out[2] = ay * s; out[3] = az * s
    }

    /** The turn that the rotation vector ([rx], [ry], [rz]) describes: its length is the angle in radians. */
    fun fromRotationVector(rx: Float, ry: Float, rz: Float, out: FloatArray) {
        val angle = sqrt(rx * rx + ry * ry + rz * rz)
        if (angle < 1e-9f) { identity(out); return }
        fromAxisAngle(rx / angle, ry / angle, rz / angle, angle, out)
    }

    /** [out] (3 values) = the vector ([vx], [vy], [vz]) of the glasses' frame, in the world's. */
    fun rotate(q: FloatArray, vx: Float, vy: Float, vz: Float, out: FloatArray) {
        val w = q[0]; val x = q[1]; val y = q[2]; val z = q[3]
        out[0] = (1 - 2 * (y * y + z * z)) * vx + 2 * (x * y - w * z) * vy + 2 * (x * z + w * y) * vz
        out[1] = 2 * (x * y + w * z) * vx + (1 - 2 * (x * x + z * z)) * vy + 2 * (y * z - w * x) * vz
        out[2] = 2 * (x * z - w * y) * vx + 2 * (y * z + w * x) * vy + (1 - 2 * (x * x + y * y)) * vz
    }

    /**
     * The turn about the vertical (y) that points where [q] looks: its heading, with no tilt. This
     * is what a recenter takes as "straight ahead", so that the horizon stays level and the view's
     * centre is exactly ahead whatever the head's tilt. (The y part of the quaternion alone is not
     * that: with the head tilted it is a degree or two off.) [out] may be [q].
     */
    fun heading(q: FloatArray, out: FloatArray) {
        val w = q[0]; val x = q[1]; val y = q[2]; val z = q[3]
        val fx = -2 * (x * z + w * y); val fz = -(1 - 2 * (x * x + y * y))
        // Looking straight up or down there is no heading: keep the quaternion's own turn about y.
        if (fx * fx + fz * fz < 1e-6f) { out[0] = w; out[1] = 0f; out[2] = y; out[3] = 0f; normalize(out); return }
        fromAxisAngle(0f, 1f, 0f, atan2(-fx, -fz), out)
    }

    /**
     * [out] (3 values) = yaw, pitch and roll of [q] in degrees: yaw positive to the left, pitch
     * positive up, roll positive toward the left shoulder.
     */
    fun yawPitchRollDeg(q: FloatArray, out: FloatArray) {
        val w = q[0]; val x = q[1]; val y = q[2]; val z = q[3]
        // Forward (0, 0, -1) and right (1, 0, 0) of the glasses, in the world.
        val fx = -2 * (x * z + w * y); val fy = -2 * (y * z - w * x); val fz = -(1 - 2 * (x * x + y * y))
        val ry = 2 * (x * y + w * z)
        val uy = 1 - 2 * (x * x + z * z)
        out[0] = Math.toDegrees(atan2(-fx, -fz).toDouble()).toFloat()
        out[1] = Math.toDegrees(asin(fy.coerceIn(-1f, 1f)).toDouble()).toFloat()
        out[2] = Math.toDegrees(atan2(ry, uy).toDouble()).toFloat()
    }
}
