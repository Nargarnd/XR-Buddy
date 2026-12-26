package dev.nargarnd.xrbuddy.session

/**
 * How apps outside the AI 3D desktop and the HUD reach the glasses (Settings › Advanced › Glasses picture).
 * Kept as a choice, as which one works depends on the phone. The rules are free of Android, so they
 * run in unit tests.
 *
 * On a plain work display apps run on a virtual display that the overlay renderer draws onto the
 * glasses: two compositions, the virtual display's and then the glasses'. A mirror of the work
 * display's windows (IWindowManager.mirrorDisplay, through the shell) on top of the overlay lets the
 * glasses compose the apps' own buffers in one pass. Perfetto on an Honor Magic V3 (Android 17), VITURE
 * Beast at 120 Hz, a 60 fps video, from the video buffer latched to the glasses' present: median
 * 12.6 ms composed, 3.4 ms mirrored, 4.1 ms with apps on the glasses display itself (docs/BUILDING.md).
 */
enum class PicturePath(val key: String) {
    /** Apps on the glasses display where the phone allows it; else the work display, mirrored. */
    Auto("auto"),

    /** Apps on a work display that the overlay composes onto the glasses: works on every phone, one frame more. */
    Composed("composed"),

    /** As [Composed], with the work display's windows mirrored on top: one composition; falls back to [Composed] if refused. */
    Mirror("mirror");

    /**
     * Whether apps run on the glasses display itself. [Auto]: up to Android 16 always, from Android 17
     * ([sdk] 37) only where the phone doesn't force the glasses to mirror it ([mirrorBuiltIn],
     * `mirror_built_in_display`; HyperOS 4 does and refuses launches there). Never when [refused]: the
     * glasses display of this phone refused Glasses Home on this Android build ([HomeRefusal]).
     */
    fun hostsApps(sdk: Int, mirrorBuiltIn: Int, refused: Boolean = false): Boolean = when (this) {
        Auto -> !refused && (sdk < 37 || mirrorBuiltIn == 0)
        Composed, Mirror -> false
    }

    /**
     * Whether a plain work display is shown as a mirror of its windows: with [Mirror], and with [Auto],
     * so that where apps can't run on the glasses display they reach it in one composition too. Only a
     * plain work display mirrors ([dev.nargarnd.xrbuddy.desktop.Desktop3D.setMirror]); it falls back
     * to the composed picture where the phone refuses.
     */
    val mirrors: Boolean get() = this != Composed

    companion object {
        /** The path saved as [key]; anything unknown (an older or newer app) is [Auto]. */
        fun of(key: String?): PicturePath = entries.firstOrNull { it.key == key } ?: Auto

        /**
         * How the work display's mirror is scaled onto a view of [viewW]x[viewH]: 1:1 when the work
         * display has the glasses' own size (the plain work display always does), else stretched to
         * fill, as the composed picture is. A size not known yet (0) leaves it 1:1.
         */
        fun mirrorScale(viewW: Int, viewH: Int, workW: Int, workH: Int): Pair<Float, Float> =
            if (viewW <= 0 || viewH <= 0 || workW <= 0 || workH <= 0) 1f to 1f
            else viewW.toFloat() / workW to viewH.toFloat() / workH
    }
}
