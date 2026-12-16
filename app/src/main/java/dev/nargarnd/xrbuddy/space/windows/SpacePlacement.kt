package dev.nargarnd.xrbuddy.space.windows

import kotlin.math.abs
import kotlin.math.atan

/**
 * Where a new window goes on the ring at the horizon (the plan, 5.3). Angles in degrees, yaw
 * positive to the left, as everywhere in the space.
 *
 * The first window goes straight ahead, or where the head looks if it is turned well away. A next
 * one goes where the head looks if that is empty space, else into the first free place beside the
 * window nearest to the gaze: to its right, unless the gaze is clearly to its left.
 */
object SpacePlacement {
    /** (ref) The gap between two windows. */
    const val GAP_DEG = 3.5f

    /** (ref) The first window goes straight ahead while the head looks less than this far to a side. */
    const val AHEAD_DEG = 12f

    /** (ref) The gaze is on empty space this many window spacings from the nearest window. */
    const val EMPTY_SPACINGS = 1.15f

    /** (ref) A place is free when every window is at least this many spacings away. */
    const val MIN_GAP_SPACINGS = 0.8f

    /** (ref) The gaze must be this far left of the nearest window for the next to go to its left. */
    const val LEFT_BIAS_DEG = 8f

    /** Places tried on each side of the nearest window. */
    const val STEPS = 12

    /** The angle a window [widthPx] view pixels wide covers, with [pxPerRad] view pixels per radian. */
    fun widthDeg(widthPx: Float, pxPerRad: Float): Float =
        Math.toDegrees(2.0 * atan(widthPx / (2.0 * pxPerRad))).toFloat()

    /** [a] in (-180, 180]. */
    fun wrap(a: Float): Float {
        var r = a % 360f
        if (r > 180f) r -= 360f
        if (r <= -180f) r += 360f
        return r
    }

    /** The angle between two yaws, in [0, 180]. */
    fun distance(a: Float, b: Float): Float = abs(wrap(a - b))

    /**
     * The yaw of a new window [widthDeg] wide, for a head looking at [gazeYawDeg], beside windows at
     * [yaws].
     */
    fun yawFor(gazeYawDeg: Float, widthDeg: Float, yaws: List<Float>): Float {
        val gaze = wrap(gazeYawDeg)
        if (yaws.isEmpty()) return if (abs(gaze) >= AHEAD_DEG) gaze else 0f
        val spacing = widthDeg + GAP_DEG
        val nearest = yaws.minBy { distance(it, gaze) }
        if (distance(nearest, gaze) >= EMPTY_SPACINGS * spacing) return gaze
        // Worked out with yaw positive to the right, the way the steps are read: right first.
        val g = -gaze
        val n = -nearest
        val rightFirst = g >= n - LEFT_BIAS_DEG
        val steps = (1..STEPS).map { if (rightFirst) it else -it } + (1..STEPS).map { if (rightFirst) -it else it }
        val free = steps.asSequence().map { n + it * spacing }
            .firstOrNull { y -> yaws.all { distance(-it, y) >= MIN_GAP_SPACINGS * spacing } }
        return wrap(-(free ?: (yaws.maxOf { -it } + spacing)))
    }
}
