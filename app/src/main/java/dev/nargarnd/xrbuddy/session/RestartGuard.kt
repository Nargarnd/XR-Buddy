package dev.nargarnd.xrbuddy.session

import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.text.UiText

/**
 * Stops a session that restarts itself again and again (#193). [SessionManager] counts each
 * restart it does by itself (a display re-plugged into the same mode, a lost renderer, a new shell
 * service), never one the user asked for, nor a display that comes back in another mode. More than [limit] counted restarts in [windowMs] trip the guard: the session
 * stops with [tripped] as its error, and nothing starts it by itself until [reset] (the glasses are
 * unplugged for 5 s, or the user taps Start or Connect).
 *
 * A mode the app asked of the glasses (a canvas, the refresh rate) re-plugs the display and
 * restarts the session, once or twice. The restarts in [EXCUSE_MS] after such a request
 * ([excuse]) are not counted: a film that starts and stops, or a quick row of mode picks, is not a loop.
 */
class RestartGuard(private val limit: Int = LIMIT, private val windowMs: Long = WINDOW_MS) {

    enum class Cause(val label: UiText) {
        Replugged(UiText(R.string.loop_cause_replugged)),
        Replaced(UiText(R.string.loop_cause_replaced)),
        Removed(UiText(R.string.loop_cause_removed)),
        CanvasChanged(UiText(R.string.loop_cause_canvas)),
        Renderer(UiText(R.string.loop_cause_renderer)),
        Shell(UiText(R.string.loop_cause_shell)),
        StartFailed(UiText(R.string.loop_cause_start_failed)),
        Diag(UiText.plain("diag loop:restart")),
    }

    private val restarts = ArrayDeque<Pair<Long, Cause>>()
    private var excusedUntil = 0L

    /** Why the guard stopped the session; null while it has not. */
    @get:Synchronized var tripped: UiText? = null
        private set

    /** The app asked the glasses for another mode at [now]: the restarts that follow are expected. */
    @Synchronized fun excuse(now: Long) { excusedUntil = now + EXCUSE_MS }

    /** Whether a restart at [now] is not counted ([excuse]). [Cause.Diag] is always counted. */
    @Synchronized fun excused(cause: Cause, now: Long): Boolean = cause != Cause.Diag && now < excusedUntil

    /**
     * Counts a restart for [cause] at [now]. True when the session may restart; false when the
     * guard is tripped, by this restart or before.
     */
    @Synchronized fun allow(cause: Cause, now: Long): Boolean {
        if (tripped != null) return false
        if (excused(cause, now)) return true
        prune(now)
        restarts.addLast(now to cause)
        if (restarts.size <= limit) return true
        tripped = reason(counts(now), windowMs)
        return false
    }

    /** Stops the session for [why] that is not a count (a picture that can't be kept). */
    @Synchronized fun trip(why: UiText) { tripped = why }

    /** The glasses were unplugged, or the user tapped Start or Connect: count from zero. */
    @Synchronized fun reset() {
        restarts.clear()
        tripped = null
        excusedUntil = 0L
    }

    /** The counted restarts in the window before [now], by cause. */
    @Synchronized fun counts(now: Long): Map<Cause, Int> {
        prune(now)
        return restarts.groupingBy { it.second }.eachCount()
    }

    /** How many restarts are counted in the window before [now]. */
    @Synchronized fun count(now: Long): Int { prune(now); return restarts.size }

    /** One line for the log, diag `loop` and the device report. */
    @Synchronized fun summary(now: Long): String {
        val c = counts(now)
        val list = if (c.isEmpty()) "none" else describe(c)
        val excuse = if (now < excusedUntil) "; restarts not counted for ${(excusedUntil - now + 999) / 1000} s (a mode was asked)" else ""
        return "restarts counted in the last ${windowMs / 1000} s: ${c.values.sum()} of $limit allowed ($list)$excuse; " +
            "stopped: ${tripped ?: "no"}"
    }

    private fun prune(now: Long) {
        while (restarts.isNotEmpty() && now - restarts.first().first >= windowMs) restarts.removeFirst()
    }

    companion object {
        /** Counted restarts allowed in [WINDOW_MS]; one more stops the session. */
        const val LIMIT = 4
        const val WINDOW_MS = 60_000L
        /** How long after the app asked the glasses for a mode a restart is not counted. */
        const val EXCUSE_MS = 20_000L
        /** How to start again after the guard stopped the session ([SessionManager.UNPLUG_MS]). */
        val TRY_AGAIN = UiText(R.string.loop_try_again)

        /** "re-plugged 3, shell 2", the most frequent first; in English, for the log. */
        fun describe(counts: Map<Cause, Int>): String =
            counts.entries.sortedByDescending { it.value }.joinToString { "${it.key.label}: ${it.value}" }

        /** The error the session shows when the guard trips. */
        fun reason(counts: Map<Cause, Int>, windowMs: Long = WINDOW_MS): UiText {
            val n = counts.values.sum()
            val top = counts.maxByOrNull { it.value }?.key?.label ?: UiText.plain("unknown")
            return UiText(R.string.loop_reason, n, windowMs / 1000, top, TRY_AGAIN)
        }
    }
}
