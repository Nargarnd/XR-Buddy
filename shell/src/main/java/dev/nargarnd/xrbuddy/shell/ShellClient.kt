package dev.nargarnd.xrbuddy.shell

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.RemoteException
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import rikka.shizuku.Shizuku

/**
 * App-side handle on Shizuku and on our [ShellService]. Tracks Shizuku availability and
 * permission, binds the UserService, and exposes the bound [IShellService].
 */
class ShellClient(
    private val context: Context,
    private val debuggable: Boolean,
    private val log: (String) -> Unit,
) {
    sealed interface State {
        /** Shizuku app not running / binder not received. */
        data object Unavailable : State
        /** Shizuku running but we lack its permission. */
        data object NeedsPermission : State
        /** Permission granted, UserService not bound yet. */
        data object Binding : State
        data class Ready(val service: IShellService, val uid: Int) : State
        data class Failed(val reason: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Unavailable)
    val state: StateFlow<State> = _state

    private val args = Shizuku.UserServiceArgs(ComponentName(context.packageName, ShellService::class.java.name))
        .daemon(false)
        .processNameSuffix("shell")
        .debuggable(debuggable)
        .version(SERVICE_VERSION)
        .tag("xrbuddy")

    private val main = Handler(Looper.getMainLooper())
    private val rebind = RebindPolicy()

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder?) {
            if (binder == null || !binder.pingBinder()) {
                _state.value = State.Failed("UserService binder invalid")
                return
            }
            val service = IShellService.Stub.asInterface(binder)
            val uid = runCatching { service.uid }.getOrDefault(-1)
            log("Shell service bound, uid=$uid")
            gaveUp = false
            _state.value = State.Ready(service, uid)
        }

        /**
         * The service's process died (Android stopped it, or it failed). The state must not keep the
         * dead service: every call to it throws. It is bound again after this callback: Shizuku drops
         * its record of the connection only when the callback returns, and a bind before that is
         * attached to the dropped record and never hears of the new service.
         */
        override fun onServiceDisconnected(name: ComponentName) {
            if (!rebind.died(SystemClock.elapsedRealtime())) {
                log("Shell service disconnected ${rebind.quickDeaths} times right after its start; not binding it again")
                gaveUp = true
                _state.value = State.Failed("The shell service keeps stopping")
                return
            }
            log("Shell service disconnected; binding it again")
            _state.value = State.Binding
            main.removeCallbacks(bindAgain)
            main.postDelayed(bindAgain, REBIND_DELAY_MS)
        }
    }

    /** Binds the service again unless something else settled the state meanwhile (Shizuku gone, a refresh). */
    private val bindAgain = Runnable { if (_state.value is State.Binding) refresh() }

    /** The service kept dying at its start ([RebindPolicy]): only a [refresh] that [retries][refresh] binds it. */
    private var gaveUp = false

    private val binderReceived = Shizuku.OnBinderReceivedListener { refresh() }
    private val binderDead = Shizuku.OnBinderDeadListener {
        log("Shizuku binder died")
        _state.value = State.Unavailable
    }
    private val permissionResult = Shizuku.OnRequestPermissionResultListener { code, result ->
        if (code == PERMISSION_REQUEST_CODE) {
            log("Shizuku permission result: ${if (result == PackageManager.PERMISSION_GRANTED) "granted" else "denied"}")
            refresh()
        }
    }

    fun attach() {
        Shizuku.addBinderReceivedListenerSticky(binderReceived)
        Shizuku.addBinderDeadListener(binderDead)
        Shizuku.addRequestPermissionResultListener(permissionResult)
    }

    fun detach() {
        Shizuku.removeBinderReceivedListener(binderReceived)
        Shizuku.removeBinderDeadListener(binderDead)
        Shizuku.removeRequestPermissionResultListener(permissionResult)
        main.removeCallbacks(bindAgain)
    }

    /**
     * Re-evaluates Shizuku state and binds the service when possible. Main thread. [retry] false (a
     * check that repeats by itself, such as the guided setup's every second) leaves a service that
     * kept dying at its start down; the user opening the app or starting a session binds it again.
     */
    fun refresh(retry: Boolean = true) {
        if (!Shizuku.pingBinder()) {
            _state.value = State.Unavailable
            return
        }
        if (Shizuku.isPreV11()) {
            _state.value = State.Failed("Shizuku too old (pre v11)")
            return
        }
        val permission = permissionOrNull() ?: run { _state.value = State.Unavailable; return }
        if (permission != PackageManager.PERMISSION_GRANTED) {
            _state.value = State.NeedsPermission
            return
        }
        if (_state.value is State.Ready) return
        // A rebind after a death is on its way ([bindAgain]): binding now would come before it.
        if (main.hasCallbacks(bindAgain)) return
        if (gaveUp && !retry) return
        bind()
    }

    fun requestPermission() {
        if (!Shizuku.pingBinder()) return
        when (permissionOrNull()) {
            null -> return
            PackageManager.PERMISSION_GRANTED -> refresh()
            else -> try {
                Shizuku.requestPermission(PERMISSION_REQUEST_CODE)
            } catch (e: RuntimeException) {
                notReady(e)
            }
        }
    }

    /**
     * This app's Shizuku permission, or null while the server can't answer it. Just after the
     * server starts, its binder answers a ping before this app is attached to it, and then every
     * call throws ("Not an attached client"); a server that dies mid-call throws too. Until then
     * Shizuku counts as not running: the binder listener, once the attach is done, and the setup
     * screen's check every second call [refresh] again.
     */
    private fun permissionOrNull(): Int? = try {
        Shizuku.checkSelfPermission()
    } catch (e: RuntimeException) {
        notReady(e)
        null
    }

    private fun notReady(e: RuntimeException) = log("Shizuku not ready for this app yet (${e.message}); trying again")

    private fun bind() {
        // Counted from the bind, not the connect: a service that dies before it answers counts too.
        rebind.binding(SystemClock.elapsedRealtime())
        _state.value = State.Binding
        try {
            Shizuku.bindUserService(args, connection)
        } catch (t: Throwable) {
            _state.value = State.Failed("bindUserService: $t")
        }
    }

    val service: IShellService?
        get() = (_state.value as? State.Ready)?.service

    /**
     * [block] on the bound service: null when none is bound, or when its process died during the call
     * ([RemoteException], logged with [what]; the service is then bound again). For calls whose
     * failure needs no other answer than the log line.
     */
    fun <T> call(what: String, block: (IShellService) -> T): T? {
        val s = service ?: return null
        return try {
            block(s)
        } catch (e: RemoteException) {
            log("$what: the shell service is gone ($e)")
            null
        }
    }

    /** Suspends until the service is bound (or throws after [timeoutMs]). */
    suspend fun await(timeoutMs: Long = 8_000): IShellService = withTimeout(timeoutMs) {
        (state.first { it is State.Ready } as State.Ready).service
    }

    companion object {
        const val PERMISSION_REQUEST_CODE = 0x5A1
        const val SERVICE_VERSION = 5
        /**
         * From the service's death to the new bind. The bind must only come after the disconnect
         * callback has returned (see onServiceDisconnected); the rest is a margin, not a measured need.
         */
        private const val REBIND_DELAY_MS = 300L
    }
}
