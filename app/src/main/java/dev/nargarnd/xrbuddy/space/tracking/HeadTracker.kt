package dev.nargarnd.xrbuddy.space.tracking

import dev.nargarnd.xrbuddy.glasses.ImuSink
import java.util.concurrent.locks.StampedLock

/**
 * Where the head points, from the glasses' raw IMU ([dev.nargarnd.xrbuddy.glasses.XrGlasses.openImu]
 * hands it the samples): the gyroscope's bias is taken off ([GyroBias]), the samples are fused into
 * an orientation ([ImuFilter]), and a renderer asks for the pose a frame will be shown at
 * ([predictedPose]).
 *
 * The samples come on the glasses link's thread, 500 a second, and the renderer reads on its own:
 * the pose is handed over under a [StampedLock] read optimistically, so neither waits for the other
 * and nothing is allocated for a sample or a read.
 *
 * "Straight ahead" is where the head pointed at the last [recenter] (only its heading is taken,
 * so the horizon stays level). It is set by itself at the start.
 *
 * What the stream does wrong is expected here: a sample stamped a little earlier than the one
 * before is dropped; the time between two samples is the real one, so a lost sample costs nothing;
 * after a longer silence (a canvas switch loses about 0.4 s) the pose holds and the next sample
 * goes in with a short step, so that the accelerometer brings the tilt back. A timestamp more than
 * [RESTART_NS] earlier is the glasses' clock starting again (they power off when unplugged, and the
 * stream comes back by itself after the re-plug): the stream is taken up as a new one, with the
 * orientation kept.
 */
