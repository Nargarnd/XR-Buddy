package dev.nargarnd.xrbuddy.glasses

/** The values the app shows, each with the report (Viture.CB_*) the glasses send when it changes, if any. */
enum class GlassesValue(val report: Int? = null, val nativeOnly: Boolean = false) {
    NativeMode, Brightness(Viture.CB_BRIGHTNESS), Volume(Viture.CB_VOLUME), Film(Viture.CB_FILM),
    Dof(Viture.CB_NATIVE_DOF, nativeOnly = true), Size(nativeOnly = true), Distance(nativeOnly = true), Side(nativeOnly = true),
    Wear(Viture.CB_WEAR_STATUS), DisplayMode,
}

/**
 * One read of the values the app shows, apart from [GlassesState]: it takes about ten USB requests,
 * and the glasses can report a change (their buttons, the wear sensor) in the middle of it. [into]
 * puts it in the state in one step.
 *
 * [values]: what was read. [silent]: asked, with no reply. A value in neither was not asked any more.
 */
class GlassesReading(private val values: Map<GlassesValue, Int>, val silent: Set<GlassesValue>) {
    /** The values the glasses gave a reply for. */
    val answered: Set<GlassesValue> get() = values.filterValues { it >= 0 }.keys

    operator fun get(v: GlassesValue): Int? = values[v]

    /**
     * [s] with this reading. A value in [reported], which the glasses reported since the read began,
     * is newer than what was read and stays. One with no reply stays too, or becomes [unread].
     */
    fun into(s: GlassesState, reported: Set<Int>, unread: Int? = null): GlassesState {
        fun pick(v: GlassesValue, now: Int) = if (v.report != null && v.report in reported) now else values[v] ?: unread ?: now
        return s.copy(
            brightness = pick(GlassesValue.Brightness, s.brightness),
            volume = pick(GlassesValue.Volume, s.volume),
            film = pick(GlassesValue.Film, s.film),
            nativeMode = pick(GlassesValue.NativeMode, s.nativeMode),
            dof = pick(GlassesValue.Dof, s.dof),
            displaySize = pick(GlassesValue.Size, s.displaySize),
            displayDistance = pick(GlassesValue.Distance, s.displayDistance),
            sideMode = pick(GlassesValue.Side, s.sideMode),
            // An error keeps what this link said before too (a new link starts at -1).
            wearStatus = pick(GlassesValue.Wear, s.wearStatus).let { if (it >= 0) it else s.wearStatus },
            displayMode = pick(GlassesValue.DisplayMode, s.displayMode),
        )
    }

    companion object {
        /**
         * Asks [link] for every value, [displayMode] for the display mode in native mode ([native]:
         * these glasses have one). With [stopAtSilence] the first request with no reply is the last:
         * each one takes a second, and glasses that are switching the display answer none of them.
         * Values in [last] are asked at the end, and stop nothing.
         */
        fun of(link: VitureLink, native: Boolean, stopAtSilence: Boolean, last: Set<GlassesValue>, displayMode: () -> Int): GlassesReading {
            val values = LinkedHashMap<GlassesValue, Int>()
            val silent = LinkedHashSet<GlassesValue>()
            fun ask(v: GlassesValue, get: () -> Int) {
                if (stopAtSilence && silent.any { it !in last }) return
                val r = get()
                if (r == Viture.ERROR_NO_DATA) silent += v else values[v] = r
            }
            ask(GlassesValue.NativeMode, link::nativeGetMode) // first: it says which others there are
            val mode = values[GlassesValue.NativeMode]
            for (v in (GlassesValue.entries - GlassesValue.NativeMode).sortedBy { it in last }) {
                if (v.nativeOnly && mode != Viture.MODE_NATIVE) { if (mode != null) values[v] = -1; continue }
                when (v) {
                    GlassesValue.Brightness -> ask(v, link::getBrightness)
                    GlassesValue.Volume -> ask(v, link::getVolume)
                    // VITURE's SDK link gives -1 for every failure: a lost reply there reads as unknown.
                    GlassesValue.Film -> ask(v) { link.getFilm().let { if (it == Viture.ERROR_NO_DATA.toFloat()) Viture.ERROR_NO_DATA else filmToSteps(it) } }
                    GlassesValue.Dof -> ask(v, link::nativeGetDof)
                    GlassesValue.Size -> ask(v, link::nativeGetDisplaySize)
                    GlassesValue.Distance -> ask(v, link::nativeGetDisplayDistance)
                    GlassesValue.Side -> ask(v, link::nativeGetSideMode)
                    GlassesValue.Wear -> ask(v, link::getWearStatus)
                    GlassesValue.DisplayMode -> when {
                        mode == Viture.MODE_NATIVE -> ask(v, displayMode)
                        // Native glasses that did not say their mode: it is not known which of the two to ask.
                        mode != null || !native -> ask(v, link::getDisplayModeSafe)
                    }
                    GlassesValue.NativeMode -> Unit
                }
            }
            return GlassesReading(values, silent)
        }

        private fun filmToSteps(voltage: Float): Int =
            if (voltage < 0f) -1 else (voltage * Viture.BEAST_FILM_STEPS + 0.5f).toInt()
    }
}
