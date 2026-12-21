package dev.nargarnd.xrbuddy.space.render

import dev.nargarnd.xrbuddy.space.tracking.Quat
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.tan

/**
 * The camera of XR Space: at the origin, it only turns. The world is right-handed, y up, and the
 * wearer looks toward -z, the same frame as the head tracker's ([Quat]). Matrices are
 * column-major, as OpenGL takes them. Plain Kotlin, so unit tests can check the signs.
 */
class SpaceCamera {
    /** Projection x view, for things on the unit sphere given in world coordinates. */
    val mvp = FloatArray(16)
    private val projection = FloatArray(16)
    private val view = FloatArray(16).also { it[0] = 1f; it[5] = 1f; it[10] = 1f; it[15] = 1f }
    private val model = FloatArray(16)
    private val head = FloatArray(4)
    private val offset = FloatArray(4)
    private val tmp = FloatArray(4)

    /** tan of half the horizontal and the vertical field of view. */
    var tanHalfH = 1f
        private set
    var tanHalfV = 1f
        private set

    /** The view's size in pixels. */
    var width = 1
        private set
    var height = 1
        private set

    /**
     * View pixels per radian at the view's centre: one view pixel is the angle one pixel of the
     * glasses covers there (the plan, 4.1). About 2430 on the Beast (50° across the diagonal).
     */
    val pxPerRad: Float get() = width / 2f / tanHalfH

    /** A shift of the whole picture, in pixels (x right, y down): puts a window on whole pixels. */
    var shiftX = 0f
        private set
    var shiftY = 0f
        private set

    /**
     * The lens: [fovDiagonalDeg] across the diagonal of a picture [width] x [height] pixels. The
     * horizontal and vertical fields of view follow from the picture's real aspect, never from a
     * setting: a world-locked thing stays still only when they match the optics.
     */
    fun setLens(fovDiagonalDeg: Float, width: Int, height: Int) {
        this.width = width.coerceAtLeast(1); this.height = height.coerceAtLeast(1)
        val t = tan(Math.toRadians(fovDiagonalDeg / 2.0)).toFloat()
        val d = hypot(this.width.toFloat(), this.height.toFloat())
        tanHalfH = t * this.width / d
        tanHalfV = t * this.height / d
        projection.fill(0f)
        projection[0] = 1f / tanHalfH
        projection[5] = 1f / tanHalfV
        projection[10] = -(FAR + NEAR) / (FAR - NEAR)
        projection[11] = -1f
        projection[14] = -2f * FAR * NEAR / (FAR - NEAR)
        update()
    }

    /**
     * The head's orientation [q] (`[w, x, y, z]`, head to world), with the wearer's offsets: the
     * picture as if the head were [pitchOffsetDeg] higher (in the world: a reclined body, whatever
     * the heading) and [rollOffsetDeg] turned (in the head: glasses that sit tilted stay tilted the
     * same way whichever way the head turns), `Rx(pitch) · q · Rz(roll)`. The view turns the world
     * the other way: its matrix is the transpose of the head's rotation.
     */
    fun setPose(q: FloatArray, pitchOffsetDeg: Float = 0f, rollOffsetDeg: Float = 0f) {
        if (pitchOffsetDeg != 0f || rollOffsetDeg != 0f) {
            Quat.fromAxisAngle(1f, 0f, 0f, Math.toRadians(pitchOffsetDeg.toDouble()).toFloat(), offset)
            Quat.mul(offset, q, tmp)
            Quat.fromAxisAngle(0f, 0f, 1f, Math.toRadians(rollOffsetDeg.toDouble()).toFloat(), offset)
            Quat.mul(tmp, offset, head)
        } else {
            head[0] = q[0]; head[1] = q[1]; head[2] = q[2]; head[3] = q[3]
        }
        val w = head[0]; val x = head[1]; val y = head[2]; val z = head[3]
        // The rotation of the head, row r and column c; the view is its transpose, which in
        // column-major order is the rows of that rotation one after the other.
        view[0] = 1 - 2 * (y * y + z * z); view[1] = 2 * (x * y - w * z); view[2] = 2 * (x * z + w * y)
        view[4] = 2 * (x * y + w * z); view[5] = 1 - 2 * (x * x + z * z); view[6] = 2 * (y * z - w * x)
        view[8] = 2 * (x * z - w * y); view[9] = 2 * (y * z + w * x); view[10] = 1 - 2 * (x * x + y * y)
        update()
    }

