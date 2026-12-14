package dev.nargarnd.xrbuddy.space.tracking

/**
 * Puts the glasses' timestamps on the phone's clock. A sample says when it was taken by the
 * glasses' own clock, and the phone knows when it arrived by its own: the difference is the offset
 * between the two clocks plus the time the sample took to arrive, which varies.
 *
 * The offset used is the **smallest** difference seen in the last [windowNs]: the samples that
 * arrived fastest show the offset with the least delay added. The window lets the offset follow
 * the slow drift between the two clocks. One thread feeds it; [offsetNs] can be read from any.
 */
class SampleClock(windowNs: Long = 5_000_000_000L) {
    private val bucketNs = windowNs / BUCKETS
    private val min = LongArray(BUCKETS) { Long.MAX_VALUE }
    private val slot = LongArray(BUCKETS) { Long.MIN_VALUE }

    /** Phone time minus glasses time, in nanoseconds; 0 before the first sample ([known]). */
    @Volatile var offsetNs = 0L
        private set

    @Volatile var known = false
        private set

    /** The delay of the last sample beyond the fastest of the window, in nanoseconds: the transport's jitter. */
    @Volatile var lastLateNs = 0L
        private set

    fun add(tNs: Long, arrivedNs: Long) {
        val diff = arrivedNs - tNs
        val now = arrivedNs / bucketNs
        val i = Math.floorMod(now, BUCKETS.toLong()).toInt()
        if (slot[i] != now) { slot[i] = now; min[i] = diff } else if (diff < min[i]) min[i] = diff
        var best = Long.MAX_VALUE
        for (k in 0 until BUCKETS) if (slot[k] > now - BUCKETS && min[k] < best) best = min[k]
        offsetNs = best
        known = true
        lastLateNs = diff - best
    }

    /** Forgets every offset seen: the glasses' clock started again (a re-plug powers them off). */
    fun reset() {
        min.fill(Long.MAX_VALUE); slot.fill(Long.MIN_VALUE)
        known = false
    }

    /** When a sample taken at [tNs] on the glasses' clock was taken, on the phone's. */
    fun toPhone(tNs: Long): Long = tNs + offsetNs

    private companion object {
        const val BUCKETS = 5
    }
}
