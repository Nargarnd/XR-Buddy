package dev.nargarnd.xrbuddy.session

import dev.nargarnd.xrbuddy.ui.theme.glassesViewWidth

/**
 * Where camera peek puts its picture on the glasses display, in display pixels, and how large the
 * camera's JPEG has to be decoded for it. A stereo display (the 3D SBS canvas) is two eyes side by
 * side, and each eye gets its own copy at the same place.
 */
object PeekLayout {

    /** How the camera is shown: a small window that leaves the desktop visible, or the whole view. */
    enum class Size { Small, Full }

    data class Box(val left: Int, val top: Int, val width: Int, val height: Int)

    /** The small window is this share of the width of the view (one eye, or the Wide canvas's centre), and this far from its corner. */
    private const val SMALL_SHARE = 0.4f
    private const val MARGIN_SHARE = 0.03f

    fun eyes(stereo: Boolean) = if (stereo) 2 else 1

    /**
     * The small window of every eye: 16:9 like the camera, in the bottom right corner of the eye's
     * view. Never taller than half the display. On the Wide canvas the view is its centre, where the
     * user looks: the glasses pan the 3840 px with the head (#148).
     */
    fun small(displayWidth: Int, displayHeight: Int, stereo: Boolean): List<Box> {
        val eyeW = displayWidth / eyes(stereo)
        val viewW = if (stereo) eyeW else glassesViewWidth(displayWidth, displayHeight)
        val viewLeft = (eyeW - viewW) / 2
        val margin = (viewW * MARGIN_SHARE).toInt()
        var w = (viewW * SMALL_SHARE).toInt()
        var h = w * 9 / 16
        if (h > displayHeight / 2) { h = displayHeight / 2; w = h * 16 / 9 }
        return List(eyes(stereo)) { eye -> Box(eye * eyeW + viewLeft + viewW - margin - w, displayHeight - margin - h, w, h) }
    }

    /** Width in pixels one eye's picture is drawn at. */
    fun drawnWidth(size: Size, displayWidth: Int, displayHeight: Int, stereo: Boolean): Int = when (size) {
        Size.Small -> small(displayWidth, displayHeight, stereo).first().width
        Size.Full -> displayWidth / eyes(stereo)
    }

    /**
     * The coarsest JPEG decode (1, 2 or 4: full, half or quarter size) that still has a pixel for
     * every pixel drawn. The full view of a 1080p camera on a 1920-wide eye decodes in full; the
     * small window takes the cheaper half-size decode.
     */
    fun sampleSize(jpegWidth: Int, drawnWidth: Int): Int = when {
        drawnWidth <= 0 || jpegWidth <= 0 -> 2
        jpegWidth / 4 >= drawnWidth -> 4
        jpegWidth / 2 >= drawnWidth -> 2
        else -> 1
    }
}
