package dev.nargarnd.xrbuddy.session

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The phone panel's power for [LockController]: one call at a time, in the order asked, and none that
 * is out of date when its turn comes. An "on" that did not reach the panel is owed, and is sent when
 * the shell service is back ([serviceBack]): the panel must never stay dark on an unlocked phone (#248).
 *
 * [wantOn]: what the panel is to be now. [set]: the call; false when it failed or there is no service.
 */
class PanelPower(private val wantOn: () -> Boolean, private val set: suspend (Boolean) -> Boolean) {
    private val turn = Mutex()

    /** Asked off, and no "on" has reached it since. */
    private var maybeOff = false

    /** Whether the call worked; null when the opposite was asked for meanwhile, and nothing was sent. */
    suspend fun apply(on: Boolean): Boolean? = turn.withLock { if (wantOn() == on) send(on) else null }

    /** The shell service is there (again): sends the "on" that is owed. Null when none is. */
    suspend fun serviceBack(): Boolean? = turn.withLock { if (maybeOff && wantOn()) send(true) else null }

    private suspend fun send(on: Boolean): Boolean {
        if (!on) maybeOff = true // before the call: one that throws may still have reached the panel
        return set(on).also { ok -> if (on && ok) maybeOff = false }
    }
}
