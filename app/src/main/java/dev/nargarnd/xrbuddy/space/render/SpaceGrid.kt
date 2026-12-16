package dev.nargarnd.xrbuddy.space.render

import kotlin.math.cos
import kotlin.math.sin

/**
 * The empty scene of XR Space: a world-locked grid on the unit sphere around the wearer, a line
 * every [STEP_DEG] of yaw and of pitch. The horizon and the line straight ahead (yaw 0) are kept
 * apart so that they can be drawn brighter. Lines as GL_LINES pairs of (x, y, z).
 */
object SpaceGrid {
    const val STEP_DEG = 10
    /** How far up and down the grid goes, in degrees. */
    const val PITCH_LIMIT_DEG = 70
    /** Segment length along a line, in degrees. */
    private const val SEGMENT_DEG = 2

    class Lines(val vertices: FloatArray, val gridCount: Int, val accentFirst: Int, val accentCount: Int)

    /** The world direction at [yawDeg] (+ to the left) and [pitchDeg] (+ up), the tracker's angles. */
    fun direction(yawDeg: Float, pitchDeg: Float, out: FloatArray, at: Int = 0) {
        val yaw = Math.toRadians(yawDeg.toDouble()); val pitch = Math.toRadians(pitchDeg.toDouble())
        out[at] = (-sin(yaw) * cos(pitch)).toFloat()
        out[at + 1] = sin(pitch).toFloat()
        out[at + 2] = (-cos(yaw) * cos(pitch)).toFloat()
    }

    fun build(): Lines {
        val grid = ArrayList<Float>()
        val accent = ArrayList<Float>()
        fun segment(to: MutableList<Float>, y0: Float, p0: Float, y1: Float, p1: Float) {
            val v = FloatArray(6)
            direction(y0, p0, v, 0); direction(y1, p1, v, 3)
            v.forEach { to.add(it) }
        }
        // Lines of equal yaw, from below to above.
        for (yaw in 0 until 360 step STEP_DEG) {
            val to = if (yaw == 0) accent else grid
            for (p in -PITCH_LIMIT_DEG until PITCH_LIMIT_DEG step SEGMENT_DEG) {
                segment(to, yaw.toFloat(), p.toFloat(), yaw.toFloat(), (p + SEGMENT_DEG).toFloat())
            }
        }
        // Lines of equal pitch, all the way round.
        for (pitch in -PITCH_LIMIT_DEG..PITCH_LIMIT_DEG step STEP_DEG) {
            val to = if (pitch == 0) accent else grid
            for (y in 0 until 360 step SEGMENT_DEG) {
                segment(to, y.toFloat(), pitch.toFloat(), (y + SEGMENT_DEG).toFloat(), pitch.toFloat())
            }
        }
        val all = (grid + accent).toFloatArray()
        return Lines(all, gridCount = grid.size / 3, accentFirst = grid.size / 3, accentCount = accent.size / 3)
    }
}
