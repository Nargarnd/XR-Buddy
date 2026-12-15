package dev.nargarnd.xrbuddy.space.windows

import android.content.Context
import dev.nargarnd.xrbuddy.session.AppLauncher
import dev.nargarnd.xrbuddy.shell.IShellService

/**
 * Keeps the app of a window from going into picture-in-picture, which would take it out of its
 * window onto the phone (the plan, 5.2 step 4). While the window is open the app's
 * `PICTURE_IN_PICTURE` app-op is `ignore`; the value it had is written to a journal first, and put
 * back when the window closes. A journal left over by a process that died is put back at the next
 * start ([restoreAll]).
 *
 * The shell calls block: call from a background thread.
 */
class PipGuard(context: Context, private val log: (String) -> Unit) {
    private val journal = context.getSharedPreferences("xr_space_pip", Context.MODE_PRIVATE)

    /** Turns picture-in-picture off for [pkg], after writing down its value. False (logged) if it could not. */
    fun block(shell: IShellService, pkg: String): Boolean {
        // A value already written down is the user's: a second block (the window opened again after
        // the shell service died) must not write down our own "ignore" over it.
        if (!journal.contains(pkg)) {
            val out = shell.exec("appops get ${AppLauncher.shellQuote(pkg)} $OP")
            val mode = parseMode(out) ?: run {
                log("XR Space: picture-in-picture of $pkg left as it is (its value could not be read: ${out.trim().take(120)})")
                return false
            }
            // commit: the value must be on disk before it is changed.
            journal.edit().putString(pkg, mode).commit()
        }
        val out = shell.exec("appops set ${AppLauncher.shellQuote(pkg)} $OP ignore")
        if (out.isNotBlank()) {
            log("XR Space: picture-in-picture of $pkg not turned off (${out.trim().take(120)})")
            return false
        }
        return true
    }

    /** Puts back the value [pkg] had before [block]; nothing if none is written down. */
    fun restore(shell: IShellService, pkg: String) {
        val mode = journal.getString(pkg, null) ?: return
        val out = shell.exec("appops set ${AppLauncher.shellQuote(pkg)} $OP $mode")
        if (out.isNotBlank()) log("XR Space: picture-in-picture of $pkg not put back to $mode (${out.trim().take(120)})")
        else journal.edit().remove(pkg).commit()
    }

    /** Puts back every value still written down: windows a process that died left open. */
    fun restoreAll(shell: IShellService) {
        val left = journal.all.keys.toList()
        if (left.isEmpty()) return
        left.forEach { restore(shell, it) }
        log("XR Space: picture-in-picture put back for ${left.size} app(s) a closed space left")
    }

    /** The apps whose value is written down (diag `space:layout`). */
    fun journaled(): Set<String> = journal.all.keys

    companion object {
        const val OP = "PICTURE_IN_PICTURE"
        private val MODES = setOf("allow", "ignore", "deny", "default", "foreground")
        private val LINE = Regex("""^$OP: (\w+)""")

        /**
         * The app's own mode from `appops get <pkg> PICTURE_IN_PICTURE`: `default` when it has none
         * ("No operations."), null when the output is not understood. A `Uid mode:` line is the
         * uid's, which `appops set <pkg>` does not change: it is skipped.
         */
        fun parseMode(out: String): String? {
            val lines = out.lines().map { it.trim() }
            lines.firstNotNullOfOrNull { LINE.find(it)?.groupValues?.get(1) }?.let { return it.takeIf { m -> m in MODES } }
            return if (lines.any { it == "No operations." }) "default" else null
        }
    }
}
