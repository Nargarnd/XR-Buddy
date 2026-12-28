package dev.nargarnd.xrbuddy.session

/**
 * Whether a session that stopped comes back when the glasses' display does (#215). A display mode
 * switch, or another re-plug with the glasses still on USB, can take the display away long enough to
 * stop the session. That session comes back with the display, whatever "Start when the glasses connect" says: the setting is
 * about glasses that are plugged in, not about a session that was running. Free of Android, so the
 * rules run in unit tests.
 */
object SessionReturn {
    /**
     * A session stops: does it wait for its display? [was]: whether it already waited (a start
     * that failed in between keeps the wait). [running]: it was active or starting. [glassesThere]:
     * the glasses are still on USB, or a switch the app asked for is under way (some phones
     * enumerate the USB link again at each re-plug).
     */
    fun waits(was: Boolean, running: Boolean, userRequested: Boolean, glassesThere: Boolean): Boolean = when {
        userRequested -> false
        running -> glassesThere
        else -> was
    }

    /** The glasses' display is there and no session runs: does one start by itself? */
    fun starts(autoStart: Boolean, waits: Boolean): Boolean = autoStart || waits
}
