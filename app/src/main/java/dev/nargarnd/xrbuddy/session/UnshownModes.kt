package dev.nargarnd.xrbuddy.session

import android.content.SharedPreferences

/**
 * Display modes that the glasses were sent and this phone did not show at their refresh rate
 * (#193): a phone that can't drive the glasses at 120 Hz shows them at 60 Hz, and a mode sent
 * again only re-plugs the display. Kept per phone build ([build], `Build.FINGERPRINT`: a system
 * update tries again) and glasses model. A mode counts as not shown after [PLUGS] plug-ins where it
 * was sent and the display stayed at another rate; it is forgotten when the display shows it.
 */
class UnshownModes(private val prefs: SharedPreferences, private val build: String) {

    /**
     * [code] was sent to [model] and the display stayed at [shownHz] (once per plug-in). True when
     * the mode is not shown from now on.
     */
    fun notShown(model: String, code: Int, shownHz: Float): Boolean {
        val k = key(model, code)
        val before = parse(prefs.getString(k, null))?.first ?: 0
        val count = before + 1
        prefs.edit().putString(k, "$count:${"%.0f".format(java.util.Locale.US, shownHz)}").apply()
        return count == PLUGS
    }

    /** The display shows [code] on [model]: the mode is not remembered any more. */
    fun shown(model: String, code: Int) {
        val k = key(model, code)
        if (prefs.contains(k)) prefs.edit().remove(k).apply()
    }

    /** Why [model] can't use [code] on this phone, or null when nothing is remembered. */
    fun reason(model: String, code: Int): String? {
        val (count, hz) = parse(prefs.getString(key(model, code), null)) ?: return null
        return if (count >= PLUGS) reasonText(hz) else null
    }

    fun forget() = prefs.edit().clear().apply()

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

        /** "count:hz" to (count, hz); null when absent or not understood. */
        fun parse(value: String?): Pair<Int, String>? {
            val parts = value?.split(':') ?: return null
            val count = parts.getOrNull(0)?.toIntOrNull() ?: return null
            return count to parts.getOrElse(1) { "?" }
        }

        fun reasonText(hz: String) = "This phone shows the glasses at $hz Hz only"
    }
}
