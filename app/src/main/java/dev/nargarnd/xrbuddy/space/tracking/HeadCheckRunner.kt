package dev.nargarnd.xrbuddy.space.tracking

import android.content.Context
import android.os.SystemClock
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.glasses.GlassesController
import dev.nargarnd.xrbuddy.glasses.HostImuAxes
import dev.nargarnd.xrbuddy.glasses.ImuAxes
import dev.nargarnd.xrbuddy.glasses.XrGlasses
import dev.nargarnd.xrbuddy.session.GlassesSelector
import dev.nargarnd.xrbuddy.text.UiText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * On a 1S the control socket can be ready while the driver is still reading the stabilizer
 * and opening the separate sensor socket. Allow that work and a retry before timing the check.
 * A stopped stream or a cancelled run must never count as a first sample.
 */
internal suspend fun awaitFirst1sSample(
    active: () -> Boolean,
    sample: () -> Long,
    after: Long = 0L,
    timeoutMs: Long = FIRST_1S_SAMPLE_MS,
): Boolean = withTimeoutOrNull(timeoutMs) {
    while (active()) {
        if (sample() > after) return@withTimeoutOrNull true
        delay(40)
    }
    false
} ?: false

internal const val FIRST_1S_SAMPLE_MS = 12_000L

/**
 * Runs "Check head tracking" ([HeadCheck], #118) on the glasses in use: opens their motion sensor
 * stream for itself, watches the still part and then each move when the user says they are ready,
 * and keeps the result for the log and the device report. Main thread, but for the samples, which
 * come on the link's thread.
 *
 * The stream has one user at a time. The check does not start while XR Space (or its calibration)
 * tracks the head, and while it runs the head tracker does not start ([HeadTracking.heldBy]), so
 * XR Space is greyed. Should the samples stop all the same (an unplug, a session stop), the run
 * ends with that reason and no result: a result is only what the glasses showed.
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
        /**
         * The wearer looks ahead during [leadIn]. Record this phase for diagnostics only.
         * [progress] runs from 0 to 1 separately for the countdown and the scored movement.
         */
        data class Moving(val move: HeadCheck.Move, val leadIn: Boolean, val progress: Float, val lines: List<HeadCheck.Line>) : State
        /**
         * Finished: every line, and the summary that went to the log and the report. [axes]: what the
         * moves say of the IMU axes (#195); null when the moves were not made or the axes are not known.
         */
        data class Done(val lines: List<HeadCheck.Line>, val summary: List<String>, val axes: Axes? = null) : State
        /** It could not run or stopped: [reason]. No result is kept. */
        data class Stopped(val reason: UiText) : State
    }

    /**
     * The IMU axes after a run (#195): [now] the glasses' ([XrGlasses.hostImuAxes]), [fit] what the
     * moves gave, and [note] what the last action on them did, or why it could not.
     */
    data class Axes(val now: HostImuAxes, val fit: ImuAxesFit.Result, val note: UiText? = null) {
        /** Axes from the moves that differ from the ones in use: "Use these axes for these glasses" stores them. */
        val offer: ImuAxes? get() = (fit as? ImuAxesFit.Result.Found)?.axes?.takeIf { it != now.inUse }

        /** Axes stored for these glasses: "Go back to the standard axes" removes them. */
        val canReset: Boolean get() = now.stored != null

        /** The moves give the model's own axes, and other ones are stored: only "Go back to the standard axes" applies. */
        val offerIsStandard: Boolean get() = offer != null && offer == now.model
    }

    private val prefs = context.getSharedPreferences("head_check", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow<State>(State.Idle(stored()))
    val state: StateFlow<State> = _state

    private var job: Job? = null
    private var watchdog: Job? = null
    /** What the samples go to now: read on the link's thread. */
    @Volatile private var still: HeadCheck.Still? = null
    @Volatile private var turn: HeadCheck.Turn? = null
    /** Uptime of the last sample: the watchdog ends a run whose stream went silent. */
    @Volatile private var lastSampleAt = 0L
    /** This run, for its stream's callbacks: one that comes after the run ended is not the next run's. */
    @Volatile private var run: Any? = null
    private var bias = FloatArray(3)
    /** The accelerometer's mean in the still part, as read: [ImuAxesFit] checks the found axes against it. */
    private var stillGravity = FloatArray(3)
    private var lines: List<HeadCheck.Line> = emptyList()
    private var stillCount = 0
    private val motionReport = mutableListOf<String>()
    /** Each move's turn as read, in degrees: what [ImuAxesFit] works from. */
    private val moveDegrees = HashMap<HeadCheck.Move, FloatArray>()
    /** The axes the moves were read with, taken while the stream is open. */
    private var axesOfRun: HostImuAxes? = null

    /** Why the check can't run now, for a greyed-out button; null when it can. */
    val unavailable: UiText?
        get() = when {
            running -> null
            tracking.tracker != null -> UiText(R.string.space_uses_sensor)
            else -> glasses.hostImuUnavailable
        }

    val running: Boolean get() = _state.value.let { it is State.Still || it is State.Ready || it is State.Moving }

    /** Starts the still part: the glasses lie still for [HeadCheck.STILL_MS]. */
    fun start() {
        if (running) return
        unavailable?.let { _state.value = State.Stopped(it); log("Check head tracking: not started ($it)"); return }
        val token = Any()
        val controller = (glasses as? GlassesSelector)?.takeIf { it.isXrealControl && it.xreal.isOneS }?.xreal
        val linkWait = controller?.takeUnless { it.state.value.phase == GlassesController.Phase.Connected }?.startupTimeoutMs ?: 0L
        still = null; turn = null; lines = emptyList()
        moveDegrees.clear(); motionReport.clear(); axesOfRun = null
        // From here XR Space's tracker does not start: it would take the stream.
        tracking.heldBy = HELD
        run = token
        lastSampleAt = 0L
        val opened = glasses.openImu(
            GlassesController.HOST_IMU_MAX_HZ,
            { tNs, gx, gy, gz, ax, ay, az, _, _, arrivedNs ->
                if (run === token) {
                    lastSampleAt = SystemClock.uptimeMillis()
                    still?.add(arrivedNs, gx, gy, gz, ax, ay, az)
                    turn?.add(tNs, gx, gy, gz, ax, ay, az, arrivedNs)
                }
            },
            onStopped = { reason -> scope.launch { if (run === token) stop(UiText(R.string.head_check_stopped, reason)) } },
        )
        if (!opened) { run = null; tracking.heldBy = null; _state.value = State.Stopped(glasses.hostImuUnavailable ?: UiText(R.string.head_check_not_started)); return }
        _state.value = State.Still(0f)
        job = scope.launch {
            if (controller != null && !awaitFirst1sSample(
                    active = { run === token && controller.imuInUse && controller.isOneS },
                    sample = { lastSampleAt },
                    timeoutMs = linkWait + FIRST_1S_SAMPLE_MS,
                )) {
                stop(controller.hostImuUnavailable ?: UiText(R.string.xreal_stream))
                return@launch
            }
            log("Check head tracking: started on ${model()}; the glasses lie still for ${HeadCheck.STILL_MS / 1000} s")
            watchdog = scope.launch watch@{
                // Not before the still part is over: a start that never brings a sample is its finding, and is kept.
                delay(HeadCheck.STILL_MS + 1_000)
                while (true) {
                    if (SystemClock.uptimeMillis() - lastSampleAt > HeadCheck.SILENT_MS) { stop(UiText(R.string.head_check_silent)); return@watch }
                    delay(500)
                }
            }
            val s = HeadCheck.Still()
            progress(HeadCheck.STILL_MS) { p ->
                // Measured once the stream's rate is settled.
                if (still == null && p * HeadCheck.STILL_MS >= HeadCheck.SETTLE_MS) still = s
                _state.value = State.Still(p)
            }
            still = null
            bias = s.bias()
            stillGravity = s.gravity()
            lines = s.lines()
            stillCount = lines.size
            // With no stream there is nothing for the moves to show.
            if (s.n < HeadCheck.MIN_SAMPLES) finish() else ready(HeadCheck.Move.entries.first())
        }
    }

    private fun ready(move: HeadCheck.Move) {
        log("Check head tracking: waiting for \"Ready\", then: ${move.short}")
        _state.value = State.Ready(move, lines)
        // The stream is open, and the glasses' own head tracking off, while it waits: not for ever.
        job = scope.launch {
            delay(HeadCheck.READY_WAIT_MS)
            stop(UiText(R.string.head_check_no_move, HeadCheck.READY_WAIT_MS / 1000))
        }
    }

    /** The user is ready for the move the state asks for: after a moment to look ahead, it is watched for [HeadCheck.MOVE_MS]. */
    fun go() {
        val ready = _state.value as? State.Ready ?: return
        val move = ready.move
        job?.cancel()
        job = scope.launch {
            // Measure the countdown separately so an early turn is visible but cannot
            // contaminate the axis calibration with a glance up from the phone.
            val lead = HeadCheck.Turn(bias)
            turn = lead
            progress(HeadCheck.LEAD_MS) { _state.value = State.Moving(move, leadIn = true, it, lines) }
            val t = HeadCheck.Turn(bias)
            turn = t
            progress(HeadCheck.MOVE_MS) { _state.value = State.Moving(move, leadIn = false, it, lines) }
            turn = null
            val before = lead.snapshot()
            val motion = t.snapshot()
            val deg = motion.net
            val tilt = motion.tiltFrom(before, move)
            motionReport += before.describe("$move prepare")
            motionReport += motion.describe("$move measure") +
                (tilt?.let { java.lang.String.format(java.util.Locale.US, " gravityDeltaDeg=%.1f", it) } ?: "")
            moveDegrees[move] = deg
            // The stream is open: these are the axes the move was read with.
            if (axesOfRun == null) axesOfRun = glasses.hostImuAxes
            val detail = UiText(R.string.head_check_angles, before.peakSize, motion.peakSize, motion.netSize)
            lines = lines + HeadCheck.judge(move, deg).copy(detail = detail)
            val next = HeadCheck.Move.entries.getOrNull(move.ordinal + 1)
            if (next == null) finish() else ready(next)
        }
    }

    /** Leaves the check: the stream closes, and nothing is kept. A result on the screen goes back to "the last result". */
    fun cancel() {
        if (!running) { if (_state.value !is State.Idle) _state.value = State.Idle(stored()); return }
        close()
        log("Check head tracking: left before its end")
        _state.value = State.Idle(stored())
    }

    private fun stop(reason: UiText) {
        if (!running) return
        close()
        log("Check head tracking: stopped ($reason)")
        _state.value = State.Stopped(reason)
    }

    private fun finish() {
        close()
        // What the moves say of the axes (#195): only when every move was made, with known axes.
        val read = axesOfRun
        val axes = if (read != null && moveDegrees.size == HeadCheck.Move.entries.size) Axes(read, ImuAxesFit.fit(read.read, moveDegrees, stillGravity)) else null
        val summary = HeadCheck.summary(model(), lines.take(stillCount), lines.drop(stillCount)) + listOfNotNull(axes?.let { axesLine(it) }) + motionReport
        summary.forEach(log)
        prefs.edit().putString(KEY_RESULT, summary.joinToString("\n")).putLong(KEY_AT, System.currentTimeMillis()).apply()
        _state.value = State.Done(lines, summary, axes)
    }

    /** The summary's axes line: those in use, and those the moves gave. No identifiers. */
    private fun axesLine(a: Axes): String {
        val fit = when (val f = a.fit) {
            is ImuAxesFit.Result.Found -> if (f.axes == a.now.inUse) "${f.axes.text}, the same" else "${f.axes.text}, not the same"
            is ImuAxesFit.Result.NotFound -> "none (${f.reason})"
        }
        return "  axes: in use ${a.now.describe()}; from the moves $fit"
    }

    /** "Use these axes for these glasses": stores the axes the moves gave (#195). */
    fun useFoundAxes() {
        val done = _state.value as? State.Done ?: return
        val axes = done.axes?.offer ?: return
        applyAxes(done, axes, UiText(R.string.head_check_axes_stored))
    }

    /** "Go back to the standard axes": removes the axes stored for these glasses (#195). */
    fun standardAxes() {
        val done = _state.value as? State.Done ?: return
        if (done.axes?.canReset != true) return
        applyAxes(done, null, UiText(R.string.head_check_axes_back))
    }

    private fun applyAxes(done: State.Done, axes: ImuAxes?, ok: UiText) {
        val a = done.axes ?: return
        val refused = tracking.setAxes(axes)
        if (refused != null) log("Check head tracking: axes not changed ($refused)")
        else log("Check head tracking: ${axes?.let { "axes ${it.text} stored for these glasses" } ?: "the model's axes are back"}")
        val now = glasses.hostImuAxes ?: a.now
        _state.value = done.copy(axes = a.copy(now = now, note = refused ?: ok))
    }

    private fun close() {
        val mine = run != null
        run = null
        job?.cancel(); job = null
        watchdog?.cancel(); watchdog = null
        still = null; turn = null
        if (mine) glasses.closeImu()
        tracking.heldBy = null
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
        val HELD = UiText(R.string.head_check_running)
    }
}
