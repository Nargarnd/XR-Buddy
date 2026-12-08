package dev.nargarnd.xrbuddy.session

/**
 * What Android did with "Letterbox portrait-only apps" (ignoreOrientationRequest) on one kind of
 * display: the glasses display, or the virtual work display. Kept per Android build and per value
 * asked for, so a session on the same build skips the commands whose result is known, and a system
 * update or a new value checks again. Android 17 keeps ignoring orientation requests whatever is set.
 */
data class LetterboxCheck(val build: String, val wanted: Boolean, val outcome: Outcome) {

    enum class Outcome {
        /** Android applies [wanted] by itself: nothing to set. */
        Default,
        /** Android takes [wanted] when it is set: set it on every new display. */
        Set,
        /** Android keeps the other value whatever is set: the setting is greyed out. */
        Forced,
    }

    /** For SharedPreferences. */
    fun encode(): String = "$build|$wanted|${outcome.name}"

    companion object {
        fun decode(s: String?): LetterboxCheck? {
            val parts = s?.split('|') ?: return null
            if (parts.size != 3) return null
            val wanted = parts[1].toBooleanStrictOrNull() ?: return null
            val outcome = Outcome.entries.firstOrNull { it.name == parts[2] } ?: return null
            return LetterboxCheck(parts[0], wanted, outcome)
        }

        /** The known outcome for [wanted] on [build], or null when it must be checked. */
        fun cached(check: LetterboxCheck?, build: String, wanted: Boolean): Outcome? =
            check?.takeIf { it.build == build && it.wanted == wanted }?.outcome

        /**
         * The value Android applies whatever is set, when it overrides [wanted] on the display apps
         * run on ([work]: the work display; otherwise the glasses display); null when the setting
         * works there or nothing is known yet.
         */
        fun forcedValue(physical: LetterboxCheck?, work: LetterboxCheck?, appsOnWorkDisplay: Boolean, build: String, wanted: Boolean): Boolean? =
            if (cached(if (appsOnWorkDisplay) work else physical, build, wanted) == Outcome.Forced) !wanted else null
    }
}
