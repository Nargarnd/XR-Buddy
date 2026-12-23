package dev.nargarnd.xrbuddy.session

import android.content.Context
import dev.nargarnd.xrbuddy.shell.IShellService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Experimental (#187), Settings › Display. AYANEO's Android turns the console's own screens off
 * while an external display is connected: its display manager sets the panels' backlights to 0 and
 * locks them, unless the global setting [SETTING] is 0 (its default is 1; AYANEO's Casting Settings
 * call it "Display on both handheld and external monitor"). Android goes on reporting the screens
 * on. Seen on a Pocket DS (Android 13, firmware 01.00_20251104).
 *
 * The user applies it by hand, after a warning; [revert] puts the console's own value back. It
 * needs the shell (an app can't write a global setting), not the glasses nor a session.
 */
class AyaneoScreenFix(context: Context, private val log: (String) -> Unit) {
    private val store = context.getSharedPreferences("ayaneo_screen_fix", Context.MODE_PRIVATE)
    private val _applied = MutableStateFlow(store.getBoolean(KEY_APPLIED, false))

    /** Whether XR Buddy changed the console's setting and can put it back. */
    val applied: StateFlow<Boolean> = _applied

    /**
     * Sets [SETTING] to 0 and keeps the value the console had. Returns what went wrong, or null.
     * Binder calls: not on the main thread.
     */
    @Synchronized
    fun apply(shell: IShellService): String? {
        val before = runCatching { read(shell) }.getOrElse { return failed("read", it) }
        // Kept before the write, so that Revert has it whatever happens next. A second Apply keeps
        // the first value: the console's own, not XR Buddy's 0.
        if (!_applied.value) store.edit().putString(KEY_PREVIOUS, before).putBoolean(KEY_APPLIED, true).commit()
        _applied.value = true
        val now = runCatching { shell.exec("settings put global $SETTING 0"); read(shell) }.getOrElse { undo(shell); return failed("write", it) }
        if (now != "0") {
            undo(shell)
            log("AYANEO screen fix: not applied, $SETTING is ${now ?: "not set"} after the write")
            return "The console did not take the setting"
        }
        log("AYANEO screen fix: applied, $SETTING ${before ?: "not set"} -> 0")
        return null
    }

    /** Puts back the value the console had before [apply]. Returns what went wrong, or null. Not on the main thread. */
    @Synchronized
    fun revert(shell: IShellService): String? {
        val previous = store.getString(KEY_PREVIOUS, null)
        val now = runCatching { shell.exec(revertCommand(previous)); read(shell) }.getOrElse { return failed("write", it) }
        if (now != valueAfterRevert(previous)) {
            log("AYANEO screen fix: not reverted, $SETTING is ${now ?: "not set"} after the write")
            return "The console did not take the setting"
        }
        store.edit().clear().commit()
        _applied.value = false
        log("AYANEO screen fix: reverted, $SETTING is ${now ?: "not set"} again")
        return null
    }

    /** The state in one line (diag `ayaneo`). */
    fun describe(shell: IShellService?): String {
        val now = shell?.let { s -> runCatching { read(s) ?: "not set" }.getOrElse { "not read (${it.message})" } } ?: "not read (no shell)"
        val kept = if (_applied.value) ", the console's own value: ${store.getString(KEY_PREVIOUS, null) ?: "not set"}" else ""
        return "AYANEO screen fix: AYANEO console ${PhoneProfile.isAyaneo}, applied ${_applied.value}, $SETTING now $now$kept"
    }

    private fun read(shell: IShellService): String? = parse(shell.exec("settings get global $SETTING"))

    /** A failed [apply] leaves the console as it was. */
    private fun undo(shell: IShellService) {
        runCatching { shell.exec(revertCommand(store.getString(KEY_PREVIOUS, null))) }
        store.edit().clear().commit()
        _applied.value = false
    }

    private fun failed(what: String, t: Throwable): String {
        log("AYANEO screen fix: the $what failed (${t.message})")
        return "Shizuku did not answer"
    }

    companion object {
        /** AYANEO's global setting: 1 (and not set) turns the console's screens off while a display is connected. */
        const val SETTING = "off_brightness_when_dp_connected"
        private const val KEY_APPLIED = "applied"
        private const val KEY_PREVIOUS = "previous"
        private val NUMBER = Regex("-?\\d{1,9}")

        /** What `settings get` printed: null for a setting that is not set. */
        fun parse(output: String): String? = output.trim().takeUnless { it.isEmpty() || it == "null" }

        /** The value [revertCommand] leaves: only a number is written back; anything else means not set. */
        fun valueAfterRevert(previous: String?): String? = previous?.takeIf { NUMBER.matches(it) }

        /** The command that puts the console's own value back, or removes the setting when it had none. */
        fun revertCommand(previous: String?): String =
            valueAfterRevert(previous)?.let { "settings put global $SETTING $it" } ?: "settings delete global $SETTING"

        /** AYANEO's consoles, and those of its KONKR brand. */
        fun isAyaneo(manufacturer: String, brand: String): Boolean =
            "$manufacturer $brand".lowercase().let { "ayaneo" in it || "konkr" in it }
    }
}