    /** Shifts the whole picture by ([dx], [dy]) pixels (x right, y down); 0, 0 for none. */
    fun setShift(dx: Float, dy: Float) {
        shiftX = dx; shiftY = dy
        update()
    }

    private fun update() {
        mul(projection, view, mvp)
        // A shift in pixels is a translation in normalised device coordinates: x' = x + s·w.
        if (shiftX != 0f || shiftY != 0f) {
            val sx = 2f * shiftX / width; val sy = -2f * shiftY / height
            for (c in 0 until 4) { mvp[c * 4] += sx * mvp[c * 4 + 3]; mvp[c * 4 + 1] += sy * mvp[c * 4 + 3] }
        }
    }

    /**
     * Into [out]: the matrix that draws a window, the square (-1..1, -1..1) in its own plane, as
     * a flat rectangle facing the wearer at [yawDeg] (+ left) and [pitchDeg] (+ up), touching the
     * unit sphere at its centre, [widthPx] x [heightPx] view pixels big.
     *
     * [offsetXPx] and [offsetYPx] (x right, y up) move the rectangle in that plane: a window's
     * handle bar is in the window's plane, under it. [tiltDeg] turns the rectangle about its own
     * horizontal axis, its top away from the wearer (the dock).
     */
    fun windowMatrix(
        yawDeg: Float, pitchDeg: Float, widthPx: Float, heightPx: Float, out: FloatArray,
        offsetXPx: Float = 0f, offsetYPx: Float = 0f, tiltDeg: Float = 0f,
    ) {
        val yaw = Math.toRadians(yawDeg.toDouble()); val pitch = Math.toRadians(pitchDeg.toDouble())
        val cy = cos(yaw).toFloat(); val sy = sin(yaw).toFloat()
        val cp = cos(pitch).toFloat(); val sp = sin(pitch).toFloat()
        val hw = widthPx / 2f / pxPerRad; val hh = heightPx / 2f / pxPerRad
        val ox = offsetXPx / pxPerRad; val oy = offsetYPx / pxPerRad
        // The plane's axes in the world: R = Ry(yaw) · Rx(pitch) gives x, y and its normal z.
        val xx = cy; val xy = 0f; val xz = -sy
        val yx = sy * sp; val yy = cp; val yz = cy * sp
        val zx = sy * cp; val zy = -sp; val zz = cy * cp
        // Tilted about x: its y leans toward -z (away from the wearer), its normal follows.
        val tilt = Math.toRadians(tiltDeg.toDouble())
        val ct = cos(tilt).toFloat(); val st = sin(tilt).toFloat()
        // model = R · translate(ox, oy, -1) · Rx(tilt) · scale(hw, hh, 1), column by column.
        model.fill(0f)
        model[0] = xx * hw; model[1] = xy * hw; model[2] = xz * hw
        model[4] = (ct * yx - st * zx) * hh; model[5] = (ct * yy - st * zy) * hh; model[6] = (ct * yz - st * zz) * hh
        model[8] = st * yx + ct * zx; model[9] = st * yy + ct * zy; model[10] = st * yz + ct * zz
        model[12] = -zx + ox * xx + oy * yx; model[13] = -zy + ox * xy + oy * yy; model[14] = -zz + ox * xz + oy * yz
        model[15] = 1f
        mul(mvp, model, out)
    }

    /**
     * Into [out]: the matrix that draws the square (-1..1, -1..1) as a rectangle fixed on the
     * picture, [leftPx] and [topPx] from its top-left corner, [widthPx] x [heightPx] big: it does
     * not move with the head (the status line).
     */
    fun screenMatrix(leftPx: Float, topPx: Float, widthPx: Float, heightPx: Float, out: FloatArray) {
        out.fill(0f)
        out[0] = widthPx / width
        out[5] = heightPx / height
        out[10] = 1f
        out[12] = (leftPx + widthPx / 2f) / width * 2f - 1f
        out[13] = 1f - (topPx + heightPx / 2f) / height * 2f
        out[15] = 1f
    }

