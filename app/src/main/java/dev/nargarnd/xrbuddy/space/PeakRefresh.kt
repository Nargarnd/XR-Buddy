package dev.nargarnd.xrbuddy.space

import android.os.SystemClock
import dev.nargarnd.xrbuddy.shell.IShellService
import dev.nargarnd.xrbuddy.text.us

/**
 * Holds the phone's own screen at its fastest refresh rate while XR Space is open as an activity on
 * the glasses ([XrSpace.Host.Activity]: Android 15-16, and Android 17 phones with desktop mode).
 * SurfaceFlinger paces that activity by the phone's screen: at 60 Hz each frame waits about four of
 * them before the glasses show it (the Galaxy Tab S8: 64-80 ms from the head's move to the glasses at
 * 60 Hz, 23-31 ms at 120 Hz; #93). One UI ignores a window's or a surface's frame rate while an
 * external display is on; only the screen's minimum rate (`min_refresh_rate`, the setting under
 * Developer options › Force peak refresh rate) moves it. It overrides a 60 Hz choice of the user's
 * while the space is open.
 *
 * The value the setting had is written to a journal first, in a global setting ([JOURNAL]) that both
 * builds and a reinstall see, and put back when the space closes. A journal a process that died left
 * is put back when the app's shell service is next ready ([release]); until then the screen stays at
 * the fast rate.
 *
 * The shell calls block: call from a background thread.
 */
class PeakRefresh(private val log: (String) -> Unit) {
    /** Whether a journal was written, as this process last saw it: a hint, the journal decides. */
    @Volatile var held = false
        private set

    /** Reads the journal: whether the setting is held (by this build or the other). */
    fun check(shell: IShellService): Boolean = (journal(shell) != null).also { held = it }

    /** Sets the screen's minimum rate to [hz], after writing down the value it had. */
    fun hold(shell: IShellService, hz: Float) {
        val t0 = SystemClock.uptimeMillis()
        // A value already written down is the user's: a second hold (a restart, the other build)
        // must not write ours over it.
        if (journal(shell) == null) {
            val now = shell.exec("settings get system $SETTING")
            val was = readValue(now) ?: run { log("XR Space: the phone's screen rate left as it is (its value could not be read: ${now.trim().take(120)})"); return }
            val out = shell.exec("settings put global $JOURNAL $was")
            if (!putOk(out)) { log("XR Space: the phone's screen rate left as it is (its value could not be written down: ${out.trim().take(120)})"); return }
        }
        held = true
        val out = shell.exec("settings put system $SETTING $hz")
        val ms = SystemClock.uptimeMillis() - t0
        log(if (putOk(out)) "XR Space: the phone's screen held at %.0f Hz while the space is open (%d ms)".us(hz, ms)
            else "XR Space: the phone's screen rate not set (${out.trim().take(120)})")
    }

    /** Puts back the value written down by [hold]; nothing if none is. A failure keeps the journal, for the next try. */
    fun release(shell: IShellService) {
        val was = journal(shell) ?: run { held = false; return }
        val unset = was == UNSET
        val out = if (unset) shell.exec("settings delete system $SETTING") else shell.exec("settings put system $SETTING $was")
        if (!(if (unset) deleteOk(out) else putOk(out))) {
            log("XR Space: the phone's screen rate not put back to $was (${out.trim().take(120)}); tried again later")
            return
        }
        val cleared = shell.exec("settings delete global $JOURNAL")
        if (!deleteOk(cleared)) log("XR Space: the screen rate's journal not cleared (${cleared.trim().take(120)})")
        held = false
        log("XR Space: the phone's screen rate put back (${if (unset) "not set" else was})")
    }

    private fun journal(shell: IShellService): String? = stored(shell.exec("settings get global $JOURNAL"))

    companion object {
        const val SETTING = "min_refresh_rate"
        const val JOURNAL = "xr_buddy_min_refresh_was"
        const val UNSET = "unset"

        /** `settings get system min_refresh_rate` as the journal keeps it: [UNSET], a number, or null when it is no answer. */
        fun readValue(out: String): String? {
            val v = out.trim()
            return when {
                v == "null" -> UNSET
                v.isNotEmpty() && ' ' !in v && v.toFloatOrNull() != null -> v
                else -> null
            }
        }

        /** The journal's value; null when there is none, or it is no value [readValue] gives. */
        fun stored(out: String): String? {
            val v = out.trim()
            return v.takeIf { it == UNSET || (it.isNotEmpty() && ' ' !in it && it.toFloatOrNull() != null) }
        }

        /** `settings put` prints nothing when it worked. */
        fun putOk(out: String): Boolean = out.isBlank()

        /** `settings delete` prints how many rows went. */
        fun deleteOk(out: String): Boolean = Regex("""^Deleted \d+ rows?$""").matches(out.trim())
    }
}
