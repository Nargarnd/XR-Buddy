package dev.nargarnd.xrbuddy.space

/**
 * The phone screen's mode to ask for while XR Space is open: the fastest refresh rate at the size the
 * screen has now (a mode of another size would change the screen's resolution).
 */
object FastScreen {
    data class Mode(val id: Int, val width: Int, val height: Int, val hz: Float)

    /** The fastest mode of the current one's size (it may be the current one); null with one mode only, or an unknown current one. */
    fun fastest(modes: List<Mode>, currentId: Int): Int? {
        val now = modes.firstOrNull { it.id == currentId } ?: return null
        val best = modes.filter { it.width == now.width && it.height == now.height }.maxByOrNull { it.hz } ?: return null
        return best.id.takeIf { modes.size > 1 }
    }
}
