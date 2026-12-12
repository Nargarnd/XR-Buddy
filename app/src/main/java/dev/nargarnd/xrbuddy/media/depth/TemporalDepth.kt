package dev.nargarnd.xrbuddy.media.depth

/**
 * Keeps a depth map steady over time where the picture is still (#56). The model gives each frame
 * its own map, and on a still part of the picture those maps differ by several levels from frame to
 * frame (video noise, compression): seen in 3D that is a shimmer of the relief. So each new map is
 * blended with the steady map from before, as far as the picture did not change there; where it
 * changed (something moved, a cut, a pan), and where the depth itself jumps, the new map is taken
 * as it is, so nothing that moves lags behind.
 *
 * How much is kept is decided per block of [BLOCK] x [BLOCK] values, from the block's mean change of
 * the picture and of the depth, and the blocks' shares are interpolated between their centres:
 * neighbouring values get nearly the same share. Decided value by value, the shares followed the
 * picture's grain and texture, old and new depth ended up side by side, and the view synthesis
 * turned that speckle into visible artifacts (17 to 43 % more fine detail in the map than the
 * model's own, measured with tools/stereo-sim).
 *
 * Works on the normalised map (0..255, after [DepthNormalizer]'s range and curve, which are already
 * smoothed over time), so maps from frame to frame are on the same scale.
 *
 * Tuned with tools/stereo-sim on a gameplay clip (Ghost of Tsushima, 30 fps) and two clips of Tears
 * of Steel (24 fps): where the picture is still, the depth changed by 3.6, 12.6 and 14.6 levels a map
 * as the model gave it, and by 2.5, 9.0 and 11.2 as shown; where the picture moved, the shown map
 * was within 0.03 levels of the model's; the map's fine detail stayed at the model's (0.94-0.97 of
 * it). Fitting the whole map to the one before by one scale and offset (the model also rescales it
 * now and then) put 4 to 9 levels of lag on what moved.
 */
