package dev.nargarnd.xrbuddy.session

import dev.nargarnd.xrbuddy.glasses.Canvas

/**
 * When the apps that were open before a mode switch open again ([SessionManager] remembers and
 * launches them). Free of Android, so the rules run in unit tests.
 */
object AppsAfterSwitch {

    enum class AtStart {
        /** The switch they were remembered for never restarted the session: old news by now. */
        Forget,
        /** This session started in the middle of the switch and is about to go: a later one opens them. */
        Wait,
        Reopen,
    }

    /**
     * A session started on a display [width] wide. [switching]: a mode switch is in flight.
     * [askedCanvas]: where a Standard/UltraWide switch went, null for the other switches. [drawsMode]:
     * the session shows the 3D desktop or the HUD; [wantsMode]: the settings ask for one of them.
     */
    fun atStart(switching: Boolean, askedCanvas: Canvas?, width: Int, drawsMode: Boolean, wantsMode: Boolean): AtStart = when {
        !switching -> AtStart.Forget
        // 3840 wide for UltraWide, 1920 for Standard.
        askedCanvas != null && (width >= 3840) != (askedCanvas != Canvas.Standard) -> AtStart.Wait
        drawsMode != wantsMode -> AtStart.Wait
        else -> AtStart.Reopen
    }

    enum class AtLaunch {
        Launch,
        /** The session is already gone (another re-plug): the next one opens them. */
        LeaveToNext,
        /** It is gone, and a newer switch remembered its own apps. */
        Drop,
    }

    /** A moment after the start, when the launch is due. [newer]: apps are remembered for another switch. */
    fun atLaunch(sessionThere: Boolean, newer: Boolean): AtLaunch = when {
        sessionThere -> AtLaunch.Launch
        newer -> AtLaunch.Drop
        else -> AtLaunch.LeaveToNext
    }
}
