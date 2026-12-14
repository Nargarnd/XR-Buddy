package dev.nargarnd.xrbuddy.space.tracking

import android.os.SystemClock
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.max

/**
 * Diag checks of the head tracker (debug builds), each on its own thread:
 * `space:pose[:<seconds>]`, `space:drift`, `space:calib`, `space:latency`. Each starts the tracker
 * if it is not running, and stops it again if it started it.
 */
object HeadTrackingDiag {
    private fun run(name: String, tracking: HeadTracking, log: (String) -> Unit, body: (HeadTracker) -> Unit) {
        thread(name = "diag-space-$name", isDaemon = true) {
            val mine = tracking.tracker == null
            if (!tracking.start()) { log("space:$name: head tracking is not available (${tracking.unavailable})"); return@thread }
            try {
                val t = tracking.tracker
                // The stream opens on the glasses' worker: wait for the first samples.
                val deadline = SystemClock.uptimeMillis() + 5_000
                while (t != null && t.samples == 0L && SystemClock.uptimeMillis() < deadline) Thread.sleep(50)
                if (t == null || t.samples == 0L) log("space:$name: no samples arrived") else body(t)
            } finally {
                if (mine) tracking.stop()
            }
        }
    }

    private fun angles(t: HeadTracker, q: FloatArray, step: FloatArray, out: FloatArray) {
        t.pose(q, step)
        Quat.yawPitchRollDeg(q, out)
    }

    /** Logs yaw, pitch and roll twice a second: turn left, look up and tilt toward the left shoulder are positive. */
    fun pose(tracking: HeadTracking, seconds: Int, log: (String) -> Unit) = run("pose", tracking, log) { t ->
        val q = FloatArray(4); val step = FloatArray(4); val a = FloatArray(3)
        repeat(seconds.coerceIn(1, 600) * 2) {
            angles(t, q, step, a)
            log("space:pose yaw %.1f pitch %.1f roll %.1f (%d samples)".format(a[0], a[1], a[2], t.samples))
            Thread.sleep(500)
        }
    }

    /** With the glasses lying still: how far the heading moves in 60 s, after 30 s of rest. */
    fun drift(tracking: HeadTracking, log: (String) -> Unit) = run("drift", tracking, log) { t ->
        val q = FloatArray(4); val step = FloatArray(4); val a = FloatArray(3)
        log("space:drift: 30 s of rest, then 60 s measured; leave the glasses still")
        Thread.sleep(30_000)
        angles(t, q, step, a)
        val yaw0 = a[0]; val pitch0 = a[1]; val roll0 = a[2]
        val learningAtStart = t.bias.learning
        Thread.sleep(60_000)
        angles(t, q, step, a)
        var d = a[0] - yaw0
        if (d > 180) d -= 360 else if (d < -180) d += 360
        // The smoke of a head that was moved: the tilt changed too.
        val moved = abs(a[1] - pitch0) > 2f || abs(a[2] - roll0) > 2f
        log("space:drift: yaw %.2f degrees in 60 s%s; bias %.4f %.4f %.4f rad/s, learning %s -> %s, %.1f C".format(
            d, if (moved) " (the tilt changed too: the glasses were moved)" else "",
            t.bias.value[0], t.bias.value[1], t.bias.value[2], learningAtStart, t.bias.learning, t.tempC))
    }

    /** The manual bias capture: the glasses must lie still for 5 s. */
    fun calib(tracking: HeadTracking, log: (String) -> Unit) = run("calib", tracking, log) { t ->
        val c = BiasCapture()
        t.capture = c
        log("space:calib: measuring for 5 s; leave the glasses still")
        val deadline = SystemClock.uptimeMillis() + 30_000
        while (!c.done && SystemClock.uptimeMillis() < deadline) Thread.sleep(100)
        if (c.done) log("space:calib: bias %.4f %.4f %.4f rad/s from %d samples, %d restart(s)".format(c.bias[0], c.bias[1], c.bias[2], c.samples, c.restarts))
        else { t.capture = null; log("space:calib: not finished in 30 s (%d restart(s): the glasses were moving)".format(c.restarts)) }
    }

    /** How old a pose is when a renderer would read it, and how evenly the samples arrive: 5 s, read 120 times a second. */
    fun latency(tracking: HeadTracking, log: (String) -> Unit) = run("latency", tracking, log) { t ->
        var n = 0; var ageSum = 0.0; var ageMax = 0L; var lateSum = 0.0; var lateMax = 0L
        val before = t.samples
        val end = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < end) {
            val age = t.poseAgeNs(SystemClock.elapsedRealtimeNanos())
            val late = t.lastLateNs
            if (age >= 0) { n++; ageSum += age; ageMax = max(ageMax, age); lateSum += late; lateMax = max(lateMax, late) }
            Thread.sleep(8)
        }
        if (n == 0) { log("space:latency: no pose"); return@run }
        log("space:latency: %d samples in 5 s; newest pose is %.2f ms old on average, %.2f at most; a sample arrives %.2f ms later than the fastest on average, %.2f at most; clock offset %d ms; %d out of order, %d gap(s)".format(
            t.samples - before, ageSum / n / 1e6, ageMax / 1e6, lateSum / n / 1e6, lateMax / 1e6, t.clockOffsetNs / 1_000_000, t.outOfOrder, t.gaps))
    }
}