class HeadTracker(
    private val filter: ImuFilter = FusionAhrs(),
    val bias: GyroBias = GyroBias(),
    private val clock: SampleClock = SampleClock(),
) : ImuSink {
    // Handed to readers under [lock].
    private val lock = StampedLock()
    private val pose = floatArrayOf(1f, 0f, 0f, 0f)
    private var rateX = 0f
    private var rateY = 0f
    private var rateZ = 0f
    private var poseNs = 0L
    private var hasPose = false

    // The link's thread only.
    private var lastTNs = 0L
    private var firstTNs = 0L
    private var settled = false
    private val reference = floatArrayOf(1f, 0f, 0f, 0f)
    private val corrected = FloatArray(3)
    private val scratch = FloatArray(4)

    @Volatile private var recenterAsked = true

    /** Freezes the pose (to read lying down); the tracking goes on underneath. */
    @Volatile var paused = false

    /** A manual bias capture in progress; null otherwise. Set one to start it. */
    @Volatile var capture: BiasCapture? = null

    /** The first second's check (#101), fed with the samples until it has a verdict. */
    val startCheck = StartCheck()

    /** Called on the link's thread when [capture] is complete and its bias is in use. */
    @Volatile var onCaptured: ((BiasCapture) -> Unit)? = null

    @Volatile var samples = 0L
        private set
    /** Samples dropped because their timestamp was not later than the one before. */
    @Volatile var outOfOrder = 0L
        private set
    /** Silences of more than [GAP_S] between two samples. */
    @Volatile var gaps = 0L
        private set
    /** Times the glasses' clock started again (a re-plug). */
    @Volatile var restarts = 0L
        private set
    @Volatile var tempC = Float.NaN
        private set

    /** The delay of the last sample beyond the fastest of the last seconds, in nanoseconds. */
    val lastLateNs: Long get() = clock.lastLateNs

    /** Phone time minus glasses time, in nanoseconds. */
    val clockOffsetNs: Long get() = clock.offsetNs

    /** Takes where the head points now as straight ahead. */
    fun recenter() { recenterAsked = true }

    override fun onSample(
        tNs: Long, gx: Float, gy: Float, gz: Float, ax: Float, ay: Float, az: Float,
        tempC: Float, vsyncNs: Long, arrivedNs: Long,
    ) {
        var first = samples == 0L
        if (!first && tNs <= lastTNs) {
            if (lastTNs - tNs < RESTART_NS) { outOfOrder++; return }
            // The glasses' clock started again: a new stream, on a new time base.
            restarts++
            clock.reset()
            first = true
        }
        val elapsed = if (first) 0f else (tNs - lastTNs) / 1e9f
        if (elapsed > GAP_S) gaps++
        // The real time since the last sample, within what one step can stand for.
        val dt = if (first) 0f else elapsed.coerceIn(MIN_DT_S, MAX_DT_S)
        if (first) { firstTNs = tNs; settled = false }
        lastTNs = tNs
        samples++
        this.tempC = tempC
        clock.add(tNs, arrivedNs)
        startCheck.add(tNs, ax, ay, az, arrivedNs)

        capture?.let { c ->
            if (c.add(dt, gx, gy, gz, ax, ay, az)) {
                // The new bias, and an estimate that the old one is not baked into.
                bias.set(c.bias[0], c.bias[1], c.bias[2])
                filter.reset()
                settled = false
                firstTNs = tNs
                recenterAsked = true
                capture = null
                onCaptured?.invoke(c)
            }
        }

        bias.correct(dt, gx, gy, gz, corrected)
        filter.update(dt, corrected[0], corrected[1], corrected[2], ax, ay, az)

        // Straight ahead is taken at the first sample, and once more when the tilt has been found:
        // the first one is read from an estimate that does not know yet which way is up.
        if (!settled && tNs - firstTNs >= SETTLE_NS) { settled = true; recenterAsked = true }
        if (recenterAsked) { recenterAsked = false; Quat.heading(filter.q, reference) }
        if (paused) return

        Quat.conj(reference, scratch)
        Quat.mul(scratch, filter.q, scratch)
        val stamp = lock.writeLock()
        try {
            pose[0] = scratch[0]; pose[1] = scratch[1]; pose[2] = scratch[2]; pose[3] = scratch[3]
            rateX = corrected[0]; rateY = corrected[1]; rateZ = corrected[2]
            poseNs = clock.toPhone(tNs)
            hasPose = true
        } finally {
            lock.unlockWrite(stamp)
        }
    }

    /**
     * Writes into [out] (`[w, x, y, z]`, see [Quat]) the pose expected at [atNs], a time on the
     * phone's clock (`SystemClock.elapsedRealtimeNanos`, as the samples' arrival): the newest pose
     * carried on by the head's rate for the time between. Not further than [MAX_PREDICT_NS], and
     * not at all when the newest sample is older than [GAP_S]: then the pose holds. [step] is a
     * scratch array of 4. False before the first sample.
     */
    fun predictedPose(atNs: Long, out: FloatArray, step: FloatArray): Boolean {
        var x: Float; var y: Float; var z: Float; var at: Long; var has: Boolean
        var stamp = lock.tryOptimisticRead()
        out[0] = pose[0]; out[1] = pose[1]; out[2] = pose[2]; out[3] = pose[3]
        x = rateX; y = rateY; z = rateZ; at = poseNs; has = hasPose
        if (!lock.validate(stamp)) {
            stamp = lock.readLock()
            try {
                out[0] = pose[0]; out[1] = pose[1]; out[2] = pose[2]; out[3] = pose[3]
                x = rateX; y = rateY; z = rateZ; at = poseNs; has = hasPose
            } finally {
                lock.unlockRead(stamp)
            }
        }
        if (!has) { Quat.identity(out); return false }
        val ahead = atNs - at
        if (ahead <= 0 || ahead > GAP_NS || paused) return true
        val t = minOf(ahead, MAX_PREDICT_NS) / 1e9f
        Quat.fromRotationVector(x * t, y * t, z * t, step)
        Quat.mul(out, step, out)
        Quat.normalize(out)
        return true
    }

    /** How old the newest pose is at [nowNs] (the phone's clock, as [predictedPose]), in nanoseconds; -1 before the first sample. */
    fun poseAgeNs(nowNs: Long): Long {
        var stamp = lock.tryOptimisticRead()
        var at = poseNs
        var has = hasPose
        if (!lock.validate(stamp)) {
            stamp = lock.readLock()
            try { at = poseNs; has = hasPose } finally { lock.unlockRead(stamp) }
        }
        return if (has) nowNs - at else -1
    }

    /** The newest pose as it is, with no prediction; false before the first sample. */
    fun pose(out: FloatArray, step: FloatArray): Boolean = predictedPose(0L, out, step)

    companion object {
        /** One step of the filter stands for at least this long, and at most [MAX_DT_S]. */
        const val MIN_DT_S = 0.0005f
        const val MAX_DT_S = 0.020f
        /** A silence longer than this is a gap: the pose holds across it. */
        const val GAP_S = 0.1f
        private const val GAP_NS = 100_000_000L
        /** The furthest a pose is carried ahead of its sample. */
        const val MAX_PREDICT_NS = 50_000_000L
        /** A timestamp this much earlier than the one before is the glasses' clock starting again. */
        const val RESTART_NS = 1_000_000_000L
        /** After this long the strong pull of the filter's start has found the tilt. */
        private const val SETTLE_NS = 500_000_000L
    }
}
