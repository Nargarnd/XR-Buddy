package dev.nargarnd.xrbuddy.glasses

/**
 * What the phone sees as the glasses display. Each canvas is a native display mode family; the
 * Beast firmware (20.0.01.026) accepts every primary code below, see docs/SDK-VERIFICATION.md.
 * Changing canvas re-plugs the display, so the session restarts.
 */
enum class Canvas(val label: String, private val code60: Int, private val code120: Int?, val fallback: Int?) {
    /** 1920x1200, the "Calm cockpit" canvas; the only one with a 120 Hz variant the firmware takes. */
    Standard("Standard", Viture.NATIVE_DISPLAY_1920_1200_60, Viture.NATIVE_DISPLAY_1920_1200_120, null),
    /** 3840x1200 across the field of view; the glasses pan it with head tracking (Anchor only). */
    UltraWide("UltraWide", Viture.NATIVE_DISPLAY_ULTRAWIDE_3840_1200_60, null, Viture.NATIVE_DISPLAY_ULTRAWIDE_3840_1080_60),
    /** 3840x1200 split per eye: left half to the left eye, right half to the right. For SBS video. */
    Sbs3D("3D SBS", Viture.NATIVE_DISPLAY_3D_SBS_3840_1200_60, null, Viture.NATIVE_DISPLAY_3D_SBS_3840_1080_60);

    /** The modes of a 3840-wide canvas in the order they are tried ([WideTries]); empty for Standard. */
    val wideCodes: List<Int> get() = if (fallback != null) listOf(code60, fallback) else emptyList()

    /** The name a user sees, as the display modes are named (#153); [label] stays for the logs. */
    val userLabel: String get() = when (this) {
        Standard -> "Standard"
        UltraWide -> "Wide"
        Sbs3D -> "3D"
    }

    /** The display-mode code to request; 120 Hz only where the firmware offers it. */
    fun code(prefer120Hz: Boolean): Int = if (prefer120Hz) code120 ?: code60 else code60

    /**
     * Another code of this canvas than [code] (the other refresh rate, else the 1080-line variant):
     * sent first when the glasses believe they are in [code] already and so ignore it.
     */
    fun sibling(code: Int): Int? = listOfNotNull(code60, code120, fallback).firstOrNull { it != code }

    companion object {
        /** The canvas a display-mode code belongs to, or null for codes outside the three families. */
        fun of(code: Int): Canvas? = when {
            code == Viture.NATIVE_DISPLAY_1920_1200_60 || code == Viture.NATIVE_DISPLAY_1920_1200_120 -> Standard
            // 1080-line glasses (VITURE One, Pro...) and the Beast in side mode.
            code == Viture.NATIVE_DISPLAY_1920_1080_60 || code == Viture.NATIVE_DISPLAY_1920_1080_120 -> Standard
            Viture.isUltraWide(code) -> UltraWide
            Viture.isSbs(code) -> Sbs3D
            else -> null
        }
    }
}
