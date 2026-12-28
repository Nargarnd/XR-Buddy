package dev.nargarnd.xrbuddy.session

import android.content.SharedPreferences

/**
 * Display modes that the glasses were sent and this phone did not show: at their refresh rate
 * (#193: a phone that can't drive the glasses at 120 Hz shows them at 60 Hz), or at their size (#199:
 * 3840x1200). A mode sent again only re-plugs the display. Kept per phone build ([build], `Build.FINGERPRINT`: a system
 * update tries again) and glasses model.
 *
 * A mode counts as not shown after [PLUGS] plug-ins where it was sent and the display stayed at
 * another rate or size, or did not come back (the session counts one per plug-in). A mode the display showed once on this build
 * is never counted again: the phone can drive it, and a miss was the glasses' (the POCO F8 Ultra
 * shows the Beast at 120 Hz). A start by hand forgets what was counted ([forget]).
 */
class UnshownModes(private val prefs: SharedPreferences, private val build: String) {

    /**
     * [code] was sent to [model] and the display stayed at [shownHz] (once per plug-in). True when
     * the mode is not shown from now on.
     */
    fun notShown(model: String, code: Int, shownHz: Float): Boolean {
        val k = key(model, code)
        val now = prefs.getString(k, null)
        if (now == SHOWN) return false
        val count = (parse(now)?.first ?: 0) + 1
        prefs.edit().putString(k, "$count:${"%.0f".format(java.util.Locale.US, shownHz)}").apply()
        return count == PLUGS
    }

    /** The display shows [code] on [model]: this phone drives it, and it is never counted again. */
    fun shown(model: String, code: Int) {
        val k = key(model, code)
        if (prefs.getString(k, null) != SHOWN) prefs.edit().putString(k, SHOWN).apply()
    }

    /** Whether [code] was shown on [model] with this build. */
    fun wasShown(model: String, code: Int): Boolean = prefs.getString(key(model, code), null) == SHOWN

    /** Whether [code] counts as not shown on [model] ([PLUGS] plug-ins). */
    fun isNotShown(model: String, code: Int): Boolean = (parse(prefs.getString(key(model, code), null))?.first ?: 0) >= PLUGS

    /** Why [model] can't use [code], a 120 Hz mode, on this phone; null when nothing is remembered. */
    fun reason(model: String, code: Int): String? {
        val (count, hz) = parse(prefs.getString(key(model, code), null)) ?: return null
        return if (count >= PLUGS) reasonText(hz) else null
    }

    /** A start by hand: the modes counted as not shown are tried again (the ones shown stay known). */
    fun forget(): Boolean {
        val counted = prefs.all.filter { it.value != SHOWN }.keys
        if (counted.isEmpty()) return false
        prefs.edit().apply { counted.forEach { remove(it) } }.apply()
        return true
    }

    /** One line for diag `loop` and the device report. */
    fun summary(): String {
        val entries = prefs.all.entries.filter { it.key.startsWith("$build|") }
            .map { "${it.key.substringAfter('|')}=${it.value}" }
        return if (entries.isEmpty()) "none" else entries.joinToString()
    }

    private fun key(model: String, code: Int) = "$build|$model|${code.toString(16)}"

    companion object {
        /** Plug-ins where a mode was not shown before it is greyed out. */
        const val PLUGS = 2
        private const val SHOWN = "shown"

        /** "count:hz" to (count, hz); null when absent, shown, or not understood. */
        fun parse(value: String?): Pair<Int, String>? {
            val parts = value?.split(':') ?: return null
            val count = parts.getOrNull(0)?.toIntOrNull() ?: return null
            return count to parts.getOrElse(1) { "?" }
        }

        /** [name]: "Wide" or "3D". */
        fun wideReason(name: String) = "This phone did not show $name on the glasses, at 3840×1200 or 3840×1080. To try again, stop the session and tap Start session"

        fun reasonText(hz: String) = "This phone showed the glasses at $hz Hz only. To try 120 Hz again, stop the session and tap Start session."
    }
}
