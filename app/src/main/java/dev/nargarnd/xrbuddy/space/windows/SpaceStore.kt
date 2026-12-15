package dev.nargarnd.xrbuddy.space.windows

import android.content.Context

/**
 * The last space of each pair of glasses: the apps that had windows and where (the plan, 5.4).
 * "Resume" opens them again; so does the space after the shell service's process died under it.
 * Only app windows are kept: Glasses Home's picker and the diag's text page are not.
 *
 * One entry per glasses key, one line per window ([encode]).
 */
class SpaceStore(context: Context) {
    /** One app window: its component (`ComponentName.flattenToString`) and its place. */
    data class Record(val component: String, val yawDeg: Float, val pitchDeg: Float, val scale: Float, val order: Int)

    private val prefs = context.getSharedPreferences("xr_space_windows", Context.MODE_PRIVATE)

    fun load(glassesKey: String): List<Record> = decode(prefs.getString(KEY_PREFIX + glassesKey, null).orEmpty())

    fun save(glassesKey: String, records: List<Record>) {
        prefs.edit().putString(KEY_PREFIX + glassesKey, encode(records)).apply()
    }

    companion object {
        private const val KEY_PREFIX = "space:"
        private const val VERSION = "v1"

        /**
         * What the store holds after a change: the app windows [open] now, then those of [stored]
         * whose app has no window now and is not [dropped] (its window was closed), [max] at most.
         */
        fun merge(open: List<Record>, stored: List<Record>, dropped: String?, max: Int): List<Record> {
            fun pkg(r: Record) = r.component.substringBefore('/')
            val openPkgs = open.mapTo(mutableSetOf()) { pkg(it) }
            return (open + stored.filter { pkg(it) !in openPkgs && pkg(it) != dropped }).take(max)
        }

        /** A version line, then `component<TAB>yaw<TAB>pitch<TAB>scale<TAB>order` for each window. */
        fun encode(records: List<Record>): String = buildString {
            append(VERSION)
            records.forEach { r ->
                append('\n').append(r.component).append('\t').append(r.yawDeg).append('\t').append(r.pitchDeg)
                    .append('\t').append(r.scale).append('\t').append(r.order)
            }
        }

        /** What [encode] wrote; lines it can't read are left out, and anything not of this version is empty. */
        fun decode(s: String): List<Record> {
            val lines = s.lines()
            if (lines.firstOrNull() != VERSION) return emptyList()
            return lines.drop(1).mapNotNull { line ->
                val f = line.split('\t')
                if (f.size != 5 || '/' !in f[0]) return@mapNotNull null
                val yaw = f[1].toFloatOrNull() ?: return@mapNotNull null
                val pitch = f[2].toFloatOrNull() ?: return@mapNotNull null
                val scale = f[3].toFloatOrNull() ?: return@mapNotNull null
                val order = f[4].toIntOrNull() ?: return@mapNotNull null
                if (!yaw.isFinite() || !pitch.isFinite() || !scale.isFinite()) return@mapNotNull null
                Record(f[0], yaw, pitch, scale, order)
            }
        }
    }
}
