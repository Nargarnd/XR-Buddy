package dev.nargarnd.xrbuddy.session

import android.app.PendingIntent
import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

/**
 * Quick-settings tile. Active session: tap toggles Lock. Glasses plugged but no session: tap starts
 * one. Otherwise it opens the app.
 */
class SessionTileService : TileService() {

    private var job: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        val app = XrBuddyApp.from(this)
        job = combine(app.session.state, app.session.lock.locked, app.displays.display) { s, l, d -> Triple(s, l, d != null) }
            .onEach { (s, locked, plugged) -> render(s, locked, plugged) }
            .launchIn(CoroutineScope(Dispatchers.Main))
    }

    override fun onStopListening() {
        job?.cancel(); job = null
        super.onStopListening()
    }

    override fun onClick() {
        val app = XrBuddyApp.from(this)
        val state = app.session.state.value
        when {
            state is SessionManager.State.Active && app.session.lock.locked.value -> app.session.lock.unlock("tile")
            // The first lock: the trackpad opens and explains the unlock first (#122).
            state is SessionManager.State.Active && !app.tours.state.value.lockExplained -> startActivityAndCollapse(
                PendingIntent.getActivity(this, 1, dev.nargarnd.xrbuddy.trackpad.TrackpadActivity.lockIntent(this), PendingIntent.FLAG_IMMUTABLE),
            )
            state is SessionManager.State.Active -> app.session.lockRequested()
            state is SessionManager.State.Starting || state is SessionManager.State.Restoring -> Unit
            app.displays.display.value != null -> app.session.requestStart()
            else -> {
                // The launcher's intent: the app's one task comes to the front as it was, the trackpad on top if it is open (#121).
                val open = packageManager.getLaunchIntentForPackage(packageName) ?: Intent(this, MainActivity::class.java)
                val pi = PendingIntent.getActivity(this, 0, open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
                startActivityAndCollapse(pi)
            }
        }
    }

    private fun render(s: SessionManager.State, locked: Boolean, plugged: Boolean) {
        val tile = qsTile ?: return
        val (state, subtitle) = when (s) {
            is SessionManager.State.Active -> Tile.STATE_ACTIVE to if (locked) "Locked" else "Tap to lock"
            is SessionManager.State.Starting -> Tile.STATE_ACTIVE to "Starting…"
            SessionManager.State.Restoring -> Tile.STATE_INACTIVE to "Stopping…"
            is SessionManager.State.Error -> Tile.STATE_INACTIVE to if (plugged) "Error · tap to retry" else "Error"
            SessionManager.State.Idle -> Tile.STATE_INACTIVE to if (plugged) "Tap to start" else "No glasses"
        }
        tile.state = state
        tile.subtitle = subtitle
        tile.updateTile()
    }
}
