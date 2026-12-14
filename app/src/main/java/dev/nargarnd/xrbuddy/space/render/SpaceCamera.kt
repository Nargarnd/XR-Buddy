package dev.nargarnd.xrbuddy.space.render

import kotlin.math.hypot
import kotlin.math.tan

/**
 * The camera of XR Space: at the origin, it only turns. The world is right-handed, y up, and the
 * wearer looks toward -z, the same frame as the head tracker's ([dev.nargarnd.xrbuddy.space.tracking.Quat]).
 * Matrices are column-major, as OpenGL takes them. Plain Kotlin, so unit tests can check the signs.
 */
class SpaceCamera {
    /** Projection x view, for the vertex shader. */
    val mvp = FloatArray(16)
    private val projection = FloatArray(16)
    private val view = FloatArray(16).also { it[0] = 1f; it[5] = 1f; it[10] = 1f; it[15] = 1f }

    /** tan of half the horizontal and the vertical field of view. */
    var tanHalfH = 1f
        private set
    var tanHalfV = 1f
        private set

    /**
     * The lens: [fovDiagonalDeg] across the diagonal of a picture [width] x [height] pixels. The
     * horizontal and vertical fields of view follow from the picture's real aspect, never from a
     * setting: a world-locked thing stays still only when they match the optics.
     */
    fun setLens(fovDiagonalDeg: Float, width: Int, height: Int) {
        val t = tan(Math.toRadians(fovDiagonalDeg / 2.0)).toFloat()
        val d = hypot(width.toFloat(), height.toFloat())
        tanHalfH = t * width / d
        tanHalfV = t * height / d
        projection.fill(0f)
        projection[0] = 1f / tanHalfH
        projection[5] = 1f / tanHalfV
        projection[10] = -(FAR + NEAR) / (FAR - NEAR)
        projection[11] = -1f
        projection[14] = -2f * FAR * NEAR / (FAR - NEAR)
        update()
    }

    /**
     * The head's orientation [q] (`[w, x, y, z]`, head to world): the view turns the world the
     * other way, so the view matrix is the inverse of [q]'s rotation, its transpose.
     */
    fun setPose(q: FloatArray) {
        val w = q[0]; val x = q[1]; val y = q[2]; val z = q[3]
        // The rotation of q, row r and column c as rRC; the view is its transpose, which in
        // column-major order is the rows of q's rotation one after the other.
        view[0] = 1 - 2 * (y * y + z * z); view[1] = 2 * (x * y - w * z); view[2] = 2 * (x * z + w * y)
        view[4] = 2 * (x * y + w * z); view[5] = 1 - 2 * (x * x + z * z); view[6] = 2 * (y * z - w * x)
        view[8] = 2 * (x * z - w * y); view[9] = 2 * (y * z + w * x); view[10] = 1 - 2 * (x * x + y * y)
        update()
    }

    private fun update() {
        for (c in 0 until 4) for (r in 0 until 4) {
            var s = 0f
            for (k in 0 until 4) s += projection[k * 4 + r] * view[c * 4 + k]
            mvp[c * 4 + r] = s
        }
    }

    /**
     * Where the world direction ([x], [y], [z]) lands on the picture: [out] gets x and y from -1
     * (left, bottom) to 1 (right, top). False when it is behind the wearer.
     */
    fun project(x: Float, y: Float, z: Float, out: FloatArray): Boolean {
        val cx = mvp[0] * x + mvp[4] * y + mvp[8] * z + mvp[12]
        val cy = mvp[1] * x + mvp[5] * y + mvp[9] * z + mvp[13]
        val cw = mvp[3] * x + mvp[7] * y + mvp[11] * z + mvp[15]
        if (cw <= 0f) return false
        out[0] = cx / cw; out[1] = cy / cw
        return true
    }

    companion object {
        /** Everything in XR Space v1 is on the unit sphere around the camera (no distance, see the plan's decision 3). */
        const val NEAR = 0.1f
        const val FAR = 10f
    }
}
