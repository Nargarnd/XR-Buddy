package dev.nargarnd.xrbuddy.glasses

/**
 * Which display mode of a 3840-wide canvas (UltraWide, 3D SBS) to send, on a phone that may not show
 * them all (#199): 3840x1200 first, 3840x1080 when the phone did not show that, none when it showed
 * neither ([pick]). A mode that failed is not sent again until [forget] (the glasses unplugged,
 * Start or Connect): each send re-plugs the display, and going back to 3840x1200 took away a
 * 3840x1080 that worked.
 *
 * Free of Android, so the rules run in unit tests. Changed on one thread; [describe] on any.
 */
class WideTries {

    enum class Verdict { Shown, Wait, NotShown }

    private val failed: MutableSet<Int> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** The mode to send for [canvas], or null when none is left. [blocked]: remembered as not shown by this phone. */
    fun pick(canvas: Canvas, blocked: (Int) -> Boolean): Int? = canvas.wideCodes.firstOrNull { it !in failed && !blocked(it) }

    /**
     * Whether the glasses, in [current], should get another mode of [canvas]: a better one is left. After
     * a plug-in or a start by hand 3840x1200 is tried again, so one missed switch does not leave the
     * glasses on 3840x1080 for good.
     */
    fun better(canvas: Canvas, current: Int, blocked: (Int) -> Boolean): Boolean {
        val next = pick(canvas, blocked) ?: return false
        return canvas.wideCodes.indexOf(next) < canvas.wideCodes.indexOf(current)
    }

    /** [mode] was sent and the phone did not show it. */
    fun failed(mode: Int) { failed.add(mode) }

    fun forget() = failed.clear()

    /** For diag `loop`. */
    fun describe(): String = failed.toList().sorted().joinToString { Viture.nativeDisplayModeName(it) }.ifEmpty { "none" }

    companion object {
        /** How long after the command a display of another size still counts as the switch under way. */
        const val SIZE_MS = 8_000L
        /**
         * How long the display may stay away. Longer than [SIZE_MS]: Android can ask on the phone before
         * it uses a display that comes back, and another mode sent meanwhile would ask again.
         */
        const val GONE_MS = 20_000L

        /** Whether the phone shows [mode], [sinceMs] after it was sent. [shown] null: there is no glasses display. */
        fun verdict(mode: Int, shown: GlassesController.Shown?, sinceMs: Long): Verdict = when {
            shown != null && GlassesController.fitsDisplay(mode, shown) -> Verdict.Shown
            sinceMs < (if (shown == null) GONE_MS else SIZE_MS) -> Verdict.Wait
            else -> Verdict.NotShown
        }
    }
}