class TemporalDepth(
    /** Share of the steady map kept where the picture is still (0 = off). */
    private val keep: Float = KEEP,
) {
    private var steady = FloatArray(0)
    private var fresh = true
    /** Per block: its share of the steady map, and the depth change it saw. */
    private var share = FloatArray(0)
    private var depthDiff = FloatArray(0)
    /** Per column and per row: the two blocks between whose centres it lies, and how far (0..1). */
    private var col0 = IntArray(0); private var col1 = IntArray(0); private var colF = FloatArray(0)
    private var row0 = IntArray(0); private var row1 = IntArray(0); private var rowF = FloatArray(0)
    private var sizeW = 0; private var sizeH = 0

    fun reset() { fresh = true }

    /**
     * Blends the [width] x [height] values of [map] (0..255, unsigned) in place with the steady map.
     * [change]: the picture's mean luma change per block since the last map ([change] of the
     * companion, [blocksX] x [blocksY] blocks of [BLOCK] values), or null when that is not known
     * (the first map, after a cut): the map is then taken as it is.
     */
    fun apply(map: ByteArray, width: Int, height: Int, change: FloatArray?, reset: Boolean) {
        val n = width * height
        if (width != sizeW || height != sizeH) layout(width, height)
        val s = steady
        if (reset || fresh || change == null || keep <= 0f || change.size != share.size) {
            for (i in 0 until n) s[i] = (map[i].toInt() and 0xff).toFloat()
            fresh = false
            return
        }
        val bx = blocksX(width)
        val by = blocksY(height)
        // The depth change per block, as its mean.
        depthDiff.fill(0f)
        for (y in 0 until height) {
            val r = y * width
            val brow = (y / BLOCK) * bx
            for (x in 0 until width) {
                val d = (map[r + x].toInt() and 0xff).toFloat() - s[r + x]
                depthDiff[brow + x / BLOCK] += if (d < 0f) -d else d
            }
        }
        // Each block's share: kept where the picture is still and the depth changed by noise only.
        val stillSlope = 1f / (MOVING - STILL)
        val jumpSlope = 1f / (JUMP_FULL - JUMP)
        for (b in 0 until bx * by) {
            val cx = b % bx; val cy = b / bx
            val count = (minOf(BLOCK, width - cx * BLOCK) * minOf(BLOCK, height - cy * BLOCK)).toFloat()
            val still = (1f - (change[b] - STILL) * stillSlope).coerceIn(0f, 1f)
            val small = (1f - (depthDiff[b] / count - JUMP) * jumpSlope).coerceIn(0f, 1f)
            share[b] = keep * still * small
        }
        // Blend, each value with its share interpolated between the four nearest block centres.
        for (y in 0 until height) {
            val r = y * width
            val r0 = row0[y] * bx; val r1 = row1[y] * bx; val fy = rowF[y]
            for (x in 0 until width) {
                val c0 = col0[x]; val c1 = col1[x]; val fx = colF[x]
                val top = share[r0 + c0] + (share[r0 + c1] - share[r0 + c0]) * fx
                val bottom = share[r1 + c0] + (share[r1 + c1] - share[r1 + c0]) * fx
                val w = top + (bottom - top) * fy
                val d = (map[r + x].toInt() and 0xff).toFloat()
                val v = d + w * (s[r + x] - d)
                s[r + x] = v
                map[r + x] = (v + 0.5f).toInt().coerceIn(0, 255).toByte()
            }
        }
    }

    private fun layout(width: Int, height: Int) {
        sizeW = width; sizeH = height
        steady = FloatArray(width * height)
        fresh = true
        val bx = blocksX(width); val by = blocksY(height)
        share = FloatArray(bx * by)
        depthDiff = FloatArray(bx * by)
        fun axis(size: Int, blocks: Int, i0: IntArray, i1: IntArray, f: FloatArray) {
            for (p in 0 until size) {
                val g = (p + 0.5f) / BLOCK - 0.5f
                val a = g.toInt().coerceIn(0, blocks - 1)
                i0[p] = a
                i1[p] = (a + 1).coerceAtMost(blocks - 1)
                f[p] = (g - a).coerceIn(0f, 1f)
            }
        }
        col0 = IntArray(width); col1 = IntArray(width); colF = FloatArray(width)
        row0 = IntArray(height); row1 = IntArray(height); rowF = FloatArray(height)
        axis(width, bx, col0, col1, colF)
        axis(height, by, row0, row1, rowF)
    }

    companion object {
        /**
         * Share of the steady map kept where the picture is still: at 30 maps a second the steady
         * map follows a lasting change of depth the picture does not show within about 0.15 s
         * (63 %), and noise from map to map shrinks to about a third.
         */
        const val KEEP = 0.8f
        /** Size of the blocks the share is decided for, in values of the map. */
        const val BLOCK = 8
        /** A block's mean luma change (0..255) up to which the picture there counts as still. */
        const val STILL = 2f
        /** A block's mean luma change from which it counts as moved: nothing of the steady map is kept. */
        const val MOVING = 8f
        /** A block's mean depth change (0..255) up to which it counts as noise: the model's own is often 12 a map. */
        const val JUMP = 20f
        /** A block's mean depth change from which it is new depth: nothing of the steady map is kept. */
        const val JUMP_FULL = 48f

        fun blocksX(width: Int) = (width + BLOCK - 1) / BLOCK
        fun blocksY(height: Int) = (height + BLOCK - 1) / BLOCK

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
         * [out] = the mean luma change (0..255) from [before] to [now] in each block of [BLOCK] x
         * [BLOCK] values of the [w] x [h] picture ([blocksX] x [blocksY] blocks, row by row). A mean
         * over a block evens out the picture's grain, which a value's own change is full of. Pure.
         */
        fun change(now: ByteArray, before: ByteArray, w: Int, h: Int, out: FloatArray) {
            val bx = blocksX(w)
            out.fill(0f)
            for (y in 0 until h) {
                val r = y * w
                val brow = (y / BLOCK) * bx
                for (x in 0 until w) {
                    val d = (now[r + x].toInt() and 0xff) - (before[r + x].toInt() and 0xff)
                    out[brow + x / BLOCK] += (if (d < 0) -d else d).toFloat()
                }
            }
            val by = blocksY(h)
            for (b in 0 until bx * by) {
                val cx = b % bx; val cy = b / bx
                out[b] /= (minOf(BLOCK, w - cx * BLOCK) * minOf(BLOCK, h - cy * BLOCK)).toFloat()
            }
        }
    }
}
