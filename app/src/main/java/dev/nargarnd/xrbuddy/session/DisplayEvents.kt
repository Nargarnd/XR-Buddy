package dev.nargarnd.xrbuddy.session

import kotlin.math.abs

/**
 * What the session does when the glasses display goes, comes back, or changes ([SessionManager]
 * carries it out). Free of Android, so the rules run in unit tests.
 */
object DisplayEvents {

    /** The glasses display as an event shows it, or as the running session started on it. */
    data class Shown(
        val displayId: Int,
        /** [GlassesDisplayMonitor.Info.plug]. */
        val plug: Int,
        val width: Int,
        val height: Int,
        val hz: Float,
    ) {
        /**
         * The same mode as [other] (size and refresh rate): a re-plug into the same mode is what a
         * loop does (#193). A re-plug into another mode is a mode change, by the app or the glasses'
         * own buttons, and is not counted ([RestartGuard]).
         */
        fun sameMode(other: Shown): Boolean =
            width == other.width && height == other.height && abs(hz - other.hz) < 5f
    }

    sealed interface Session {
        data object Idle : Session
        data object Starting : Session
        data object Error : Session
        /** A stop under way. */
        data object Restoring : Session
        /** Running, on the display as it was when the session started. */
        data class Active(val on: Shown) : Session
    }

    sealed interface Action {
        data object Nothing : Action

        /** The display went away under a session: stop it. It can come back with the display ([SessionReturn]). */
        data object Stop : Action

        /**
         * The display went away after an error: nothing to recover from any more, and a re-plug gets
         * a clean start. A start that failed late may have left Glasses Home or the service behind:
         * take it all down.
         */
        data object CleanUp : Action

        /**
         * The display is there and no session runs: start one, if a start by itself is allowed.
         * [counted]: a start that failed is tried again on each display event, which can loop.
         */
        data class Start(val counted: RestartGuard.Cause?) : Action

        /** The session is on a display that is no longer what it started on: stop it and start it on this one. */
        data class Restart(val why: Why, val counted: RestartGuard.Cause?) : Action
    }

    enum class Why {
        /**
         * Another display took its place. Samsung (One UI) replaces the display between two
         * 3840-wide canvases (Wide -> 3D) without ever reporting it gone: the session would stay on a
         * display that no longer exists.
         */
        Replaced,

        /**
         * A re-plug shorter than the monitor's confirmation: the display is back under the same id
         * and was never gone for us, but the renderer overlay and the cursor went with the old one
         * (HyperOS then mirrors the phone). On Android 17 every canvas or refresh change on the Beast
         * is such a re-plug, about 1.1 s long.
         */
        Replugged,

        /**
         * A canvas switch usually re-plugs the display, but sometimes it only resizes it in place.
         * The session must still restart: Android moved Glasses Home off the display (leaving HyperOS
         * to mirror the phone) and the 3D desktop depends on the new size.
         */
        Resized,
    }

    /** [shown]: the glasses display now, null when it is gone. */
    fun action(shown: Shown?, session: Session): Action = when {
        shown == null -> when (session) {
            is Session.Active, Session.Starting -> Action.Stop
            Session.Error -> Action.CleanUp
            Session.Idle, Session.Restoring -> Action.Nothing
        }
        else -> when (session) {
            Session.Idle -> Action.Start(counted = null)
            Session.Error -> Action.Start(RestartGuard.Cause.StartFailed)
            is Session.Active -> restart(shown, session.on)
            Session.Starting, Session.Restoring -> Action.Nothing
        }
    }

    /**
     * A session stopped because its display went away ([Action.Stop]). With the glasses still on USB
     * the display is expected back, and the session with it: that is a restart, which can loop.
     * Without them it is an unplug.
     */
    fun countedAfterStop(onUsb: Boolean): RestartGuard.Cause? = RestartGuard.Cause.Removed.takeIf { onUsb }

    private fun restart(shown: Shown, on: Shown): Action = when {
        shown.displayId != on.displayId -> Action.Restart(Why.Replaced, RestartGuard.Cause.Replaced.takeIf { shown.sameMode(on) })
        shown.plug != on.plug -> Action.Restart(Why.Replugged, RestartGuard.Cause.Replugged.takeIf { shown.sameMode(on) })
        // Another size is another mode (the glasses' own 2D/3D button, too): not counted.
        shown.width != on.width || shown.height != on.height -> Action.Restart(Why.Resized, counted = null)
        else -> Action.Nothing
    }
}
