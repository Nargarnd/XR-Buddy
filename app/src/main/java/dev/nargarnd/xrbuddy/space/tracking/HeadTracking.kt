package dev.nargarnd.xrbuddy.space.tracking

import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.glasses.GlassesController
import dev.nargarnd.xrbuddy.glasses.XrGlasses
import dev.nargarnd.xrbuddy.space.GlassesKey
import dev.nargarnd.xrbuddy.text.UiText
import dev.nargarnd.xrbuddy.text.us
import kotlin.math.abs

/**
 * The head tracker on the glasses in use: starts it on their raw IMU
 * ([XrGlasses.openImu], which turns their own head tracking off meanwhile), gives it the stored
 * bias of these glasses, and stores what it learned when it stops.
 *
 * The background estimate takes any turn slower than 3 °/s that lasts 5 s for bias: a car on a
 * long curve teaches it a wrong one. That costs the run it happens in, but it is not stored to
 * spoil the next ones: a learned bias is stored only near the stored one ([AGREE]), or, with
 * none stored, after a minute of learning in all, longer than such a curve lasts.
 */
class HeadTracking(
    private val glasses: XrGlasses,
    private val store: SpaceCalibrationStore,
    private val log: (String) -> Unit,
) {
    /** The running tracker; null while stopped. */
    @Volatile var tracker: HeadTracker? = null
        private set

    /**
     * Called (on the glasses' worker thread) when the tracker stopped by itself: the stream could
     * not start or ended, and every user is dropped. Not called after [stop].
     */
    @Volatile var onStopped: ((reason: UiText) -> Unit)? = null

    /** Diag `space:filter:gyro`: the next start integrates the gyroscope alone, to show what fusion is for. */
    @Volatile var gyroOnly = false

    /** Why the last tracker stopped by itself; null while one runs, and after [stop]. */
    @Volatile private var stoppedWhy: UiText? = null

    private var key = ""
    private var stored: SpaceCalibrationStore.Bias? = null

    /**
     * Set while something else holds the motion sensor's stream (the head tracking check, #118):
     * the tracker does not start meanwhile, and this is the reason it gives. The stream has one
     * user at a time; a second request would take it from the first without a word.
     */
    @Volatile var heldBy: UiText? = null

    /** Why the head can't be tracked now, for a greyed-out control; null when it can. */
    val unavailable: UiText? get() = heldBy ?: glasses.hostImuUnavailable

    /** Users of [acquire]: the tracker runs while there is one. */
    private var users = 0

    /** Counts the trackers started: a [Lease] lets go only of the one it was given. */
    private var generation = 0

    /**
     * One holder's use of the tracker, from [lease]. [release] can be called any number of times,
     * and does nothing once the tracker it was given stopped (by itself: the stop dropped every user
     * already), so a holder that outlives its tracker can't take a later one's user.
     */
    inner class Lease internal constructor(private val gen: Int) {
        private var released = false

        /** The tracker this lease was given still runs. */
        val alive: Boolean get() = synchronized(this@HeadTracking) { !released && gen == generation && tracker != null }

        fun release(): Unit = synchronized(this@HeadTracking) {
            if (released) return@synchronized
            released = true
            if (gen == generation && tracker != null) this@HeadTracking.release()
        }
    }

    /** [acquire] for a holder that may outlive the tracker (a screen): null when it can't run. */
    @Synchronized fun lease(): Lease? = if (acquire()) Lease(generation) else null

    /** Starts the tracker if it is not running, and counts a user. False when it can't run (no user counted). */
    @Synchronized fun acquire(): Boolean {
        if (!start()) return false
        users++
        return true
    }

    /** One user less; the tracker stops with the last. */
    @Synchronized fun release() {
        if (users > 0 && --users == 0) stop()
    }

    @Synchronized fun start(): Boolean {
        if (tracker != null) return true
        heldBy?.let { log("Head tracking: not started ($it)"); return false }
        generation++
        stoppedWhy = null
        val t = HeadTracker(if (gyroOnly) GyroOnly() else FusionAhrs())
        t.startCheck.fault = checkFault
        // The glasses' own id where the link gives one, else their model: one bias for each pair.
        key = glasses.state.value.let { s -> GlassesKey.of(s.snHash, s.marketName) }
        // A bias kept under the model's name, from before the serial was read: it is this pair's now (#103).
        glasses.state.value.takeIf { it.snHash.isNotEmpty() }?.let { s ->
            if (store.adopt(GlassesKey.legacy(s.marketName), key)) log("Head tracking: the bias kept under \"${s.marketName}\" now belongs to these glasses (by their serial)")
        }
        stored = store.load(key)
        stored?.let { t.bias.set(it.x, it.y, it.z) }
        t.onCaptured = { c ->
            save(t, manual = true)
            log("Head tracking: bias measured by hand: ${fmt(c.bias)} rad/s from ${c.samples} samples, ${c.restarts} restart(s)")
        }
        val opened = glasses.openImu(GlassesController.HOST_IMU_MAX_HZ, t) { reason ->
            log("Head tracking: stopped ($reason)")
            val mine = synchronized(this) {
                (tracker === t).also { if (it) { stoppedWhy = reason; tracker = null; users = 0; keepLearned(t) } }
            }
            if (mine) runCatching { onStopped?.invoke(reason) }
        }
        if (!opened) { log("Head tracking: not started (${glasses.hostImuUnavailable})"); return false }
        tracker = t
        log("Head tracking: on" + (stored?.let { " (stored bias ${fmt(floatArrayOf(it.x, it.y, it.z))} rad/s${if (it.manual) ", measured by hand" else ""})" } ?: " (no stored bias)"))
        return true
    }

    /** Diag `space:check`: a fault the next tracker's start check sees (#101). Debug builds only. */
    @Volatile var checkFault: StartCheck.Fault? = null

    /** The running tracker's start check from the next sample, with [checkFault] (#101). */
    fun restartCheck() { tracker?.startCheck?.restart(checkFault) }

    /** The running tracker's start check (#101). Without one: Stopped if it ended by itself, else Pending. */
    fun startVerdict(): StartCheck.Verdict =
        tracker?.startCheck?.verdict() ?: stoppedWhy?.let { StartCheck.Verdict.Stopped(it) } ?: StartCheck.Verdict.Pending

    /** The last start check's result and figures, for the device report. */
    @Volatile var lastCheck: String = "not run yet"

    @Synchronized fun stop() {
        stoppedWhy = null
        val t = tracker ?: return
        tracker = null
        users = 0
        glasses.closeImu()
        keepLearned(t)
        log("Head tracking: off (${t.samples} samples, ${t.outOfOrder} out of order, ${t.gaps} gap(s), ${t.restarts} clock restart(s); bias ${fmt(t.bias.value)} rad/s)")
    }

    /** Stores what the background estimate learned, when it can be trusted (see the class). */
    private fun keepLearned(t: HeadTracker) {
        val learned = t.bias.learnedS
        if (learned < LEARNED_ENOUGH_S) return
        val v = t.bias.value
        val s = stored
        val agrees = s != null && abs(v[0] - s.x) <= AGREE && abs(v[1] - s.y) <= AGREE && abs(v[2] - s.z) <= AGREE
        if (agrees || (s == null && learned >= FIRST_LEARNED_S)) save(t, manual = false)
        else log("Head tracking: learned bias ${fmt(v)} rad/s not stored (${if (s == null) "%.0f s of learning, a first one needs %.0f".us(learned, FIRST_LEARNED_S) else "too far from the stored one"})")
    }

    /**
     * True when a manual calibration would help: the bias is too large for the background estimate
     * to start, or the sensor is more than 10 °C from where the stored bias was measured.
     */
    fun calibrationSuggested(): Boolean {
        val t = tracker ?: return false
        if (t.bias.needsManual) return true
        val was = stored?.tempC ?: return false
        return !t.tempC.isNaN() && !was.isNaN() && abs(t.tempC - was) > 10f
    }

    /** The bias stored for the glasses in use (Settings shows when it was measured), or null. */
    fun storedBias(): SpaceCalibrationStore.Bias? = store.load(glassesKey())

    /**
     * Starts a manual calibration (the calibration screen, mockup 4B) on the running tracker (the
     * caller holds a [lease]); the glasses must lie still until the capture is [BiasCapture.done],
     * and it stores itself then. Null when no tracker runs. End it with [endCalibration].
     */
    fun startCalibration(): BiasCapture? = tracker?.let { t -> BiasCapture().also { t.capture = it } }

    /** Ends what [startCalibration] began, finished or not. */
    fun endCalibration(c: BiasCapture) {
        tracker?.let { t -> if (t.capture === c) t.capture = null }
    }

    /** The samples the running tracker has had (0 while it does not run): the calibration screen measures the rate from it. */
    fun samplesNow(): Long = tracker?.samples ?: 0L

    private fun glassesKey(): String = glasses.state.value.let { s -> GlassesKey.of(s.snHash, s.marketName) }

    /** Diag: drops the stored bias of the glasses in use, so that the next start learns it from nothing. */
    @Synchronized fun forget() {
        val k = glasses.state.value.let { s -> GlassesKey.of(s.snHash, s.marketName) }
        store.forget(k)
        stored = null
        log("Head tracking: stored bias forgotten")
    }

    /**
     * Stores [axes] for the glasses in use ([XrGlasses.setHostImuAxes], #195); null goes back to the
     * model's. The stored bias is in the old axes: when the axes change it goes, and the next start
     * learns it again. Not while the tracker runs: its stream keeps the old axes, and what it learned
     * would be stored in them. Null when done, else why not.
     */
    @Synchronized fun setAxes(axes: dev.nargarnd.xrbuddy.glasses.ImuAxes?): UiText? {
        if (tracker != null) return UiText(R.string.space_uses_sensor)
        heldBy?.let { return it }
        val before = glasses.hostImuAxes ?: return glasses.hostImuUnavailable ?: XrGlasses.NO_HOST_IMU
        glasses.setHostImuAxes(axes)?.let { return it }
        val after = glasses.hostImuAxes ?: return null
        if (after.inUse != before.inUse && store.load(glassesKey()) != null) {
            store.forget(glassesKey())
            stored = null
            log("Head tracking: stored bias forgotten (it was measured with the axes before)")
        }
        return null
    }

    /** [manual]: the value comes from a capture by hand. A learned value replaces a captured one only where they agree. */
    @Synchronized private fun save(t: HeadTracker, manual: Boolean) {
        val b = SpaceCalibrationStore.Bias(t.bias.value[0], t.bias.value[1], t.bias.value[2], t.tempC, System.currentTimeMillis(), manual)
        store.save(key, b)
        stored = b
    }

    private fun fmt(v: FloatArray) = "%.4f %.4f %.4f".us(v[0], v[1], v[2])

    private companion object {
        /** Seconds of learning in all before a learned bias is worth storing; [FIRST_LEARNED_S] with none stored. */
        const val LEARNED_ENOUGH_S = 20f
        const val FIRST_LEARNED_S = 60f
        /** rad/s on each axis (0.5 °/s): how near a learned bias must be to the stored one to replace it. */
        const val AGREE = 0.0087f
    }
}
