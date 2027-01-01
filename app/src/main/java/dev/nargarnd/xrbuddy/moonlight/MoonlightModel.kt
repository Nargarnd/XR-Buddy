package dev.nargarnd.xrbuddy.moonlight

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.BitmapFactory
import android.os.IBinder
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.limelight.binding.PlatformBinding
import com.limelight.computers.ComputerManagerListener
import com.limelight.computers.ComputerManagerService
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.NvApp
import com.limelight.nvstream.http.NvHTTP
import com.limelight.nvstream.http.PairingManager
import com.limelight.nvstream.wol.WakeOnLanSender
import com.limelight.utils.ServerHelper
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.text.UiText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.StringReader
import kotlin.concurrent.thread

/**
 * What the Moonlight screen shows, kept in step with Artemis' [ComputerManagerService]: the PCs it
 * finds or knows, the selected one's apps (from its app-list poller), and pairing progress.
 * Everything that talks to a host runs off the main thread; the UI only reads [state].
 */
class MoonlightModel(private val context: Context, private val scope: CoroutineScope, private val log: (String) -> Unit) {

    /** One PC as the UI needs it; [details] is the service's live object, for Artemis calls. */
    data class Pc(
        val uuid: String,
        val name: String,
        val state: ComputerDetails.State,
        val pairState: PairingManager.PairState?,
        val runningGameId: Int,
        val details: ComputerDetails,
    ) {
        val online get() = state == ComputerDetails.State.ONLINE
        val paired get() = pairState == PairingManager.PairState.PAIRED
    }

    /** A pairing in progress: the PIN to type on the host, or how it ended. */
    data class Pairing(val pcName: String, val pin: String?, val waiting: Boolean)

    data class State(
        val ready: Boolean = false,
        val pcs: List<Pc> = emptyList(),
        val selected: String? = null,
        val apps: List<NvApp> = emptyList(),
        val appsLoaded: Boolean = false,
        val pairing: Pairing? = null,
        /** A one-line outcome (pairing failed, game quit…); cleared by the next action. */
        val message: UiText? = null,
    ) {
        val pc get() = pcs.firstOrNull { it.uuid == selected }
        val running get() = pc?.runningGameId?.takeIf { it != 0 }?.let { id -> apps.firstOrNull { it.appId == id } }
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    @Volatile private var binder: ComputerManagerService.ComputerManagerBinder? = null
    private var poller: ComputerManagerService.ApplistPoller? = null
    private var pollerFor: String? = null
    /** The app list poller that is being made ([ensureAppPoller]); null once it runs or is not wanted. */
    private var pollerAsked: Any? = null
    private var lastRawAppList: String? = null
    private var bound = false

    /**
     * Held while the PC polling starts or stops, so that one that is late can't come after [stop].
     * Taken before the service's locks and this object's, never inside one of them. The service holds
     * a lock of its own (the PC's, or its list's) when it calls [listener]: nothing there may ask the
     * service for something that takes another.
     */
    private val pollLock = Any()
    /** Counts [start] and [stop]: work begun in an earlier turn starts no polling (#255). Changed under [pollLock]. */
    @Volatile private var turn = 0
    /** The PC polling runs: only then the app list is polled too. */
    @Volatile private var polling = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            val b = service as ComputerManagerService.ComputerManagerBinder
            val mine = turn
            thread(name = "moonlight-bind", isDaemon = true) {
                b.waitForReady()
                // The library may have closed meanwhile.
                if (startUpdates(b, mine)) _state.update { it.copy(ready = true) }
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            binder = null
        }
    }

    private val listener = ComputerManagerListener { details -> onComputerUpdated(details) }

    fun start() {
        if (bound) return
        synchronized(pollLock) { turn++ }
        bound = context.bindService(Intent(context, ComputerManagerService::class.java), connection, Context.BIND_AUTO_CREATE)
    }

    fun stop() {
        synchronized(pollLock) {
            stopUpdates(turn)
            turn++
            binder = null
        }
        if (bound) runCatching { context.unbindService(connection) }
        bound = false
    }

    /** Starts the polling through [b] for the turn [mine]; false when that is over. */
    private fun startUpdates(b: ComputerManagerService.ComputerManagerBinder, mine: Int): Boolean = synchronized(pollLock) {
        if (mine != turn) return false
        binder = b
        polling = true
        b.startPolling(listener)
        true
    }

    private fun stopUpdates(mine: Int) = synchronized(pollLock) {
        if (mine != turn) return
        // The PCs first: an update after the app list's end would start that one again.
        polling = false
        binder?.stopPolling()
        stopAppPoller()
    }

