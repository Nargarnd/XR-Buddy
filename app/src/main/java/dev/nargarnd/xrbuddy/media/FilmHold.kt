package dev.nargarnd.xrbuddy.media

import dev.nargarnd.xrbuddy.glasses.Canvas
import dev.nargarnd.xrbuddy.session.SessionManager

/**
 * What a film set aside when it started, to be put back when it ends ([SbsSession.stop]): the
 * display mode it left (Android 17: 3D desktop, 3D Game or HUD), whether it held the 3D desktop
 * setting off, and the canvas to go back to. Kept in the `sbs` preferences while the film runs, so
 * that a process that dies during the film (a crash, an update, a force-stop) is put back by the
 * next start of the app.
 */
data class FilmHold(
    val mode: SessionManager.DisplayMode?,
    val desktopSetting: Boolean,
    val revertTo: Canvas?,
) {
    /** Nothing was set aside: nothing to keep. */
    val isEmpty: Boolean get() = mode == null && !desktopSetting && revertTo == null

    fun encode(): String = "${mode?.name.orEmpty()}|$desktopSetting|${revertTo?.name.orEmpty()}"

    companion object {
        /** Null for nothing stored, or a value this version can't read (then nothing is put back). */
        fun decode(s: String?): FilmHold? {
            val parts = s?.split('|') ?: return null
            if (parts.size != 3) return null
            val mode = parts[0].takeIf { it.isNotEmpty() }?.let { n ->
                SessionManager.DisplayMode.entries.firstOrNull { it.name == n } ?: return null
            }
            val desktopSetting = parts[1].toBooleanStrictOrNull() ?: return null
            val revertTo = parts[2].takeIf { it.isNotEmpty() }?.let { n -> Canvas.entries.firstOrNull { it.name == n } ?: return null }
            return FilmHold(mode, desktopSetting, revertTo).takeUnless { it.isEmpty }
        }
    }
}
