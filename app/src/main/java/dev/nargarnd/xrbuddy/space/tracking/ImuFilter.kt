package dev.nargarnd.xrbuddy.space.tracking

/**
 * Turns gyroscope and accelerometer samples into an orientation. One thread feeds it; [q] is that
 * thread's to read.
 */
interface ImuFilter {
    /** The orientation, `[w, x, y, z]`: the glasses' frame in the world's ([Quat]). */
    val q: FloatArray

    /**
     * One sample, [dt] seconds after the one before: the angular rate in rad/s, bias taken off, and
     * the accelerometer (any unit: only its direction counts), both in the app's frame.
     */
    fun update(dt: Float, gx: Float, gy: Float, gz: Float, ax: Float, ay: Float, az: Float)

    /** Back to the start: the orientation is found again from the next samples. */
    fun reset()
}

/**
 * The gyroscope alone, integrated. Diag only (`space:filter:gyro`): its tilt and its heading drift
 * with every error of the gyroscope, which is what the accelerometer is there to stop.
 */
class GyroOnly : ImuFilter {
    override val q = floatArrayOf(1f, 0f, 0f, 0f)
    private val step = FloatArray(4)

    override fun update(dt: Float, gx: Float, gy: Float, gz: Float, ax: Float, ay: Float, az: Float) {
        if (dt <= 0f) return
        Quat.fromRotationVector(gx * dt, gy * dt, gz * dt, step)
        Quat.mul(q, step, q)
        Quat.normalize(q)
    }

    override fun reset() = Quat.identity(q)
}
