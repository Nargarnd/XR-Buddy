package dev.nargarnd.xrbuddy.glasses

/**
 * When [GlassesController] reads all the values of the glasses again, and what a request with no
 * reply means (#253). Such a request ends the read, and a second read [retryMs] later asks for
 * everything: the glasses may only have been busy. A value with no reply in the two, while others
 * had one, is one these glasses don't give: it is asked [last] from then on, and causes no second read.
 */
class ReadPlan(private val retryMs: Long) {
    /** When the second read is due; 0 when none is. */
    @Volatile private var retryAt = 0L
    private var firstSilent = emptySet<GlassesValue>()
    private var model = 0

    /** The values these glasses did not answer for so far. Not on the caller's side to change. */
    val last: Set<GlassesValue> get() = never
    private val never = mutableSetOf<GlassesValue>()

    /** A link opened to the product [pid]: another model may answer other requests. */
    fun opened(pid: Int) {
        retryAt = 0L; firstSilent = emptySet()
        if (pid != model) never.clear()
        model = pid
    }

    /** The time for a read asked for at [asked], with a display mode that settles at [settled] (0 for none). Any thread. */
    fun due(asked: Long, settled: Long): Long = maxOf(asked, settled, retryAt)

    /** A read that begins at [now] is the second one, which asks for everything. */
    fun isSecond(now: Long): Boolean = retryAt in 1..now

    /**
     * A read ended at [now]; whether another one must follow ([due] says when). [second]: what
     * [isSecond] said as it began, since a read with no reply takes a second or more.
     */
    fun done(now: Long, second: Boolean, silent: Set<GlassesValue>, answered: Set<GlassesValue>): Boolean {
        val lost = silent - never
        never -= answered
        if (lost.isEmpty()) { retryAt = 0L; return false }
        if (!second) { firstSilent = lost; retryAt = now + retryMs; return true }
        retryAt = 0L
        if (answered.isNotEmpty()) never += lost intersect firstSilent
        return false
    }
}
