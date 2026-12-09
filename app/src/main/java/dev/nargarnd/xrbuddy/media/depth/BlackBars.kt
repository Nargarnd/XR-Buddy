package dev.nargarnd.xrbuddy.media.depth

/**
 * Black bars in a film's picture (letterboxed, pillarboxed), found from the brightest luma of each
 * sampled row and column of the depth model's input, for [DepthNormalizer] to leave out.
 *
 * Bars come in pairs of the same size (the picture is centred), so a dark band on one side only, as
 * in a night scene or a dark interface, is not one. The answer is kept steady: a frame too dark to
 * tell (a fade, a black frame) keeps the last one, and a new one is taken only after [AGREE] frames
 * in a row agree on it, or at once at a scene cut. Bars that came and went would pull the depth
 * range back and forth, and the whole picture with it.
 */
class BlackBars(private val width: Int, private val height: Int, private val step: Int) {
    /** The picture inside the bars: left, top, right, bottom (right and bottom exclusive); null = no bars. */
    var box: IntArray? = null
        private set
    private var decided = false
    private var candidate: IntArray? = null
    private var agree = 0

    /** One frame: [rowMax] and [colMax] hold the brightest sampled luma (0..255) of every [step]-th row and column. */
    fun update(rowMax: IntArray, colMax: IntArray, cut: Boolean) {
        val found = find(rowMax, colMax) ?: return // too dark to tell: keep the last answer
        val next = found.takeIf { it.isNotEmpty() }
        when {
            cut || !decided -> { box = next; decided = true; candidate = null; agree = 0 }
            same(next, box) -> { candidate = null; agree = 0 }
            same(next, candidate) -> if (++agree >= AGREE) { box = next; candidate = null; agree = 0 }
            else -> { candidate = next; agree = 1 }
        }
    }

    /**
     * This frame's answer: null when it can't tell (nothing but dark, or bars that would leave too
     * little picture: a dark scene), empty for no bars, else the box.
     */
    internal fun find(rowMax: IntArray, colMax: IntArray): IntArray? {
        val (top, bottom) = span(rowMax, height) ?: return null
        val (left, right) = span(colMax, width) ?: return null
        if (top == 0 && bottom == height && left == 0 && right == width) return IntArray(0)
        if (bottom - top < MIN_CONTENT * height || right - left < MIN_CONTENT * width) return null
        return intArrayOf(left, top, right, bottom)
    }

    /**
     * The first to the last sample brighter than [BAR_LUMA], widened to the samples next to them
     * (the edge lies somewhere in between); the whole axis for bars that don't pair up (dark on one
     * side only, or much more on one side than the other) or are too thin to be bars (the dark border
     * of an interface); null for none.
     */
    private fun span(max: IntArray, size: Int): Pair<Int, Int>? {
        var a = 0
        while (a < max.size && max[a] <= BAR_LUMA) a++
        if (a == max.size) return null
        var b = max.size - 1
        while (max[b] <= BAR_LUMA) b--
        val tolerance = maxOf(PAIR_SAMPLES, (PAIR_SHARE * max.size).toInt())
        val end = max.size - 1 - b
        if (minOf(a, end) == 0 || kotlin.math.abs(a - end) > tolerance || maxOf(a, end) < MIN_BAR_SAMPLES) return 0 to size
        return maxOf(0, a * step - (step - 1)) to minOf(size, b * step + step)
    }

    /** Made for an input of this size. */
    fun matches(width: Int, height: Int) = width == this.width && height == this.height

    private fun same(a: IntArray?, b: IntArray?) = if (a == null || b == null) a == null && b == null else a.contentEquals(b)

    companion object {
        /** Brightest luma (0..255) a black bar may have: decoded bars are 0-4, dark scenes 10 and up. */
        const val BAR_LUMA = 10
        /** The two bars of a pair differ by at most this many samples, or this share of the samples. */
        const val PAIR_SAMPLES = 1
        const val PAIR_SHARE = 0.02f
        /** A bar is at least this many samples deep (about 5 px of the model's input). */
        const val MIN_BAR_SAMPLES = 2
        /** Bars leave at least this share of each dimension to the picture (a 2.39:1 film in 16:9: 74 %). */
        const val MIN_CONTENT = 0.4f
        /** Frames in a row that must agree on new bars. */
        const val AGREE = 3
    }
}
