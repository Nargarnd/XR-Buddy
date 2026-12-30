package dev.nargarnd.xrbuddy.session

import android.content.Context
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.text.UiText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Experimental (#187), Settings › Display. AYANEO's Android turns the console's own screens off
 * while an external display is connected: its display manager sets the panels' backlights to 0 and
 * locks them, unless the global setting [SETTING] is 0 (its default is 1; AYANEO's Casting Settings
 * call it "Display on both handheld and external monitor"). Android goes on reporting the screens
 * on. Seen on a Pocket DS (Android 13, firmware 01.00_20251104), over adb: XR Buddy does not install
 * on that console, so this control was not run on one.
 *
 * The user applies it by hand, after a warning. [revert] puts the console's own value back; [reset]
 * removes a 0 that XR Buddy has no record of (after a reinstall, or set in AYANEO's settings). The
 * calls take [exec], a shell command and its output (the shell service: an app can't write a global
 * setting); they need neither the glasses nor a session. They block: not on the main thread.
 */
class AyaneoScreenFix(private val store: Store, private val log: (String) -> Unit) {

    /** What XR Buddy keeps about its change, across restarts. */
    interface Store {
        /** XR Buddy changed the setting and [previous] is the console's own value. */
        val recorded: Boolean
        /** The console's value before the change; null: it had none. */
        val previous: String?
        fun record(previous: String?)
        fun clear()
    }

    /** The console's setting as last read, and whether XR Buddy has the value to put back. */
    data class Status(val value: String?, val recorded: Boolean) {
        /** The console keeps its screens on. */
        val on get() = value == "0"
        /** On by XR Buddy: Revert can put the console's own value back. */
        val applied get() = on && recorded
    }

    private val _status = MutableStateFlow<Status?>(null)

    /** Null until the setting was read. The console's settings can change it behind XR Buddy: [refresh]. */
    val status: StateFlow<Status?> = _status

    /** Reads the setting. Returns what went wrong, or null. */
    @Synchronized
    fun refresh(exec: (String) -> String): UiText? {
        val now = try { read(exec) } catch (e: Exception) { return failed("read", e) }
        publish(now)
        return null
    }

    /**
     * Sets [SETTING] to 0 and records the value the console had. Returns what went wrong, or null.
     * A setting that is 0 already is left as it is, with no record: it is not XR Buddy's change.
     */
    @Synchronized
    fun apply(exec: (String) -> String): UiText? {
        val before = try { read(exec) } catch (e: Exception) { return failed("read", e) }
        if (before != null && !NUMBER.matches(before)) {
            log("AYANEO screen fix: not applied, $SETTING read as '${before.take(60)}'")
            return UiText(R.string.settings_ayaneo_not_read)
        }
        if (before == "0") {
            log("AYANEO screen fix: $SETTING is 0 already; nothing changed")
            publish(before)
            return null
        }
        // Recorded before the write, so that Revert has the console's value whatever happens next.
        // An Apply after the user set it back in the console's settings keeps the first record.
        val created = !store.recorded
        if (created) store.record(before)
        val now = try { exec("settings put global $SETTING 0"); read(exec) } catch (e: Exception) { undo(exec, before, created); return failed("write", e) }
        if (now != "0") {
            log("AYANEO screen fix: not applied, $SETTING is ${now ?: "not set"} after the write")
            undo(exec, before, created)
            return UiText(R.string.settings_ayaneo_not_set)
        }
        publish(now)
        log("AYANEO screen fix: applied, $SETTING ${before ?: "not set"} -> 0")
        return null
    }

    /** Puts back the value the console had before [apply]. Returns what went wrong, or null. Nothing recorded: nothing done. */
    @Synchronized
    fun revert(exec: (String) -> String): UiText? {
        if (!store.recorded) return null
        val previous = store.previous
        val now = try { exec(revertCommand(previous)); read(exec) } catch (e: Exception) { return failed("write", e) }
        if (now != valueAfterRevert(previous)) {
            log("AYANEO screen fix: not reverted, $SETTING is ${now ?: "not set"} after the write")
            publish(now)
            return UiText(R.string.settings_ayaneo_not_set)
        }
        store.clear()
        publish(now)
        log("AYANEO screen fix: reverted, $SETTING is ${now ?: "not set"} again")
        return null
    }

    /** Removes the setting, so that the console's default (screens off with a display) returns. Returns what went wrong, or null. */
    @Synchronized
    fun reset(exec: (String) -> String): UiText? {
        val now = try { exec("settings delete global $SETTING"); read(exec) } catch (e: Exception) { return failed("write", e) }
        if (now != null) {
            log("AYANEO screen fix: not reset, $SETTING is $now after the delete")
            publish(now)
            return UiText(R.string.settings_ayaneo_not_set)
        }
        store.clear()
        publish(now)
        log("AYANEO screen fix: reset, $SETTING is not set")
        return null
    }

    /** The state in one line (diag `ayaneo`). */
    fun describe(): String {
        val s = _status.value
        val value = if (s == null) "not read" else s.value ?: "not set"
        val kept = if (store.recorded) ", the console's own value: ${store.previous ?: "not set"}" else ", no record of a change"
        return "AYANEO screen fix: AYANEO console ${PhoneProfile.isAyaneo}, $SETTING $value$kept"
    }

    private fun read(exec: (String) -> String): String? = parse(exec("settings get global $SETTING"))

    private fun publish(value: String?) { _status.value = Status(value, store.recorded) }

    /**
     * A failed [apply] puts [before] back. The record made by that Apply goes only when the console
     * has [before] again; else it stays, so that Revert can still put the console's value back.
     */
    private fun undo(exec: (String) -> String, before: String?, created: Boolean) {
        val now = try { exec(revertCommand(before)); read(exec) } catch (e: Exception) {
            log("AYANEO screen fix: the undo failed ($e); the record is kept for Revert")
            return
        }
        if (created && now == valueAfterRevert(before)) store.clear()
        publish(now)
    }

    private fun failed(what: String, e: Exception): UiText {
        log("AYANEO screen fix: the $what failed ($e)")
        return UiText(R.string.settings_ayaneo_no_answer)
    }

    /** The record in the app's preferences. Its writes are synchronous: the setting changes right after. */
    class PrefsStore(context: Context) : Store {
        private val prefs = context.getSharedPreferences("ayaneo_screen_fix", Context.MODE_PRIVATE)
        override val recorded get() = prefs.getBoolean(KEY_RECORDED, false)
        override val previous: String? get() = prefs.getString(KEY_PREVIOUS, null)
        override fun record(previous: String?) { prefs.edit().putString(KEY_PREVIOUS, previous).putBoolean(KEY_RECORDED, true).commit() }
        override fun clear() { prefs.edit().clear().commit() }
    }

    companion object {
        /** AYANEO's global setting: 1 (and not set) turns the console's screens off while a display is connected. */
        const val SETTING = "off_brightness_when_dp_connected"
        private const val KEY_RECORDED = "applied"
        private const val KEY_PREVIOUS = "previous"
        private val NUMBER = Regex("-?\\d{1,9}")

        /** What `settings get` printed: null for a setting that is not set. */
        fun parse(output: String): String? = output.trim().takeUnless { it.isEmpty() || it == "null" }

        /** The value [revertCommand] leaves: only a number is written back; anything else means not set. */
        fun valueAfterRevert(previous: String?): String? = previous?.takeIf { NUMBER.matches(it) }

        /** The command that puts the console's own value back, or removes the setting when it had none. */
        fun revertCommand(previous: String?): String =
            valueAfterRevert(previous)?.let { "settings put global $SETTING $it" } ?: "settings delete global $SETTING"

        /**
         * AYANEO's consoles, and those of its KONKR brand, by any of the build's names (maker, brand,
         * model, product, device): a Pocket DS has AYANEO in the first two and in its product.
         */
        fun isAyaneo(vararg names: String?): Boolean =
            names.any { n -> n != null && n.lowercase().let { "ayaneo" in it || "konkr" in it } }
    }
}
