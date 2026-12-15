package dev.nargarnd.xrbuddy.space

import android.content.Context
import dev.nargarnd.xrbuddy.session.AppLauncher
import dev.nargarnd.xrbuddy.shell.IShellService

/**
 * Holds the phone's own screen at its fastest refresh rate while XR Space is open as an activity on
 * the glasses (Android 15-16, [XrSpace.Host.Activity]). SurfaceFlinger paces that activity by the
 * phone's screen: at 60 Hz each frame waits about four of them before the glasses show it (the Galaxy
 * Tab S8: 80 ms from the head's move to the glasses at 60 Hz, 30 ms at 120 Hz; #93). One UI ignores
 * a window's or a surface's frame rate while an external display is on; only the screen's minimum
 * rate (`min_refresh_rate`, the setting under Developer options › Force peak refresh rate) moves it.
 *
 * The value the setting had is written to a journal first and put back when the space closes; a
 * journal left over by a process that died is put back at the next start ([release]).
 *
 * The shell calls block: call from a background thread.
 */
class PeakRefresh(context: Context, private val log: (String) -> Unit) {
    private val journal = context.getSharedPreferences("xr_space_peak_refresh", Context.MODE_PRIVATE)

    /** The setting is ours now and must be put back. */
    val held: Boolean get() = journal.contains(KEY)

    /** Sets the screen's minimum rate to [hz], after writing down the value it had. */
    fun hold(shell: IShellService, hz: Float) {
        // A value already written down is the user's: a second hold must not write ours over it.
        if (!held) {
            val was = shell.exec("settings get system $SETTING").trim()
            if (was.startsWith("[exec failed") || was.contains("Exception")) { log("XR Space: the phone's screen rate left as it is ($was)"); return }
            journal.edit().putString(KEY, was).commit()
        }
        val out = shell.exec("settings put system $SETTING ${"%.1f".format(java.util.Locale.ROOT, hz)}")
        log(if (out.isBlank()) "XR Space: the phone's screen held at %.0f Hz while the space is open".format(hz)
            else "XR Space: the phone's screen rate not set (${out.trim().take(120)})")
    }

    /** Puts back the value written down by [hold]; nothing if none is. */
    fun release(shell: IShellService) {
        val was = journal.getString(KEY, null) ?: return
        val out = if (was == "null" || was.isEmpty()) shell.exec("settings delete system $SETTING")
            else shell.exec("settings put system $SETTING ${AppLauncher.shellQuote(was)}")
        if (out.contains("Exception") || out.startsWith("[exec failed")) { log("XR Space: the phone's screen rate not put back to $was (${out.trim().take(120)})"); return }
        journal.edit().remove(KEY).commit()
        log("XR Space: the phone's screen rate put back (${if (was == "null" || was.isEmpty()) "not set" else was})")
    }

    private companion object {
        const val SETTING = "min_refresh_rate"
        const val KEY = "was"
    }
}
