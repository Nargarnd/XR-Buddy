package dev.nargarnd.xrbuddy.space.render

import android.os.SystemClock
import dev.nargarnd.xrbuddy.shell.IShellService
import dev.nargarnd.xrbuddy.text.us

/**
 * Diag `space:mtp`: from the arrival of the IMU sample a frame's pose came from to that frame on the
 * glasses display, as SurfaceFlinger reports it (`dumpsys SurfaceFlinger --latency`). The glasses'
 * own panel delay comes on top and is not seen here. The pose is predicted [SpacePerf.leadNs] ahead,
 * which hides that much of it from the head's point of view.
 */
object MotionToPhoton {
    /**
     * The view's layer: the SurfaceView of the overlay host ("XR Buddy XR Space") or of the activity
     * host. Android 17 lists it inside `RequestedLayerState{…}`, with a window id in front.
     */
    fun layerName(list: String): String? = LAYER.findAll(list).map { it.value }
        .firstOrNull { it.contains("[XR Buddy XR Space]") || it.contains("XrSpaceActivity]") }

    private val LAYER = Regex("""(?:[0-9a-f]+ )?SurfaceView\[[^\]\n]*]@?\d*\(BLAST\)#\d+""")

    /** The frames of `--latency`: (desired present, actual present, frame ready), skipping the first line (the period) and frames still pending. */
    fun parse(out: String): List<LongArray> = out.lines().drop(1).mapNotNull { l ->
        val v = l.trim().split(Regex("\\s+")).mapNotNull { it.toLongOrNull() }
        if (v.size == 3 && v.none { it == 0L || it == Long.MAX_VALUE }) v.toLongArray() else null
    }

    /**
     * For each presented frame: its present time minus the sample time of the last app frame whose
     * drawing ended before the frame was ready. [poses] are (sample, drawn) pairs in the same clock
     * as [frames], oldest first. Frames ready more than [maxGapNs] after that drawing are not ours.
     */
    fun match(frames: List<LongArray>, poses: List<Pair<Long, Long>>, maxGapNs: Long = 50_000_000L): List<Long> {
        if (poses.isEmpty()) return emptyList()
        return frames.mapNotNull { f ->
            val ready = f[2]
            val p = poses.lastOrNull { it.second <= ready } ?: return@mapNotNull null
            if (ready - p.second > maxGapNs) null else f[1] - p.first
        }
    }

    /** Runs the check through the shell (SurfaceFlinger's dump needs it). Blocking: off the main thread. */
    fun run(shell: IShellService, perf: SpacePerf): String {
        val name = layerName(shell.exec("dumpsys SurfaceFlinger --list")) ?: return "no XR Space layer (is the space open?)"
        val out = shell.exec("dumpsys SurfaceFlinger --latency ${quote(name)}")
        // SurfaceFlinger's times are CLOCK_MONOTONIC (System.nanoTime); the poses' are elapsedRealtime.
        val boot = SystemClock.elapsedRealtimeNanos() - System.nanoTime()
        val poses = perf.poses().map { (s, d) -> (s - boot) to (d - boot) }
        val mtp = match(parse(out), poses).sorted()
        if (mtp.isEmpty()) return "no frames matched (layer $name)"
        fun ms(p: Double) = "%.1f".us(mtp[((mtp.size - 1) * p).toInt()] / 1e6)
        return "sample to the display: p50 ${ms(0.5)} ms, p95 ${ms(0.95)} ms over ${mtp.size} frames; " +
            "the pose is predicted %.1f ms ahead; the glasses' panel delay comes on top".us(perf.leadNs / 1e6)
    }

    private fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"
}
