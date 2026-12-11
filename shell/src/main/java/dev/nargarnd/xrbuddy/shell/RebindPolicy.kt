package dev.nargarnd.xrbuddy.shell

/**
 * Whether a shell service whose process died is bound again ([ShellClient]). A service that dies
 * is started again by itself; one that dies [limit] times in a row within [quickMs] of its bind is
 * left down, as a service that fails at its start would otherwise be started without end.
 * Free of Android, so the rule runs in unit tests. One thread only.
 */
class RebindPolicy(private val quickMs: Long = QUICK_MS, private val limit: Int = LIMIT) {
    private var boundAt = NEVER

    /** Deaths in a row that came within [quickMs] of the service's bind. */
    var quickDeaths = 0
        private set

    /** The service is being bound, at [now] (ms on any steady clock). */
    fun binding(now: Long) {
        boundAt = now
    }

    /**
     * The service died at [now]; true if it is to be bound again. A death reported a second time,
     * or of a service that was never bound, counts for nothing.
     */
    fun died(now: Long): Boolean {
        if (boundAt != NEVER) {
            quickDeaths = if (now - boundAt < quickMs) quickDeaths + 1 else 0
            boundAt = NEVER
        }
        return quickDeaths < limit
    }

    companion object {
        const val QUICK_MS = 10_000L
        const val LIMIT = 3
        private const val NEVER = Long.MIN_VALUE
    }
}
