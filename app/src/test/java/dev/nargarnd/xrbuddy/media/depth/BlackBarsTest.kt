package dev.nargarnd.xrbuddy.media.depth

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Black bars from the sampled luma of the model's input, kept steady over frames. */
class BlackBarsTest {
    // The video model's input, sampled every 4th row and column as DepthEngine does.
    private val w = 546
    private val h = 308
    private val step = 4

    /** Brightest luma per sampled row and column of a picture lit inside [box], black outside. */
    private fun frame(box: IntArray?, inside: Int = 120): Pair<IntArray, IntArray> {
        val rows = IntArray((h + step - 1) / step)
        val cols = IntArray((w + step - 1) / step)
        for (y in 0 until h step step) for (x in 0 until w step step) {
            val lit = box == null || (x >= box[0] && x < box[2] && y >= box[1] && y < box[3])
            val l = if (lit) inside else 2
            if (l > rows[y / step]) rows[y / step] = l
            if (l > cols[x / step]) cols[x / step] = l
        }
        return rows to cols
    }

    private fun BlackBars.feed(box: IntArray?, cut: Boolean = false, inside: Int = 120) {
        val (rows, cols) = frame(box, inside)
        update(rows, cols, cut)
    }

    @Test fun aLetterboxIsFound() {
        val b = BlackBars(w, h, step)
        b.feed(intArrayOf(0, 40, w, 268))
        // Widened to the samples on either side of each edge: the edge lies somewhere in between.
        assertArrayEquals(intArrayOf(0, 37, w, 268), b.box)
    }

    @Test fun aPillarboxIsFound() {
        val b = BlackBars(w, h, step)
        b.feed(intArrayOf(68, 0, 478, h))
        assertArrayEquals(intArrayOf(65, 0, 480, h), b.box)
    }

    @Test fun aDarkBandOnOneSideIsNoBar() {
        val b = BlackBars(w, h, step)
        b.feed(intArrayOf(0, 0, w, 200)) // dark ground at the bottom of a night scene
        assertNull(b.box)
    }

    @Test fun aDarkStripOnOneEdgeOnlyIsNoBar() {
        val b = BlackBars(w, h, step)
        b.feed(intArrayOf(0, 0, 538, h)) // two samples dark on the right, none on the left: within the pair tolerance
        assertNull(b.box)
    }

    @Test fun aThinDarkBorderIsNoBar() {
        val b = BlackBars(w, h, step)
        b.feed(intArrayOf(4, 0, 542, h)) // an interface's dark one-sample border on both sides
        assertNull(b.box)
    }

    @Test fun barsThatWouldLeaveLittlePictureAreADarkScene() {
        val b = BlackBars(w, h, step)
        b.feed(intArrayOf(0, 40, w, 268))
        b.feed(intArrayOf(0, 120, w, 188)) // a sliver of light in the middle of a dark shot
        assertArrayEquals(intArrayOf(0, 37, w, 268), b.box)
    }

    @Test fun aBlackFrameKeepsTheBars() {
        val b = BlackBars(w, h, step)
        b.feed(intArrayOf(0, 40, w, 268))
        b.feed(intArrayOf(0, 40, w, 268), inside = 3) // a fade to black
        assertArrayEquals(intArrayOf(0, 37, w, 268), b.box)
    }

    @Test fun newBarsTakeAFewFramesOrACut() {
        val b = BlackBars(w, h, step)
        b.feed(intArrayOf(0, 40, w, 268))
        repeat(BlackBars.AGREE - 1) { b.feed(null) }
        assertArrayEquals("not yet", intArrayOf(0, 37, w, 268), b.box)
        b.feed(null)
        assertNull("after ${BlackBars.AGREE} frames", b.box)
        b.feed(intArrayOf(0, 40, w, 268), cut = true)
        assertArrayEquals("at once at a cut", intArrayOf(0, 37, w, 268), b.box)
    }
}
