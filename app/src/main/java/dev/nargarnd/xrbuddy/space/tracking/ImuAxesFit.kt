package dev.nargarnd.xrbuddy.space.tracking

import dev.nargarnd.xrbuddy.glasses.ImuAxes
import kotlin.math.abs

/**
 * The IMU axes that Check head tracking's three moves show (#195). Each move turns the head about
 * one axis of the app's frame: turn left about +y, look up about +x, tilt left about +z
 * ([HeadCheck.Move]). The axis that turned most in a move, with its sign, is that app axis. The
 * moves were read with known axes, so the sensor's axis behind each is known too, and the three
 * give a mapping.
 *
 * The mapping must be a rotation: each sensor axis once, and no mirror. A move made the wrong way
 * gives a mirror, and two moves about one axis give an axis used twice: then there is no mapping.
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
     */
    fun fit(read: ImuAxes, moves: Map<HeadCheck.Move, FloatArray>): Result {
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
}
