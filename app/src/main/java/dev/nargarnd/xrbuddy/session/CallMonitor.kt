package dev.nargarnd.xrbuddy.session

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.telecom.TelecomManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import dev.nargarnd.xrbuddy.shell.ShellClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Incoming-call awareness for Lock mode. Uses the public telephony callback (READ_PHONE_STATE) and
 * TelecomManager to answer/reject (ANSWER_PHONE_CALLS), with shell key events as fallback.
 */
class CallMonitor(
    private val context: Context,
    private val shell: ShellClient,
    private val log: (String) -> Unit,
) {
    enum class Phase { Idle, Ringing, OffHook }

    data class State(val phase: Phase = Phase.Idle)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private val telephony = context.getSystemService(TelephonyManager::class.java)
    private val telecom = context.getSystemService(TelecomManager::class.java)
    private var callback: TelephonyCallback? = null

    val hasPermissions: Boolean
        get() = granted(Manifest.permission.READ_PHONE_STATE) && granted(Manifest.permission.ANSWER_PHONE_CALLS)

    private fun granted(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    /** Idempotent; call again after permissions are granted. */
    fun start() {
        if (callback != null || !granted(Manifest.permission.READ_PHONE_STATE)) return
        val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
            override fun onCallStateChanged(state: Int) {
                val phase = when (state) {
                    TelephonyManager.CALL_STATE_RINGING -> Phase.Ringing
                    TelephonyManager.CALL_STATE_OFFHOOK -> Phase.OffHook
                    else -> Phase.Idle
                }
                if (phase != _state.value.phase) {
                    log("Call state: $phase")
                    _state.value = State(phase)
                }
            }
        }
        telephony.registerTelephonyCallback(context.mainExecutor, cb)
        callback = cb
    }

    /** Off the main thread: the shell fallback spawns `input`, which takes most of a second. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun answer() = scope.launch {
        if (granted(Manifest.permission.ANSWER_PHONE_CALLS)) {
            runCatching { @Suppress("DEPRECATION") telecom.acceptRingingCall() }
                .onSuccess { log("Call answered"); return@launch }
                .onFailure { log("acceptRingingCall failed: $it; using key event") }
        }
        shell.call("Call not answered") { it.exec("input keyevent KEYCODE_CALL") }
    }

    fun hangUp() = scope.launch {
        if (granted(Manifest.permission.ANSWER_PHONE_CALLS)) {
            runCatching { @Suppress("DEPRECATION") telecom.endCall() }
                .onSuccess { log("Call ended/rejected"); return@launch }
                .onFailure { log("endCall failed: $it; using key event") }
        }
        shell.call("Call not ended") { it.exec("input keyevent KEYCODE_ENDCALL") }
    }
}
