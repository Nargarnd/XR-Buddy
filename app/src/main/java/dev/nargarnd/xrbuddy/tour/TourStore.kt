package dev.nargarnd.xrbuddy.tour

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The tours' progress (#122), kept across app restarts. Main thread. */
class TourStore(context: Context, private val log: (String) -> Unit) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    /** The stored progress could not be read (#194): the tours are off for this run, and nothing is saved over it. */
    private var readFailed = false

    // Stored progress that can't be read (#194) turns the tours off for this run; the app starts.
    private val _state = MutableStateFlow(
        runCatching {
            TourPrefs(
                seen = prefs.getStringSet(KEY_SEEN, null)?.toSet() ?: emptySet(),
                skipAll = prefs.getBoolean(KEY_SKIP_ALL, false),
                lockExplained = prefs.getBoolean(KEY_LOCK, false),
            )
        }.getOrElse { e ->
            log("Tour: the stored progress can't be read ($e); tours off for this run")
            readFailed = true
            TourPrefs(skipAll = true, lockExplained = true)
        },
    )
    val state: StateFlow<TourPrefs> = _state

    /** A step was seen ("Next"), or every step of a tour ("Skip tour"). */
    fun markSeen(ids: Collection<String>) {
        val s = _state.value
        if (s.seen.containsAll(ids)) return
        save(s.copy(seen = s.seen + ids))
    }

    /** Settings › App tour › Skip all remaining tours. The unlock explanation is not a tour: it still shows. */
    fun skipAll() {
        save(_state.value.copy(skipAll = true))
        log("Tour: all remaining tours skipped")
    }

    /** Settings › App tour › Reset all tours: every tour and the unlock explanation show again. */
    fun resetAll() {
        save(TourPrefs())
        log("Tour: all tours reset")
    }

    /** Diag: [tour] shows again from its first step, and the tours are on. */
    fun reset(tour: Tour) = save(_state.value.let { it.copy(seen = it.seen - tour.ids.toSet(), skipAll = false) })

    /** Diag `tour:coach`: Glasses Home's coach card shows again, and the tours are on. */
    fun showHomeCoach() {
        save(_state.value.let { it.copy(seen = it.seen - Tours.HOME_COACH, skipAll = false) })
        log("Tour: the Glasses Home coach card shows again")
    }

    fun setLockExplained(explained: Boolean) = save(_state.value.copy(lockExplained = explained))

    private fun save(s: TourPrefs) {
        _state.value = s
        if (readFailed) return
        prefs.edit().putStringSet(KEY_SEEN, s.seen).putBoolean(KEY_SKIP_ALL, s.skipAll).putBoolean(KEY_LOCK, s.lockExplained).apply()
    }

    /** Diag `tour`: what was seen. */
    fun report(): String {
        val s = _state.value
        val steps = Tours.all.flatMap { it.ids }
        return "Tour: ${steps.count { it in s.seen }} of ${steps.size} steps seen, skip all ${if (s.skipAll) "on" else "off"}, " +
            "unlock explained ${if (s.lockExplained) "yes" else "no"}, Glasses Home coach ${if (Tours.HOME_COACH in s.seen) "seen" else "not seen"}; " +
            Tours.all.joinToString(", ") { t -> "${t.key} ${t.ids.count { it in s.seen }}/${t.ids.size}" }
    }

    private companion object {
        const val PREFS = "tour"
        const val KEY_SEEN = "seen"
        const val KEY_SKIP_ALL = "skipAll"
        const val KEY_LOCK = "lockExplained"
    }
}
