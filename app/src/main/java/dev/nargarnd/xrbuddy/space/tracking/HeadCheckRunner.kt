package dev.nargarnd.xrbuddy.space.tracking

import android.content.Context
import android.os.SystemClock
import dev.nargarnd.xrbuddy.glasses.GlassesController
import dev.nargarnd.xrbuddy.glasses.XrGlasses
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Runs "Check head tracking" ([HeadCheck], #118) on the glasses in use: opens their motion sensor
 * stream for itself, watches the still part and then each move when the user says they are ready,
 * and keeps the result for the log and the device report. Main thread, but for the samples, which
 * come on the link's thread.
 *
 * It takes the stream, so it does not run while XR Space (or its calibration) tracks the head.
 */
class HeadCheckRunner(
    context: Context,
    private val glasses: XrGlasses,
    private val tracking: HeadTracking,
    private val log: (String) -> Unit,
) {
    sealed interface State {
        /** Not running. [last]: the last result, kept across an app restart; null when there is none. */
        data class Idle(val last: List<String>?) : State
        /** The glasses lie still: [progress] 0..1 of [HeadCheck.STILL_MS]. */
        data class Still(val progress: Float) : State
        /** The still part is done ([lines] so far): waiting for the user to be ready for [move]. */
        data class Ready(val move: HeadCheck.Move, val lines: List<HeadCheck.Line>) : State
        /** [move] is being watched: [progress] 0..1 of [HeadCheck.MOVE_MS]. */
        data class Moving(val move: HeadCheck.Move, val progress: Float, val lines: List<HeadCheck.Line>) : State
        /** Finished: every line, and the summary that went to the log and the report. */
        data class Done(val lines: List<HeadCheck.Line>, val summary: List<String>) : State
        /** It could not run or stopped: [reason]. */
        data class Stopped(val reason: String) : State
    }

    private val prefs = context.getSharedPreferences("head_check", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow<State>(State.Idle(stored()))
    val state: StateFlow<State> = _state

    private var job: Job? = null
    /** What the samples go to now: read on the link's thread. */
    @Volatile private var still: HeadCheck.Still? = null
    @Volatile private var turn: HeadCheck.Turn? = null
    @Volatile private var open = false
    private var bias = FloatArray(3)
    private var lines: List<HeadCheck.Line> = emptyList()
    private var stillCount = 0

    /** Why the check can't run now, for a greyed-out button; null when it can. */
    val unavailable: String?
        get() = when {
            tracking.tracker != null -> "Exit XR Space first: it uses the motion sensor now"
            else -> glasses.hostImuUnavailable
        }

    val running: Boolean get() = _state.value.let { it is State.Still || it is State.Ready || it is State.Moving }

    /** Starts the still part: the glasses lie still for [HeadCheck.STILL_MS]. */
    fun start() {
        if (running) return
        unavailable?.let { _state.value = State.Stopped(it); log("Check head tracking: not started ($it)"); return }
        val s = HeadCheck.Still()
        still = s; turn = null; lines = emptyList()
        val opened = glasses.openImu(
            GlassesController.HOST_IMU_MAX_HZ,
            { tNs, gx, gy, gz, ax, ay, az, _, _, arrivedNs ->
                still?.add(arrivedNs, gx, gy, gz, ax, ay, az)
                turn?.add(tNs, gx, gy, gz)
            },
            onStopped = { reason -> scope.launch { if (open) stop("The motion sensor stopped: $reason") } },
        )
        if (!opened) { still = null; _state.value = State.Stopped(glasses.hostImuUnavailable ?: "The motion sensor did not start"); return }
        open = true
        log("Check head tracking: started on ${model()}; the glasses lie still for ${HeadCheck.STILL_MS / 1000} s")
        job = scope.launch {
            progress(HeadCheck.STILL_MS) { _state.value = State.Still(it) }
            still = null
            bias = s.bias()
            lines = s.lines()
            stillCount = lines.size
            // With no stream there is nothing for the moves to show.
            if (s.n < HeadCheck.MIN_SAMPLES) finish() else ready(HeadCheck.Move.entries.first())
        }
    }

    /** The user is ready for the move the state asks for: it is watched for [HeadCheck.MOVE_MS]. */
    fun go() {
        val ready = _state.value as? State.Ready ?: return
        val move = ready.move
        val t = HeadCheck.Turn(bias)
        turn = t
        job = scope.launch {
            progress(HeadCheck.MOVE_MS) { _state.value = State.Moving(move, it, lines) }
            turn = null
            lines = lines + HeadCheck.judge(move, t.degrees())
            val next = HeadCheck.Move.entries.getOrNull(move.ordinal + 1)
            if (next == null) finish() else ready(next)
        }
    }

    private fun ready(move: HeadCheck.Move) {
        log("Check head tracking: waiting for \"Ready\", then: ${move.short}")
        _state.value = State.Ready(move, lines)
    }

    /** Leaves the check: the stream closes, and nothing is kept. */
    fun cancel() {
        if (!running) { if (_state.value is State.Stopped || _state.value is State.Done) _state.value = State.Idle(stored()); return }
        close()
        log("Check head tracking: left before its end")
        _state.value = State.Idle(stored())
    }

    private fun stop(reason: String) {
        close()
        log("Check head tracking: stopped ($reason)")
        _state.value = State.Stopped(reason)
    }

    private fun finish() {
        close()
        val summary = HeadCheck.summary(model(), lines.take(stillCount), lines.drop(stillCount))
        summary.forEach(log)
        prefs.edit().putString(KEY_RESULT, summary.joinToString("\n")).putLong(KEY_AT, System.currentTimeMillis()).apply()
        _state.value = State.Done(lines, summary)
    }

    private fun close() {
        job?.cancel(); job = null
        still = null; turn = null
        if (open) { open = false; glasses.closeImu() }
    }

    private suspend fun progress(ms: Long, show: (Float) -> Unit) {
        val from = SystemClock.uptimeMillis()
        while (true) {
            val p = (SystemClock.uptimeMillis() - from).toFloat() / ms
            show(p.coerceIn(0f, 1f))
            if (p >= 1f) return
            delay(100)
        }
    }

    private fun model() = glasses.state.value.marketName.ifEmpty { "these glasses" }

    /** The last result, with its age in the first line: for the device report. Null when the check never finished. */
    fun stored(): List<String>? {
        val text = prefs.getString(KEY_RESULT, null) ?: return null
        val hours = (System.currentTimeMillis() - prefs.getLong(KEY_AT, 0)) / 3_600_000
        return text.split("\n").mapIndexed { i, l -> if (i == 0) "$l (${if (hours < 1) "less than an hour" else "$hours h"} ago)" else l }
    }

    private companion object {
        const val KEY_RESULT = "result"
        const val KEY_AT = "at"
    }
}
