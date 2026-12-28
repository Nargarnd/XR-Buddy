package dev.nargarnd.xrbuddy.glasses

/**
 * The display modes a session start already tried on the glasses, so that one the phone does not
 * show is not sent at every start: each send re-plugs the display, and each re-plug starts the
 * session again (#193).
 *
 * Kept until [forget] (the glasses unplugged, Start or Connect). A USB link that opens again is no
 * reason to try again: it does so within one plug-in, when it was released while idle, or on a phone
 * that enumerates the glasses again at each display re-plug.
 *
 * Free of Android, so the rules run in unit tests. Changed on one thread; [describe] on any.
 */
class ModeTries {

    enum class Next {
        /** The glasses are in the mode and the display shows it. */
        Keep,
        /** Send the mode. */
        Send,
        /** An earlier start sent it and the display still does not show it: don't send it again. */
        NotShown,
        /** The glasses believe they are in the mode, and its detour was used: only a plug-in helps. */
        Stuck,
    }

    private val detours: MutableSet<Int> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    @Volatile private var sent: Int? = null
    private var reported = false

    /**
     * What a session start does about [target], with the glasses in [current]. [stale]: they report
     * [target] while the display shows something else. For a start after the last switch has settled.
     */
    fun next(target: Int, current: Int, stale: Boolean): Next = when {
        current == target && !stale -> { sent = null; Next.Keep }
        sent == target -> Next.NotShown
        current != target || target !in detours -> Next.Send
        else -> Next.Stuck
    }

    /** A session start sent [mode], and the glasses took it. */
    fun sent(mode: Int) { sent = mode }

    /** A mode was asked for by hand: a session start may send its own once more. */
    fun askedByHand() { sent = null }

    /** True the first time for [mode]: another code of its canvas may be sent before it. */
    fun takeDetour(mode: Int): Boolean = detours.add(mode)

    /** Whether [takeDetour] would still be true for [mode]. */
    fun detourLeft(mode: Int): Boolean = mode !in detours

    /** True the first time: a mode not shown is reported once. */
    fun firstReport(): Boolean = !reported.also { reported = true }

    /** The glasses were unplugged, or the user tapped Start or Connect: every mode is tried again. */
    fun forget() {
        detours.clear()
        sent = null
        reported = false
    }

    /** For diag `loop`. */
    fun describe(): String =
        "detour sent for ${detours.toList().joinToString { Viture.nativeDisplayModeName(it) }.ifEmpty { "none" }}; " +
            "sent by a session start and not shown: ${sent?.let(Viture::nativeDisplayModeName) ?: "none"}"
}
