package dev.nargarnd.xrbuddy.session

/**
 * "The glasses display of this phone refuses apps" (#197): Glasses Home was started on the glasses
 * display and Android opened it on another display ([landed]; the phone's, usually), or did not open
 * it at all ([NOWHERE]). Seen as the probable cause on a Galaxy Z Flip6 (Android 16, no DeX: its
 * USB-C output only mirrors the phone). Kept per Android build, as [LetterboxCheck] is: while it
 * applies, [PicturePath.Auto] runs the session on the work display, as on Android 17 phones without
 * desktop mode. A system update tries the glasses display again. The rules are free of Android, so
 * they run in unit tests.
 */
data class HomeRefusal(val build: String, val landed: Int) {

    /** For SharedPreferences. */
    fun encode(): String = "$build|$landed"

    /** Whether it was recorded on [build]: a record of another Android build is not used. */
    fun appliesTo(build: String): Boolean = this.build == build

    /** What Glasses Home did, for the log, the diag and the device report. */
    val where: String get() = where(landed)

    /** What the session does when Glasses Home opens on [landed] after a start on [asked] ([verdict]). */
    enum class Verdict {
        /** Glasses Home is where it was asked for. */
        Fine,

        /** Not about the running session: no session, another display, or a display that went away. */
        Ignore,

        /** The glasses display refuses apps: record it and restart the session on the work display. */
        FallBack,

        /** Glasses Home can not open where the session needs it, the work display included: stop with the reason. */
        GiveUp,
    }

    companion object {
        /** [landed] when Glasses Home did not open at all, or Android refused its start. */
        const val NOWHERE = -1

        /** The phone's own display (android.view.Display.DEFAULT_DISPLAY). */
        private const val PHONE = 0

        fun decode(s: String?): HomeRefusal? {
            val parts = s?.split('|') ?: return null
            if (parts.size != 2 || parts[0].isEmpty()) return null
            val landed = parts[1].toIntOrNull() ?: return null
            return HomeRefusal(parts[0], landed)
        }

        /** Where Glasses Home opened, in words. */
        fun where(landed: Int): String = when (landed) {
            NOWHERE -> "nowhere"
            PHONE -> "the phone's display"
            else -> "display $landed"
        }

        /**
         * What to do when Glasses Home, started on [asked], opened on [landed].
         * [sessionDisplay] and [workDisplay] are the running session's glasses display and the display
         * its apps and Glasses Home use (null: no session runs). [askedValid]: display [asked] is still
         * there when the report came. [sameSession]: no session start or stop, and no re-plug of the
         * glasses display, came between the report and now (HyperOS brings a re-plugged display back
         * under the same id, and its tasks pass through the phone's display meanwhile).
         * [sessionHostApps]: the session runs apps on the glasses display itself.
         *
         * The session falls back to the work display once: only a session with apps on the glasses
         * display falls back, and the next one runs them on the work display. When Glasses Home does
         * not stay there either, the session stops (no loop of restarts).
         */
        fun verdict(
            asked: Int,
            landed: Int,
            sessionDisplay: Int?,
            workDisplay: Int?,
            askedValid: Boolean,
            sameSession: Boolean,
            sessionHostApps: Boolean,
        ): Verdict = when {
            sessionDisplay == null || workDisplay == null || asked != workDisplay || !askedValid || !sameSession -> Verdict.Ignore
            landed == asked -> Verdict.Fine
            sessionHostApps && asked == sessionDisplay -> Verdict.FallBack
            else -> Verdict.GiveUp
        }
    }
}
