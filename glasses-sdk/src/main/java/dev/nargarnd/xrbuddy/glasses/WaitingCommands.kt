package dev.nargarnd.xrbuddy.glasses

/**
 * The commands that wait for the glasses' link to open ([GlassesController.runWhenConnected]). One
 * that has waited long belongs to a moment that is over: a recenter or a brightness step from before
 * must not run at a connection much later (#254). [now] is a clock in ms. Any thread.
 */
class WaitingCommands(private val maxAgeMs: Long, private val now: () -> Long) {
    private class Waiting(val since: Long, val dropped: () -> Unit, val run: () -> Unit)
    private val queue = ArrayDeque<Waiting>()

    /** [dropped] is called when the command will not run. */
    fun add(dropped: () -> Unit = {}, run: () -> Unit) { synchronized(queue) { queue.addLast(Waiting(now(), dropped, run)) } }

    /** Drops the commands older than [maxAgeMs]; how many. */
    fun dropOld(): Int = drop { now() - it.since > maxAgeMs }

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
