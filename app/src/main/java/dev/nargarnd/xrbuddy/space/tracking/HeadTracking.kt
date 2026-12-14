package dev.nargarnd.xrbuddy.space.tracking

import dev.nargarnd.xrbuddy.glasses.GlassesController
import dev.nargarnd.xrbuddy.glasses.XrGlasses
import kotlin.math.abs

/**
 * The head tracker on the glasses in use: starts it on their raw IMU
 * ([XrGlasses.openImu], which turns their own head tracking off meanwhile), gives it the stored
 * bias of these glasses, and stores what it learned when it stops.
 */
class HeadTracking(
    private val glasses: XrGlasses,
    private val store: SpaceCalibrationStore,
    private val log: (String) -> Unit,
) {
    /** The running tracker; null while stopped. */
    @Volatile var tracker: HeadTracker? = null
        private set

    /** Diag `space:filter:gyro`: the next start integrates the gyroscope alone, to show what fusion is for. */
    @Volatile var gyroOnly = false

    private var key = ""
    private var stored: SpaceCalibrationStore.Bias? = null

    /** Why the head can't be tracked now, for a greyed-out control; null when it can. */
    val unavailable: String? get() = glasses.hostImuUnavailable

    @Synchronized fun start(): Boolean {
        if (tracker != null) return true
        val t = HeadTracker(if (gyroOnly) GyroOnly() else FusionAhrs())
        // The glasses' own id where the link gives one, else their model: one bias for each pair.
        key = glasses.state.value.let { s -> s.snHash.ifEmpty { s.marketName.ifEmpty { "glasses" } } }
        stored = store.load(key)
        stored?.let { t.bias.set(it.x, it.y, it.z) }
        t.onCaptured = { c ->
            save(t, manual = true)
            log("Head tracking: bias measured by hand: ${fmt(c.bias)} rad/s from ${c.samples} samples, ${c.restarts} restart(s)")
        }
        val opened = glasses.openImu(GlassesController.HOST_IMU_MAX_HZ, t) { reason ->
            log("Head tracking: stopped ($reason)")
            synchronized(this) { if (tracker === t) tracker = null }
        }
        if (!opened) { log("Head tracking: not started (${glasses.hostImuUnavailable})"); return false }
        tracker = t
        log("Head tracking: on" + (stored?.let { " (stored bias ${fmt(floatArrayOf(it.x, it.y, it.z))} rad/s${if (it.manual) ", measured by hand" else ""})" } ?: " (no stored bias)"))
        return true
    }

    @Synchronized fun stop() {
        val t = tracker ?: return
        tracker = null
        glasses.closeImu()
        // What the background estimate learned is worth keeping once it has had the still time to
        // settle (its low-pass takes about 8 s to close most of the distance).
        if (t.bias.learnedS >= LEARNED_ENOUGH_S) save(t, manual = false)
        log("Head tracking: off (${t.samples} samples, ${t.outOfOrder} out of order, ${t.gaps} gap(s); bias ${fmt(t.bias.value)} rad/s)")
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

    /** Diag: drops the stored bias of the glasses in use, so that the next start learns it from nothing. */
    @Synchronized fun forget() {
        val k = glasses.state.value.let { s -> s.snHash.ifEmpty { s.marketName.ifEmpty { "glasses" } } }
        store.forget(k)
        stored = null
        log("Head tracking: stored bias forgotten")
    }

    private fun save(t: HeadTracker, manual: Boolean) {
        val b = SpaceCalibrationStore.Bias(t.bias.value[0], t.bias.value[1], t.bias.value[2], t.tempC, System.currentTimeMillis(), manual || stored?.manual == true)
        store.save(key, b)
        stored = b
    }

    private fun fmt(v: FloatArray) = "%.4f %.4f %.4f".format(v[0], v[1], v[2])

    private companion object {
        const val LEARNED_ENOUGH_S = 20f
    }
}
