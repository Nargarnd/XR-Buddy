package dev.nargarnd.xrbuddy.glasses

/**
 * The commands that wait for the glasses' link to open ([GlassesController.runWhenConnected]). One
 * that has waited long belongs to a moment that is over: a recenter or a brightness step from before
 * must not run at a connection much later (#254). [now] is a clock in ms. Any thread.
 */
class WaitingCommands(private val maxAgeMs: Long, private val now: () -> Long) {
    private class Waiting(val until: Long, val stays: Boolean, val dropped: () -> Unit, val run: () -> Unit)
    private val queue = ArrayDeque<Waiting>()

    /**
     * [dropped] is called when the command will not run. [forMs]: how long it waits, when that is not
     * the usual time: something else waits for it then, so it also stays after [refused].
     */
    fun add(dropped: () -> Unit = {}, forMs: Long? = null, run: () -> Unit) {
        synchronized(queue) { queue.addLast(Waiting(now() + (forMs ?: maxAgeMs), forMs != null, dropped, run)) }
    }

    /** Drops the commands whose time is over; how many. */
    fun dropOld(): Int = drop { now() > it.until }

    /** The user refused the USB permission, and may allow it much later: drops all but those added with a time of their own. */
    fun refused(): Int = drop { !it.stays }

    /** Drops all of them; how many. */
    fun clear(): Int = drop { true }

    /** The commands, in the order asked; none is left. */
    fun take(): List<() -> Unit> = synchronized(queue) { queue.map { it.run }.also { queue.clear() } }

    private fun drop(which: (Waiting) -> Boolean): Int {
        val gone = synchronized(queue) { queue.filter(which).also { queue.removeAll(it) } }
        gone.forEach { it.dropped() }
        return gone.size
    }
}