    @Synchronized
    private fun onComputerUpdated(details: ComputerDetails) {
        val uuid = details.uuid ?: return
        val pc = Pc(uuid, details.name ?: "PC", details.state, details.pairState, details.runningGameId, details)
        if (_state.value.pcs.none { it.uuid == uuid && it.state == details.state }) log("Moonlight: ${pc.name} ${details.state} ${details.pairState} permission=0x${Integer.toHexString(details.permission)}")
        _state.update { s ->
            val pcs = (s.pcs.filter { it.uuid != uuid } + pc).sortedBy { it.name.lowercase() }
            // First choice: an online, paired PC; else whichever came first.
            val selected = s.selected?.takeIf { id -> pcs.any { it.uuid == id } }
                ?: pcs.firstOrNull { it.online && it.paired }?.uuid
                ?: pcs.firstOrNull()?.uuid
            s.copy(pcs = pcs, selected = selected)
        }
        val s = _state.value
        val selected = s.pc ?: return
        if (selected.uuid != uuid) return
        if (selected.online && selected.paired) {
            ensureAppPoller(uuid)
            val raw = details.rawAppList
            if (raw != null && raw != lastRawAppList) {
                lastRawAppList = raw
                val apps = runCatching { NvHTTP.getAppListByReader(StringReader(raw)).toList() }.getOrElse { emptyList() }
                _state.update { it.copy(apps = apps, appsLoaded = true) }
            }
        } else {
            stopAppPoller()
        }
    }

    /**
     * Polls the app list of the PC [uuid], when that does not run yet. On a thread of its own: it needs
     * the service's live object for the PC (its polling keeps that one up to date), and the lock for
     * that must not be waited for in an update from the service, which holds the PC's own lock then.
     */
    @Synchronized
    private fun ensureAppPoller(uuid: String) {
        if (pollerFor == uuid) return
        stopAppPoller()
        val b = binder ?: return
        if (!polling) return
        val asked = Any()
        pollerAsked = asked
        pollerFor = uuid
        thread(name = "moonlight-applist", isDaemon = true) {
            val live = b.getComputer(uuid)
            synchronized(this) {
                // Stopped, or another PC selected, meanwhile.
                if (pollerAsked !== asked) return@synchronized
                pollerAsked = null
                // Found just now and not in the service's list yet: its next update asks again.
                if (live == null) pollerFor = null else poller = b.createAppListPoller(live).also { it.start() }
            }
        }
    }

    @Synchronized
    private fun stopAppPoller() {
        poller?.stop()
        poller = null
        pollerAsked = null
        pollerFor = null
        lastRawAppList = null
    }

    fun select(uuid: String) {
        if (_state.value.selected == uuid) return
        stopAppPoller()
        _state.update { it.copy(selected = uuid, apps = emptyList(), appsLoaded = false, message = null) }
        _state.value.pc?.let { onComputerUpdated(it.details) }
    }

    fun dismissMessage() = _state.update { it.copy(message = null) }

    private fun http(pc: ComputerDetails): NvHTTP {
        val b = binder ?: error("Moonlight service not running")
        return NvHTTP(ServerHelper.getCurrentAddressFromComputer(pc), pc.httpsPort, b.uniqueId, pc.serverCert, PlatformBinding.getCryptoProvider(context))
    }

    /** Pairs with [pc]: shows a PIN to type on the host and waits for it (the host decides when). */
    fun pair(pc: Pc) {
        val b = binder ?: return
        if (!pc.online) { _state.update { it.copy(message = UiText(R.string.moonlight_offline_pc, pc.name)) }; return }
        val pin = PairingManager.generatePinString()
        val mine = turn
        _state.update { it.copy(pairing = Pairing(pc.name, pin, waiting = true), message = null) }
        thread(name = "moonlight-pair", isDaemon = true) {
            val message = try {
                stopUpdates(mine)
                b.waitForPollingStopped()
                val http = http(pc.details)
                if (http.pairState == PairingManager.PairState.PAIRED) null else {
                    val pm = http.pairingManager
                    when (pm.pair(http.getServerInfo(true), pin, null)) {
                        PairingManager.PairState.PAIRED -> {
                            b.getComputer(pc.uuid)?.serverCert = pm.pairedCert
                            b.invalidateStateForComputer(pc.uuid)
                            null
                        }
                        PairingManager.PairState.PIN_WRONG -> UiText(R.string.moonlight_pin_wrong)
                        PairingManager.PairState.ALREADY_IN_PROGRESS -> UiText(R.string.moonlight_pair_other, pc.name)
                        else -> if (pc.runningGameId != 0) UiText(R.string.moonlight_pair_busy, pc.name) else UiText(R.string.moonlight_pair_failed_with, pc.name)
                    }
                }
            } catch (e: Exception) {
                log("Moonlight: pairing with ${pc.name} failed: $e")
                e.message?.let { UiText.plain(it) } ?: UiText(R.string.moonlight_pair_failed)
            }
            log("Moonlight: pairing with ${pc.name}: ${message ?: "paired"}")
            _state.update { it.copy(pairing = null, message = message) }
            startUpdates(b, mine)
        }
    }

    fun cancelPairing() = _state.update { it.copy(pairing = null) }

