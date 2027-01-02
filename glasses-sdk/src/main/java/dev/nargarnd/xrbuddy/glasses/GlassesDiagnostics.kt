package dev.nargarnd.xrbuddy.glasses

import android.os.SystemClock
import dev.nargarnd.xrbuddy.text.us
import java.util.concurrent.atomic.AtomicInteger

/**
 * The checks of VITURE glasses that the Diagnostics screen and the debug diags run: what the firmware
 * tells, the display-mode probe and the raw IMU streams. Results go to [log]. The actions queue on
 * [GlassesController]'s worker ([Host.whenConnected]), and everything else here runs on that thread.
 *
 * @param uptimeMs milliseconds since the boot, without the phone's sleep
 * @param sleep holds the worker, in milliseconds
 */
class GlassesDiagnostics(
    private val host: Host,
    private val log: (String) -> Unit,
    private val uptimeMs: () -> Long = SystemClock::uptimeMillis,
    private val sleep: (Long) -> Unit = Thread::sleep,
) {
    /** What the checks need of [GlassesController]. Called on the worker thread, but for [whenConnected]. */
    interface Host {
        val link: VitureLink
        val state: GlassesState
        val preferredDisplayMode: Int
        /** What the controller itself read, for [logInfo]. */
        val readsInfo: String

        /** Runs [action] on the worker once the glasses are connected. */
        fun whenConnected(action: () -> Unit)
        fun later(delayMs: Long, task: Runnable)
        fun cancel(task: Runnable)

        fun readState()
        fun refreshAll()
        fun scheduleIdleRelease()
        fun awaitModeSettled()
        fun sendDisplayMode(mode: Int): Int
        /** Makes [mode] the preferred one, and tells the session. */
        fun keepDisplayMode(mode: Int)
        fun applyStandardMode(dof: Int)
        /** Logs and shows a command that failed. */
        fun report(what: String, code: Int): Boolean

        /** Closes the IMU stream that is open, if there is one: a check takes its place. */
        fun takeStream()
        /** A check opened a stream of this IMU mode: a teardown must close it. */
        fun streamOpened(mode: Int)
        fun closeStream(): Int
        /** Gives the stream back to the app's head tracking, if a check took it from there. */
        fun resumeHeadTracking()
    }

    /** Result of a display-mode probe: (code, accepted by the firmware). */
    var onProbeResult: ((Int, Boolean) -> Unit)? = null

    /** True while a probed display mode is held; [GlassesController.applyStandardMode] leaves the display mode alone. */
    @Volatile var probing: Boolean = false
        private set

    /** One log line with everything the firmware will tell us. */
    fun logInfo() = host.whenConnected {
        host.readState()
        val s = host.state
        val link = host.link
        val pid = s.device?.productId ?: -1
        val wear = link.getWearStatus()
        val duty = link.getDutyCycle()
        val imu = (Viture.IMU_60HZ..Viture.IMU_1000HZ).joinToString("/") { f ->
            val raw = link.supportsImuFrequency(pid, Viture.IMU_MODE_RAW, f)
            val pose = link.supportsImuFrequency(pid, Viture.IMU_MODE_POSE, f)
            "${Viture.imuHz(f)}:${if (raw) "r" else "-"}${if (pose) "p" else "-"}"
        }
        log(
            "Glasses info: ${s.marketName} pid=0x${pid.toString(16)} fw=${s.firmware} sdk=${s.sdkVersion} type=${Viture.deviceTypeName(s.deviceType)} " +
                "sn=${if (s.snHash.isEmpty()) "n/a" else "read"} nativeMode=${s.nativeMode} display=${Viture.nativeDisplayModeName(s.displayMode)} " +
                "dof=${s.dof} size=${s.displaySize} distance=${s.displayDistance} side=${s.sideMode} brightness=${s.brightness} volume=${s.volume} " +
                "film=${s.film} wear=${if (wear >= 0) wear else Viture.describe(wear)} duty=${describeDuty(duty)} imuSupport[Hz:raw/pose]=$imu " +
                host.readsInfo
        )
    }

    /** Pixel on-time percentage (0..100). Device support unverified on the Beast; result goes to the log. */
    fun setDutyCycle(duty: Int) = host.whenConnected {
        val r = host.link.setDutyCycle(duty.coerceIn(0, 100))
        log("set_duty_cycle($duty): ${Viture.describe(r)}; read back ${describeDuty(host.link.getDutyCycle())}")
        host.report("set_duty_cycle", r)
    }

    private fun describeDuty(v: Int) = if (v >= 0) "$v%" else Viture.describe(v)

    // ---- the display-mode probe ------------------------------------------------

    /**
     * Tries one native display mode and logs whether the firmware took it. An accepted mode
     * re-plugs the display (the session restarts); it is reverted after [holdMs] unless
     * [keepProbedMode] is called. A rejected mode returns immediately with no re-plug.
     */
    fun tryDisplayMode(code: Int, holdMs: Long = 10_000) = host.whenConnected {
        if (host.link.nativeGetMode() != Viture.MODE_NATIVE) { log("probe: glasses not in native mode"); return@whenConnected }
        host.cancel(probeRevert)
        probing = true
        host.awaitModeSettled()
        val before = host.link.nativeGetDisplayMode()
        val rc = host.sendDisplayMode(code)
        // The firmware applies the mode asynchronously (DisplayPort retrain): poll the read-back.
        var back = before
        var waitedMs = 0L
        if (rc == Viture.SUCCESS) {
            while (waitedMs < PROBE_READBACK_MS) {
                sleep(500); waitedMs += 500
                back = host.link.nativeGetDisplayMode()
                if (back == code) break
            }
        }
        val accepted = rc == Viture.SUCCESS && back == code
        log("probe ${Viture.nativeDisplayModeName(code)} (0x${code.toString(16)}): set=${Viture.describe(rc)} readback=${Viture.nativeDisplayModeName(back)} after ${waitedMs} ms, was=${Viture.nativeDisplayModeName(before)} -> ${if (accepted) "ACCEPTED" else "rejected"}")
        onProbeResult?.invoke(code, accepted)
        host.refreshAll()
        val preferred = host.preferredDisplayMode
        if (accepted && code != preferred) {
            log("probe: reverting to ${Viture.nativeDisplayModeName(preferred)} in ${holdMs / 1000}s; 'Keep current' cancels")
            host.later(holdMs, probeRevert)
        } else {
            // A late apply would otherwise leave the glasses in the probed mode: put the preferred one back.
            if (rc == Viture.SUCCESS && back != preferred) host.sendDisplayMode(preferred)
            probing = false
        }
    }

    private val probeRevert = Runnable {
        if (host.state.phase == GlassesPhase.Connected) {
            val preferred = host.preferredDisplayMode
            val r = host.sendDisplayMode(preferred)
            log("probe: reverted to ${Viture.nativeDisplayModeName(preferred)}: ${Viture.describe(r)}")
        }
        probing = false
        host.refreshAll()
        host.scheduleIdleRelease()
    }

    /** Keeps the probed mode for the rest of this process; the persisted setting is not changed. */
    fun keepProbedMode() = host.whenConnected {
        host.cancel(probeRevert)
        if (!probing) { log("probe: nothing to keep"); return@whenConnected }
        val current = host.link.nativeGetDisplayMode()
        probing = false
        log("probe: keeping ${Viture.nativeDisplayModeName(current)} until the app restarts")
        host.keepDisplayMode(current)
    }

    // ---- the IMU streams -------------------------------------------------------

    /** The stream of [imuStreamStart]; null when it is not open. */
    private var streamStats: ImuStats? = null
    private var streamSince = 0L

    /** The newest raw sample of [runImuTest], kept as it came so that no text is built per sample. */
    @Volatile private var lastRaw: FloatArray? = null
    @Volatile private var lastRawTs = 0L
    @Volatile private var lastRawVsync = 0L

    /**
     * Diag: opens the raw stream and leaves it open, so that other commands can run beside it.
     * [imuStreamStop] closes it and logs what arrived. Unlike [imuTest] it does not hold the worker.
     */
    fun imuStreamStart(freq: Int) = host.whenConnected {
        host.takeStream()
        val link = host.link
        val stats = ImuStats(Viture.imuHz(freq))
        link.rawListener = RawImuListener { d, ts, _ -> stats.add(d, ts) }
        val open = link.openRawStream(freq)
        if (open == Viture.SUCCESS) {
            host.streamOpened(Viture.IMU_MODE_RAW)
            streamStats = stats
            streamSince = uptimeMs()
        } else link.rawListener = null
        log("IMU stream @${Viture.imuHz(freq)} Hz on ${link.kind}: open=${Viture.describe(open)}")
    }

    fun imuStreamStop() = host.whenConnected {
        val stats = streamStats ?: run { log("IMU stream: none open"); return@whenConnected }
        val ms = uptimeMs() - streamSince
        val close = host.closeStream()
        log("IMU stream on ${host.link.kind}: close=${Viture.describe(close)} samples=${stats.count} in $ms ms")
        stats.summary().forEach(log)
        host.resumeHeadTracking()
    }

    /** The IMU stream was closed: whoever closed it ended [imuStreamStart]'s run with it. */
    fun streamClosed() { streamStats = null }

    /** Diag: logs the HID link's next [reports] reports byte for byte ([HidLink.tapLeft]). */
    fun hidTap(reports: Int) = host.whenConnected {
        (host.link as? HidLink)?.let { it.tapLeft = reports } ?: log("HID tap: needs the HID link (diag glasses:link:hid)")
    }

    /**
     * Opens an IMU stream for [durationMs], counts samples, closes it, and logs the result.
     * Blocks the worker for the duration; other glasses commands queue behind it.
     */
    fun imuTest(mode: Int, freq: Int = Viture.IMU_60HZ, durationMs: Long = 5_000) =
        host.whenConnected { runImuTest(mode, freq, durationMs.coerceIn(0, 600_000)) }

    private fun runImuTest(mode: Int, freq: Int, durationMs: Long) {
        val link = host.link
        val pose = mode == Viture.IMU_MODE_POSE
        val label = "IMU ${if (pose) "pose" else "raw"} @${Viture.imuHz(freq)} Hz (nativeMode=${link.nativeGetMode()})"
        host.takeStream()
        val pid = host.state.device?.productId ?: -1
        val supported = link.supportsImuFrequency(pid, mode, freq)
        val count = AtomicInteger(0)
        var first = ""
        var last = ""
        // The raw stream's figures: one listener thread adds, and they are read after the close.
        val stats = ImuStats(Viture.imuHz(freq))
        fun fmt(d: FloatArray) = d.joinToString(" ") { "%.2f".us(it) }
        if (pose) link.poseListener = { d, ts ->
            val n = count.incrementAndGet()
            val line = "[${fmt(d)}] ts=$ts"
            if (n == 1) first = line
            last = line
        } else link.rawListener = RawImuListener { d, ts, vs ->
            val n = count.incrementAndGet()
            stats.add(d, ts)
            if (n == 1) first = "[${fmt(d)}] ts=$ts vsync=$vs"
            lastRaw = d; lastRawTs = ts; lastRawVsync = vs
        }
        val open = if (pose) link.openPoseStream(freq) else link.openRawStream(freq)
        host.streamOpened(mode)
        if (open == Viture.SUCCESS) sleep(durationMs)
        val close = host.closeStream()
        if (!pose) lastRaw?.let { last = "[${fmt(it)}] ts=$lastRawTs vsync=$lastRawVsync" }
        log("$label on ${link.kind}: supported=$supported open=${Viture.describe(open)} close=${Viture.describe(close)} samples=${count.get()} in ${durationMs} ms")
        if (count.get() > 0) { log("  first $first"); log("  last  $last") }
        if (!pose) stats.summary().forEach(log)
        host.resumeHeadTracking()
    }

    /**
     * The official demo streams host pose only in bypass mode. This drops to bypass, runs a raw and
     * a pose test, then restores the standard mode. Leaving native mode may re-plug the display.
     */
    fun imuTestInBypass(freq: Int = Viture.IMU_60HZ, durationMs: Long = 5_000) = host.whenConnected {
        val r = host.link.nativeSetMode(Viture.MODE_BYPASS)
        log("bypass test: native_set_mode(bypass): ${Viture.describe(r)}")
        if (r == Viture.SUCCESS) {
            sleep(2_000)
            runImuTest(Viture.IMU_MODE_RAW, freq, durationMs)
            runImuTest(Viture.IMU_MODE_POSE, freq, durationMs)
        }
        log("bypass test: restoring standard mode")
        host.applyStandardMode(Viture.DOF_3)
    }

    private companion object {
        const val PROBE_READBACK_MS = 4_000L
    }
}
