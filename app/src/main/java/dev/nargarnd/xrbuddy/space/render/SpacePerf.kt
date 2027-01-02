package dev.nargarnd.xrbuddy.space.render

import dev.nargarnd.xrbuddy.text.us

/**
 * What the renderer's last frames cost (diag `space:perf`): GPU time per frame where the phone can
 * measure it (`GL_EXT_disjoint_timer_query`), the GL thread's time per frame, the time between
 * frames, how many windows had a new frame to latch, how many small ones were copied for it, and how
 * often the picture was held still (the dead zone) or put on whole pixels (the snap). Written by the
 * GL thread, in debug builds only; read by any.
 */
class SpacePerf(private val size: Int = 1200) {
    private val gpu = LongArray(size); private var gpuN = 0
    private val cpu = LongArray(size); private val interval = LongArray(size); private val latched = IntArray(size); private val copied = IntArray(size)
    private var n = 0
    private val windows = IntArray(size)
    private val held = BooleanArray(size); private val snapped = BooleanArray(size)

    /** The GPU can be timed on this phone; null until the view has looked. */
    @Volatile var gpuTimed: Boolean? = null

    @Synchronized fun frame(cpuNs: Long, intervalNs: Long, latchedWindows: Int, drawnWindows: Int, heldStill: Boolean = false, onPixels: Boolean = false, copiedWindows: Int = 0) {
        val i = n % size
        cpu[i] = cpuNs; interval[i] = intervalNs; latched[i] = latchedWindows; windows[i] = drawnWindows
        held[i] = heldStill; snapped[i] = onPixels; copied[i] = copiedWindows
        n++
    }

    @Synchronized fun gpu(ns: Long) { gpu[gpuN % size] = ns; gpuN++ }

    /** Per frame: when the newest IMU sample it used arrived, and when its drawing ended (elapsedRealtimeNanos). */
    private val sample = LongArray(size); private val drawn = LongArray(size); private var poseN = 0

    @Synchronized fun pose(sampleNs: Long, drawnNs: Long) { val i = poseN % size; sample[i] = sampleNs; drawn[i] = drawnNs; poseN++ }

    /** The last frames' (sample, drawn) pairs, oldest first. */
    @Synchronized fun poses(): List<Pair<Long, Long>> {
        val k = minOf(poseN, size)
        return (0 until k).map { j -> val i = (poseN - k + j) % size; sample[i] to drawn[i] }
    }

    /** How far ahead the view predicts the pose, for the report; set by the view. */
    @Volatile var leadNs = 0L

    @Synchronized fun reset() { n = 0; gpuN = 0 }

    @Synchronized fun report(): String {
        val count = minOf(n, size)
        if (count == 0) return "no frames"
        fun ms(a: LongArray, k: Int, p: Double): String {
            val s = a.copyOf(k).sorted()
            return "%.2f".us(s[((k - 1) * p).toInt()] / 1e6)
        }
        val gpuCount = minOf(gpuN, size)
        val gpuText = when {
            gpuCount > 0 -> "GPU ${ms(gpu, gpuCount, 0.5)} / ${ms(gpu, gpuCount, 0.95)} ms"
            gpuTimed == false -> "GPU not measurable on this phone"
            else -> "GPU no result yet"
        }
        val lat = latched.copyOf(count).average()
        val win = windows.copyOf(count).average()
        return "$count frames; p50 / p95: $gpuText, GL thread ${ms(cpu, count, 0.5)} / ${ms(cpu, count, 0.95)} ms, " +
            "between frames ${ms(interval, count, 0.5)} / ${ms(interval, count, 0.95)} ms; " +
            "%.1f window(s) drawn and %.2f with a new frame per frame, %.2f copied small; held still %.0f %%, on whole pixels %.0f %% of frames".us(
                win, lat, copied.copyOf(count).average(), 100.0 * held.copyOf(count).count { it } / count, 100.0 * snapped.copyOf(count).count { it } / count)
    }
}