    /**
     * Into [out]: as [screenMatrix], a rectangle [widthPx] x [heightPx] fixed on the picture, with
     * its centre at ([centerX], [centerY]) and turned [angleRad] counterclockwise (a marker's arrow).
     */
    fun screenMatrixTurned(centerX: Float, centerY: Float, widthPx: Float, heightPx: Float, angleRad: Float, out: FloatArray) {
        val c = kotlin.math.cos(angleRad); val s = kotlin.math.sin(angleRad)
        out.fill(0f)
        out[0] = c * widthPx / width; out[1] = s * widthPx / height
        out[4] = -s * heightPx / width; out[5] = c * heightPx / height
        out[10] = 1f
        out[12] = centerX / width * 2f - 1f
        out[13] = 1f - centerY / height * 2f
        out[15] = 1f
    }

    /**
     * Into [out]: the world direction (unit length) of the picture's pixel ([px], [py]) from its
     * top-left corner, as the last [setPose] and [setShift] draw it: where a cursor there points.
     */
    fun ray(px: Float, py: Float, out: FloatArray) {
        val dx = (2f * (px - shiftX) / width - 1f) * tanHalfH
        val dy = (1f - 2f * (py - shiftY) / height) * tanHalfV
        val dz = -1f
        // The view is the head's rotation transposed: back to the world with the rotation itself.
        for (i in 0 until 3) out[i] = view[i * 4] * dx + view[i * 4 + 1] * dy + view[i * 4 + 2] * dz
        val n = kotlin.math.sqrt(out[0] * out[0] + out[1] * out[1] + out[2] * out[2])
        out[0] /= n; out[1] /= n; out[2] /= n
    }

    /**
     * Where the world direction ([x], [y], [z]) lands on the picture: [out] gets x and y from -1
     * (left, bottom) to 1 (right, top). False when it is behind the wearer.
     */
    fun project(x: Float, y: Float, z: Float, out: FloatArray): Boolean = projectWith(mvp, x, y, z, 1f, out)

