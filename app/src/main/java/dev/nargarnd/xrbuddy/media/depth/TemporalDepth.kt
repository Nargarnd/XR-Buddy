package dev.nargarnd.xrbuddy.media.depth

/**
 * Keeps a depth map steady over time where the picture is still (#56). The model gives each frame
 * its own map, and on a still part of the picture those maps differ by a few levels from frame to
 * frame (video noise, compression): seen in 3D that is a shimmer of the relief. So each new map is
 * blended with the steady map from before, pixel by pixel, as far as the picture did not change
 * there; where it changed (something moved, a cut, a pan), and where the depth itself jumps, the
 * new map is taken as it is, so nothing that moves lags behind.
 *
 * Works on the normalised map (0..255, after [DepthNormalizer]'s range and curve, which are already
 * smoothed over time), so maps from frame to frame are on the same scale.
 *
 * Tuned with tools/stereo-sim on two clips of Tears of Steel (24 fps): where the picture is still,
 * the depth changed by 12.6 and 14.6 levels a map as the model gave it, and by 8.2 and 9.8 as
 * shown; where the picture moved, the shown map was the model's (0.01 levels apart). Fitting the
 * whole map to the one before by one scale and offset (the model also rescales it now and then)
 * took a little more flicker away, but put 4 to 9 levels of lag on what moved.
 */
class TemporalDepth(
    /** Share of the steady map kept where the picture is still (0 = off). */
    private val keep: Float = KEEP,
) {
    private var steady = FloatArray(0)
    private var fresh = true

    fun reset() { fresh = true }

    /**
     * Blends the first [n] values of [map] (0..255, unsigned) in place with the steady map.
     * [change]: for each value, how much the picture changed there since the last map (0..255 luma),
     * or null when that is not known (the first map, after a cut): the map is then taken as it is.
     */
    fun apply(map: ByteArray, n: Int, change: ByteArray?, reset: Boolean) {
        if (steady.size < n) { steady = FloatArray(n); fresh = true }
        val s = steady
        if (reset || fresh || change == null || keep <= 0f) {
            for (i in 0 until n) s[i] = (map[i].toInt() and 0xff).toFloat()
            fresh = false
            return
        }
        // Weights as two ramps, so there is no division per value.
        val stillSlope = 1f / (MOVING - STILL)
        val jumpSlope = 1f / (JUMP_FULL - JUMP)
        for (i in 0 until n) {
            val d = (map[i].toInt() and 0xff).toFloat()
            val c = (change[i].toInt() and 0xff).toFloat()
            val old = s[i]
            // 1 where the picture is still, 0 where it moved, a ramp between.
            val still = (1f - (c - STILL) * stillSlope).coerceIn(0f, 1f)
            // 1 for the small steps of noise, 0 for a jump the picture didn't show (a new near object).
            val diff = if (d > old) d - old else old - d
            val small = (1f - (diff - JUMP) * jumpSlope).coerceIn(0f, 1f)
            val w = keep * still * small
            val v = d + w * (old - d)
            s[i] = v
            map[i] = (v + 0.5f).toInt().coerceIn(0, 255).toByte()
        }
    }

    companion object {
        /**
         * Share of the steady map kept where the picture is still: at 30 maps a second the steady
         * map follows a lasting change of depth the picture does not show within about 0.15 s
         * (63 %), and noise from map to map shrinks to about a third.
         */
        const val KEEP = 0.8f
        /** Luma change (0..255) up to which the picture counts as still: video noise at the model's size. */
        const val STILL = 4f
        /** Luma change from which it counts as moved: nothing of the steady map is kept. */
        const val MOVING = 16f
        /** Depth change (0..255) up to which it counts as noise: the model's own varies by about 12 a map. */
        const val JUMP = 20f
        /** Depth change from which it is new depth: nothing of the steady map is kept. */
        const val JUMP_FULL = 48f

        /**
         * The luma (0..255) of each of the [px] values of a model input tensor [input], undoing its
         * normalisation (value / 255 - [mean]) / [std] per channel, into [out]. [planar]: [1, 3, H, W],
         * else [1, H, W, 3]. Pure.
         */
        fun lumaOfTensor(input: FloatArray, px: Int, planar: Boolean, mean: FloatArray, std: FloatArray, out: ByteArray) {
            val sR = std[0] * 255f; val oR = mean[0] * 255f + 0.5f
            val sG = std[1] * 255f; val oG = mean[1] * 255f + 0.5f
            val sB = std[2] * 255f; val oB = mean[2] * 255f + 0.5f
            for (i in 0 until px) {
                val r: Float; val g: Float; val b: Float
                if (planar) { r = input[i]; g = input[px + i]; b = input[2 * px + i] }
                else { r = input[3 * i]; g = input[3 * i + 1]; b = input[3 * i + 2] }
                val r8 = (r * sR + oR).toInt().coerceIn(0, 255)
                val g8 = (g * sG + oG).toInt().coerceIn(0, 255)
                val b8 = (b * sB + oB).toInt().coerceIn(0, 255)
                out[i] = ((77 * r8 + 150 * g8 + 29 * b8) shr 8).toByte()
            }
        }

        /** The luma (0..255) of each of the [px] pixels of [rgba] (4 bytes a pixel), into [out]. Pure. */
        fun lumaOfRgba(rgba: ByteArray, px: Int, out: ByteArray) {
            for (i in 0 until px) {
                val p = i * 4
                out[i] = ((77 * (rgba[p].toInt() and 0xff) + 150 * (rgba[p + 1].toInt() and 0xff) + 29 * (rgba[p + 2].toInt() and 0xff)) shr 8).toByte()
            }
        }

        /**
         * [out] = how much the luma changed from [before] to [now] at each of the [w] x [h] values,
         * the largest change of each value's 3x3 neighbourhood: a pixel next to something that moved
         * counts as moved too, so the edge of a moving object is never blended. [tmp]: scratch of
         * the same size. Pure.
         */
        fun change(now: ByteArray, before: ByteArray, w: Int, h: Int, out: ByteArray, tmp: ByteArray) {
            val n = w * h
            for (i in 0 until n) {
                val d = (now[i].toInt() and 0xff) - (before[i].toInt() and 0xff)
                out[i] = (if (d < 0) -d else d).toByte()
            }
            // The 3x3 largest as a row pass then a column pass.
            for (y in 0 until h) {
                val r = y * w
                for (x in 0 until w) {
                    var m = out[r + x].toInt() and 0xff
                    if (x > 0) m = maxOf(m, out[r + x - 1].toInt() and 0xff)
                    if (x < w - 1) m = maxOf(m, out[r + x + 1].toInt() and 0xff)
                    tmp[r + x] = m.toByte()
                }
            }
            for (y in 0 until h) {
                val r = y * w
                for (x in 0 until w) {
                    var m = tmp[r + x].toInt() and 0xff
                    if (y > 0) m = maxOf(m, tmp[r - w + x].toInt() and 0xff)
                    if (y < h - 1) m = maxOf(m, tmp[r + w + x].toInt() and 0xff)
                    out[r + x] = m.toByte()
                }
            }
        }
    }
}
