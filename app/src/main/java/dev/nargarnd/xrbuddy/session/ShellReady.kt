package dev.nargarnd.xrbuddy.session

/**
 * What the session does when the shell service is ready ([SessionManager]): after Shizuku came up,
 * or after the service's process died and was bound again (a new service). Free of Android, so the
 * rules run in unit tests.
 */
object ShellReady {

    /** The shell state before this ready one, leaving out Binding. */
    enum class Before {
        /** Nothing yet: the app just started. */
        Start,
        /** Shizuku not running, or no permission for it: Shizuku came up. */
        NoShizuku,
        /** The service could not be bound, or kept dying at its start ([dev.nargarnd.xrbuddy.shell.RebindPolicy]). */
        Failed,
        /** A service was ready: this one replaces it (its process died) or repeats it. */
        Ready,
    }

    enum class Session { Active, Idle, Error, Other }

    enum class Action {
        Nothing,
        /** The session runs on a service that is gone: stop it and start it on this one. */
        Restart,
        /** Start a session (if "Start when the glasses connect" or a wait for the display ([SessionReturn]), and the other build, allow it). */
        AutoStart,
    }

    /**
     * [sameService]: this ready state has the service of the last one. [sessionOnIt]: the running
     * session started on this service.
     *
     * An active session on another service restarts. A session in Error starts again with any new
     * service. A stopped session ([Session.Idle]) starts only when Shizuku itself came up (at the
     * app's start, or Shizuku started or allowed): a service bound again, even after [Before.Failed],
     * leaves a session the user stopped alone.
     */
    fun action(before: Before, sameService: Boolean, sessionOnIt: Boolean, session: Session): Action = when {
        before == Before.Ready && sameService -> Action.Nothing
        session == Session.Active -> if (sessionOnIt) Action.Nothing else Action.Restart
        session == Session.Error -> Action.AutoStart
        session == Session.Idle && (before == Before.Start || before == Before.NoShizuku) -> Action.AutoStart
        else -> Action.Nothing
    }
}
