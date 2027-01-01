package dev.nargarnd.xrbuddy.session

import android.os.SystemClock
import dev.nargarnd.xrbuddy.glasses.GlassesController
import dev.nargarnd.xrbuddy.glasses.ImuStats
import dev.nargarnd.xrbuddy.glasses.Viture
import dev.nargarnd.xrbuddy.glasses.XrGlasses
import kotlin.concurrent.thread

/**
 * Diag `hostimu`: the app's head tracking stream through [XrGlasses.openImu], as a later consumer
 * gets it (the app's frame, m/s², the glasses' own head tracking off), with the run's figures.
 * The link's own stream, as the glasses send it, is `imu_raw`.
 */
class HostImuDiag(private val glasses: XrGlasses, private val log: (String) -> Unit) {
    @Volatile private var stats: ImuStats? = null
    val running get() = stats != null
    private var since = 0L
    /** The link's thread only: one sample in [ImuStats]' layout (gyro, accel, magnetometer unused, temperature). */
    private val sample = FloatArray(10)

    @Synchronized fun start(): Boolean {
        if (stats != null) { log("Host IMU diag: already running"); return true }
        val run = ImuStats(GlassesController.HOST_IMU_MAX_HZ)
        val opened = glasses.openImu(
            GlassesController.HOST_IMU_MAX_HZ,
            { tNs, gx, gy, gz, ax, ay, az, tempC, _, _ ->
                sample[0] = gx; sample[1] = gy; sample[2] = gz
                sample[3] = ax; sample[4] = ay; sample[5] = az
                sample[9] = tempC
                run.add(sample, tNs)
            },
            onStopped = { reason -> log("Host IMU: stopped by the glasses layer ($reason)"); synchronized(this) { if (stats === run) stats = null } },
        )
        if (!opened) { log("Host IMU: not started (${glasses.hostImuUnavailable})"); return false }
        stats = run
        since = SystemClock.uptimeMillis()
        return true
    }

    @Synchronized fun stop() {
        val run = stats ?: run { log("Host IMU diag: not running"); return }
        stats = null
        val ms = SystemClock.uptimeMillis() - since
        val dof = glasses.state.value.dof
        glasses.closeImu()
        Thread.sleep(150) // the close runs on the glasses' worker: the last samples are in by then
        // The smoke test matches "Host IMU: <n> samples".
        log("Host IMU: ${run.count} samples in $ms ms; the glasses' head tracking during the run: ${dofName(dof)}; the accelerometer is in m/s² here")
        run.summary().forEach(log)
    }

    /** Runs for [seconds], then logs the figures. */
    fun run(seconds: Long) {
        thread(name = "diag-hostimu", isDaemon = true) {
            if (!start()) return@thread
            Thread.sleep(seconds.coerceIn(1, 600) * 1_000)
            stop()
        }
    }

    private fun dofName(dof: Int) = when (dof) {
        Viture.DOF_3 -> "Anchor"; Viture.DOF_SMOOTH_FOLLOW -> "Follow"; Viture.DOF_OFF -> "Off"; else -> "unknown"
    }
}
