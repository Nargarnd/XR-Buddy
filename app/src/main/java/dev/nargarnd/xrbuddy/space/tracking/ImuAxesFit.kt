package dev.nargarnd.xrbuddy.space.tracking

import dev.nargarnd.xrbuddy.glasses.ImuAxes
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.sqrt

/**
 * The IMU axes that Check head tracking's three moves show (#195). Each move turns the head about
 * one axis of the app's frame: turn left about +y, look up about +x, tilt left about +z
 * ([HeadCheck.Move]). The axis that turned most in a move, with its sign, is that app axis. The
 * moves were read with known axes, so the sensor's axis behind each is known too, and the three
 * give a mapping.
 *
 * The mapping must be a rotation: each sensor axis once, and no mirror. A move made the wrong way
 * gives a mirror, and two moves about one axis give an axis used twice: then there is no mapping.
 * Two moves made the wrong way give a rotation, so gravity in the still part must also be up with
 * the mapping.
 *
 * No Android here: the unit tests reach all of it.
 */
object ImuAxesFit {
    sealed interface Result {
        /** The moves give [axes]. */
        data class Found(val axes: ImuAxes) : Result
        /** The moves give no mapping: [reason] says why. */
        data class NotFound(val reason: String) : Result
    }

    /**
     * @param read the axes the samples of the moves were read with
     * @param moves the turn of each move about the app's x, y and z as read, in degrees ([HeadCheck.Turn.degrees])
     * @param gravity the accelerometer's mean in the still part (the glasses lie as worn), as read
     *   with [read]. The found axes must put it within [UP_TOLERANCE_DEG] of the app's up: two
     *   moves made the wrong way (a turn right and a look down) also give a rotation, and only
     *   gravity tells it from a turned sensor.
     */
    fun fit(read: ImuAxes, moves: Map<HeadCheck.Move, FloatArray>, gravity: FloatArray): Result {
        val found = when (val r = axes(read, moves)) {
            is Result.NotFound -> return r
            is Result.Found -> r.axes
        }
        val up = fromUpDeg(found, toSensor(read, gravity))
            ?: return Result.NotFound("the accelerometer read nothing while the glasses lay still")
        if (up > UP_TOLERANCE_DEG) return Result.NotFound("the moves do not agree with gravity (%.0f° from up with these axes). Run the check again".format(java.util.Locale.US, up))
        return Result.Found(found)
    }

    /** [v] as read with [read], back in the sensor's own axes. */
    private fun toSensor(read: ImuAxes, v: FloatArray): FloatArray {
        val s = FloatArray(3)
        for (i in 0..2) { val a = read.axis(i); s[abs(a) - 1] = if (a < 0) -v[i] else v[i] }
        return s
    }

    /** The angle of the sensor's [s] from the app's +y when read with [axes]; null when [s] is about zero. */
    private fun fromUpDeg(axes: ImuAxes, s: FloatArray): Double? {
        val x = axes.x(s[0], s[1], s[2]).toDouble(); val y = axes.y(s[0], s[1], s[2]).toDouble(); val z = axes.z(s[0], s[1], s[2]).toDouble()
        val norm = sqrt(x * x + y * y + z * z)
        if (norm < 1e-3) return null
        return Math.toDegrees(acos((y / norm).coerceIn(-1.0, 1.0)))
    }

    /** The mapping the three moves give, gravity aside. */
    private fun axes(read: ImuAxes, moves: Map<HeadCheck.Move, FloatArray>): Result {
        val pick = IntArray(3)
        for (move in HeadCheck.Move.entries) {
            val deg = moves[move] ?: return Result.NotFound("${move.short}: not made")
            val most = (0..2).maxByOrNull { abs(deg[it]) } ?: 0
            val size = abs(deg[most])
            if (size < HeadCheck.MIN_MOVE_DEG) return Result.NotFound("${move.short}: no turn seen")
            if (size > HeadCheck.MAX_MOVE_DEG) return Result.NotFound("${move.short}: more than a head can turn")
            val second = (0..2).filter { it != most }.maxOf { abs(deg[it]) }
            if (second > size * MIXED) return Result.NotFound("${move.short}: it turned about two axes at once. Make one move at a time")
            pick[move.axis] = if (deg[most] > 0) read.axis(most) else -read.axis(most)
        }
        if (pick.map { abs(it) }.toSet().size != 3) return Result.NotFound("two moves turned about the same axis of the sensor")
        return ImuAxes.orNull(pick[0], pick[1], pick[2])?.let { Result.Found(it) }
            ?: Result.NotFound("the moves give a mirror, not a rotation: one move was made the wrong way")
    }

    /**
     * How large the second largest turn of a move may be, against the largest: a look up made with
     * a turn of the head too would name no axis clearly.
     */
    const val MIXED = 0.5f

    /** Degrees: how far gravity in the still part may be from the app's up with the found axes. The glasses lie about level, as worn. */
    const val UP_TOLERANCE_DEG = 45.0
}
