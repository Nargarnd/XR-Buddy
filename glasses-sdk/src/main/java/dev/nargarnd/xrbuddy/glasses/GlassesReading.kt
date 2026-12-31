package dev.nargarnd.xrbuddy.glasses

/**
 * One read of the values the app shows, apart from [GlassesState]: it takes about ten USB requests,
 * and the glasses can report a change (their buttons, the wear sensor) in the middle of it. [into]
 * puts it in the state in one step. A value is null when the glasses did not answer for it, or were
 * not asked any more.
 */
data class GlassesReading(
    val nativeMode: Int?, val brightness: Int?, val volume: Int?, val film: Int?, val dof: Int?,
    val displaySize: Int?, val displayDistance: Int?, val sideMode: Int?, val wearStatus: Int?, val displayMode: Int?,
    /** Requests with no reply. */
    val silent: Int,
    /** Something was answered after a request with no reply: these glasses just don't answer that one. */
    val answeredAfterSilence: Boolean,
) {
    /**
     * [s] with this reading. A value in [reported] (Viture.CB_*), which the glasses reported since
     * the read began, is newer than what was read and stays; so does a value with no answer.
     */
    fun into(s: GlassesState, reported: Set<Int>): GlassesState {
        fun Int?.or(now: Int, report: Int? = null) = if (this == null || (report != null && report in reported)) now else this
        return s.copy(
            brightness = brightness.or(s.brightness, Viture.CB_BRIGHTNESS),
            volume = volume.or(s.volume, Viture.CB_VOLUME),
            film = film.or(s.film, Viture.CB_FILM),
            nativeMode = nativeMode.or(s.nativeMode),
            dof = dof.or(s.dof, Viture.CB_NATIVE_DOF),
            displaySize = displaySize.or(s.displaySize),
            displayDistance = displayDistance.or(s.displayDistance),
            sideMode = sideMode.or(s.sideMode),
            // An error keeps what this link said before too (a new link starts at -1).
            wearStatus = wearStatus?.takeIf { it >= 0 }.or(s.wearStatus, Viture.CB_WEAR_STATUS),
            displayMode = displayMode.or(s.displayMode),
        )
    }

    companion object {
        /**
         * Asks [link] for every value, [displayMode] for the display mode in native mode. With
         * [stopAtSilence] the first request with no reply is the last: each one takes a second, and
         * glasses that are switching the display answer none of them.
         */
        fun of(link: VitureLink, stopAtSilence: Boolean, displayMode: () -> Int): GlassesReading {
            var silent = 0
            var after = false
            fun ask(get: () -> Int): Int? {
                if (silent > 0 && stopAtSilence) return null
                val v = get()
                if (v == Viture.ERROR_NO_DATA) { silent++; return null }
                if (silent > 0 && v >= 0) after = true
                return v
            }
            val mode = ask(link::nativeGetMode)
            fun native(get: () -> Int): Int? = when (mode) { null -> null; Viture.MODE_NATIVE -> ask(get); else -> -1 }
            return GlassesReading(
                nativeMode = mode,
                brightness = ask(link::getBrightness),
                volume = ask(link::getVolume),
                film = ask { link.getFilm().let { if (it == Viture.ERROR_NO_DATA.toFloat()) Viture.ERROR_NO_DATA else filmToSteps(it) } },
                dof = native(link::nativeGetDof),
                displaySize = native(link::nativeGetDisplaySize),
                displayDistance = native(link::nativeGetDisplayDistance),
                sideMode = native(link::nativeGetSideMode),
                wearStatus = ask(link::getWearStatus),
                displayMode = if (mode == Viture.MODE_NATIVE) ask(displayMode) else if (mode == null) null else ask(link::getDisplayModeSafe),
                silent = silent, answeredAfterSilence = after,
            )
        }

        private fun filmToSteps(voltage: Float): Int =
            if (voltage < 0f) -1 else (voltage * Viture.BEAST_FILM_STEPS + 0.5f).toInt()
    }
}