    companion object {
        /** Everything in XR Space v1 is on the unit sphere around the camera (no distance, see the plan's decision 3). */
        const val NEAR = 0.1f
        const val FAR = 10f

        /**
         * The angle between the orientations [a] and [b] (`[w, x, y, z]`), in degrees. Exact for tiny
         * angles too (acos of a dot product can't tell 0.05° from nothing in floats).
         */
        fun angleDeg(a: FloatArray, b: FloatArray): Float {
            val aw = a[0].toDouble(); val ax = -a[1].toDouble(); val ay = -a[2].toDouble(); val az = -a[3].toDouble()
            val bw = b[0].toDouble(); val bx = b[1].toDouble(); val by = b[2].toDouble(); val bz = b[3].toDouble()
            // conj(a) · b: the turn from a to b.
            val rw = aw * bw - ax * bx - ay * by - az * bz
            val rx = aw * bx + ax * bw + ay * bz - az * by
            val ry = aw * by - ax * bz + ay * bw + az * bx
            val rz = aw * bz + ax * by - ay * bx + az * bw
            return Math.toDegrees(2.0 * kotlin.math.atan2(kotlin.math.sqrt(rx * rx + ry * ry + rz * rz), kotlin.math.abs(rw))).toFloat()
        }

        /**
         * Where the ray from the camera along [d] (unit length) meets the plane of the rectangle that
         * [windowMatrix] draws with the same [yawDeg], [pitchDeg], offsets and [tiltDeg]: [out] gets
         * the point in that plane, in view pixels from the rectangle's centre (x right, y up). False
         * when the ray runs along the plane or away from it. Whether the point is inside the
         * rectangle is the caller's test.
         */
        fun hitPlane(
            d: FloatArray, yawDeg: Float, pitchDeg: Float, pxPerRad: Float, out: FloatArray,
            offsetXPx: Float = 0f, offsetYPx: Float = 0f, tiltDeg: Float = 0f,
        ): Boolean {
            val yaw = Math.toRadians(yawDeg.toDouble()); val pitch = Math.toRadians(pitchDeg.toDouble())
            val cy = cos(yaw).toFloat(); val sy = sin(yaw).toFloat()
            val cp = cos(pitch).toFloat(); val sp = sin(pitch).toFloat()
            // The plane's axes, as in windowMatrix.
            val xx = cy; val xy = 0f; val xz = -sy
            val yx = sy * sp; val yy = cp; val yz = cy * sp
            val zx = sy * cp; val zy = -sp; val zz = cy * cp
            val t0 = Math.toRadians(tiltDeg.toDouble())
            val ct = cos(t0).toFloat(); val st = sin(t0).toFloat()
            val ux = xx; val uy = xy; val uz = xz
            val vx = ct * yx - st * zx; val vy = ct * yy - st * zy; val vz = ct * yz - st * zz
            val nx = st * yx + ct * zx; val ny = st * yy + ct * zy; val nz = st * yz + ct * zz
            val ox = offsetXPx / pxPerRad; val oy = offsetYPx / pxPerRad
            val px = -zx + ox * xx + oy * yx; val py = -zy + ox * xy + oy * yy; val pz = -zz + ox * xz + oy * yz
            val dn = d[0] * nx + d[1] * ny + d[2] * nz
            if (kotlin.math.abs(dn) < 1e-5f) return false
            val t = (px * nx + py * ny + pz * nz) / dn
            if (t <= 0f) return false
            val lx = d[0] * t - px; val ly = d[1] * t - py; val lz = d[2] * t - pz
            out[0] = (lx * ux + ly * uy + lz * uz) * pxPerRad
            out[1] = (lx * vx + ly * vy + lz * vz) * pxPerRad
            return true
        }

        /** [out] = [a] · [b], 4x4 column-major; [out] must be neither. */
        fun mul(a: FloatArray, b: FloatArray, out: FloatArray) {
            for (c in 0 until 4) for (r in 0 until 4) {
                var s = 0f
                for (k in 0 until 4) s += a[k * 4 + r] * b[c * 4 + k]
                out[c * 4 + r] = s
            }
        }

        /**
         * Whether the square (-1..1, -1..1) drawn through [m] covers part of the rectangle ([left],
         * [top]) to ([right], [bottom]) of a picture [viewW] x [viewH] pixels: the box around the
         * square as projected. The part of the square behind the wearer is cut off first, so a
         * window with a far corner behind and a strip in view still counts as in view.
         */
        fun quadOverlaps(m: FloatArray, viewW: Int, viewH: Int, left: Float, top: Float, right: Float, bottom: Float): Boolean {
            var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
            var any = false
            fun add(cx: Float, cy: Float, cw: Float) {
                val x = (cx / cw + 1f) / 2f * viewW
                val y = (1f - cy / cw) / 2f * viewH
                x0 = minOf(x0, x); x1 = maxOf(x1, x); y0 = minOf(y0, y); y1 = maxOf(y1, y)
                any = true
            }
            // The corners in order around the square; each edge from one to the next.
            for (k in 0 until 4) {
                val ax = QUAD_X[k]; val ay = QUAD_Y[k]; val bx = QUAD_X[(k + 1) % 4]; val by = QUAD_Y[(k + 1) % 4]
                val acx = m[0] * ax + m[4] * ay + m[12]; val acy = m[1] * ax + m[5] * ay + m[13]; val acw = m[3] * ax + m[7] * ay + m[15]
                val bcx = m[0] * bx + m[4] * by + m[12]; val bcy = m[1] * bx + m[5] * by + m[13]; val bcw = m[3] * bx + m[7] * by + m[15]
                if (acw > NEAR_W) add(acx, acy, acw)
                if ((acw > NEAR_W) != (bcw > NEAR_W)) {
                    val t = (NEAR_W - acw) / (bcw - acw)
                    add(acx + (bcx - acx) * t, acy + (bcy - acy) * t, NEAR_W)
                }
            }
            return any && x0 < right && x1 > left && y0 < bottom && y1 > top
        }

        private val QUAD_X = floatArrayOf(-1f, 1f, 1f, -1f)
        private val QUAD_Y = floatArrayOf(-1f, -1f, 1f, 1f)
        /** Where a square is cut off in front of the wearer, in clip space's w. */
        private const val NEAR_W = 1e-4f

        /** The point ([x], [y], [z], [w]) through [m], in normalised device coordinates; false behind the camera. */
        fun projectWith(m: FloatArray, x: Float, y: Float, z: Float, w: Float, out: FloatArray): Boolean {
            val cx = m[0] * x + m[4] * y + m[8] * z + m[12] * w
            val cy = m[1] * x + m[5] * y + m[9] * z + m[13] * w
            val cw = m[3] * x + m[7] * y + m[11] * z + m[15] * w
            if (cw <= 0f) return false
            out[0] = cx / cw; out[1] = cy / cw
            return true
        }
    }
}