    fun wake(pc: Pc) {
        thread(name = "moonlight-wol", isDaemon = true) {
            val msg = runCatching { WakeOnLanSender.sendWolPacket(pc.details); UiText(R.string.moonlight_wake_sent, pc.name) }
                .getOrElse { UiText(R.string.moonlight_wake_failed, pc.name, it.message ?: it.toString()) }
            _state.update { it.copy(message = msg) }
        }
    }

    /** Quits whatever runs on [pc], then [then] (on the main thread) if it worked. */
    fun quit(pc: Pc, then: (() -> Unit)? = null) {
        val name = _state.value.running?.appName
        /** [withName] has the game's name in it; [without] is for one that is not known. */
        fun about(withName: Int, without: Int) = if (name != null) UiText(withName, name) else UiText(without)
        scope.launch {
            val msg = withContext(Dispatchers.IO) {
                val failed = about(R.string.moonlight_quit_failed, R.string.moonlight_quit_failed_game)
                runCatching { if (http(pc.details).quitApp()) null else failed }.getOrElse { e ->
                    if ((e as? com.limelight.nvstream.http.HostHttpResponseException)?.errorCode == 599) about(R.string.moonlight_quit_other, R.string.moonlight_quit_other_game)
                    else e.message?.let { UiText.plain(it) } ?: failed
                }
            }
            _state.update { it.copy(message = msg ?: about(R.string.moonlight_quit_done, R.string.moonlight_quit_done_game)) }
            binder?.invalidateStateForComputer(pc.uuid)
            if (msg == null) then?.invoke()
        }
    }

    /**
     * A stream in a window of XR Space (#132): the window's display, and what the stream asks for
     * there, the display's own size and rate, whatever Moonlight's settings say.
     */
    data class WindowStream(val displayId: Int, val width: Int, val height: Int, val fps: Float)

    /**
     * Whether a stream can start here; when it can't, the reason is the screen's message. In a
     * [window] of XR Space it can't with Artemis' "Fully External Display Mode" on (see [play]).
     */
    fun canPlayIn(window: WindowStream?): Boolean {
        if (window == null) return true
        val on = com.limelight.preferences.PreferenceConfiguration.readPreferences(context).enableFullExDisplay
        if (on) {
            log("Moonlight: not started in a window of XR Space: Fully External Display Mode is on")
            _state.update { it.copy(message = WINDOW_NEEDS_SETTING_OFF) }
        }
        return !on
    }

    /**
     * Starts (or resumes) [app] on [pc] in Moonlight's stream activity, on [activity]'s display.
     * In a [window] of XR Space the stream activity is told that display: it then asks the PC for
     * the display's size and rate and fills it (Artemis' path for an external display), with no
     * picture-in-picture. Not with Artemis' "Fully External Display Mode" on: that mode picks a
     * display itself (the glasses' own, under the space), so the stream is refused with the reason.
     */
    fun play(activity: android.app.Activity, pc: Pc, app: NvApp, window: WindowStream? = null) {
        val b = binder ?: return
        val prefs = com.limelight.preferences.PreferenceConfiguration.readPreferences(context)
        val vDisplay = prefs.useVirtualDisplay && pc.details.vDisplaySupported && pc.details.vDisplayDriverReady
        if (window == null) {
            log("Moonlight: start ${app.appName} on ${pc.name}")
            ServerHelper.doStart(activity, app, pc.details, b, vDisplay)
            return
        }
        if (pc.details.state == ComputerDetails.State.OFFLINE || pc.details.activeAddress == null) {
            _state.update { it.copy(message = UiText(R.string.moonlight_offline_pc, pc.name)) }
            return
        }
        if (!canPlayIn(window)) return
        val intent = ServerHelper.createStartIntent(activity, app, pc.details, b, vDisplay)
        intent.putExtra(com.limelight.Game.EXTRA_DISPLAY_ID, window.displayId)
        log("Moonlight: start ${app.appName} on ${pc.name} in a window of XR Space, ${window.width}x${window.height} at ${window.fps.toInt()} Hz (display ${window.displayId})")
        activity.startActivity(intent)
    }

    companion object {
        /** Why a stream does not start in a window of XR Space while Artemis' own second-screen mode is on. */
        val WINDOW_NEEDS_SETTING_OFF = UiText(R.string.moonlight_window_setting)
    }

    // ---- box art ----

    private val art = LruCache<String, ImageBitmap>(48)
    @OptIn(ExperimentalCoroutinesApi::class)
    private val artDispatcher = Dispatchers.IO.limitedParallelism(3)

    /** The host's box art for [app], cached; null if it has none or can't be reached. */
    suspend fun boxArt(pc: Pc, app: NvApp): ImageBitmap? {
        val key = "${pc.uuid}/${app.appId}"
        art.get(key)?.let { return it }
        return withContext(artDispatcher) {
            runCatching {
                http(pc.details).getBoxArt(app).use { BitmapFactory.decodeStream(it) }?.asImageBitmap()
            }.getOrNull()?.also { art.put(key, it) }
        }
    }
}
