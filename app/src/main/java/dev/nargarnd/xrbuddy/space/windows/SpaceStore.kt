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
    /** One app window: its component (`ComponentName.flattenToString`), its place, and whether it is upright. */
    data class Record(val component: String, val yawDeg: Float, val pitchDeg: Float, val scale: Float, val order: Int, val portrait: Boolean = false)

    private val prefs = context.getSharedPreferences("xr_space_windows", Context.MODE_PRIVATE)

    fun load(glassesKey: String): List<Record> = decode(prefs.getString(KEY_PREFIX + glassesKey, null).orEmpty())

    /** Moves the space kept under [from] to [to] once, as [adoption] says (#103). */
    fun adopt(from: String, to: String): Adoption {
        if (from == to) return Adoption.None
        val old = prefs.getString(KEY_PREFIX + from, null)
        val result = adoption(old, prefs.getString(KEY_PREFIX + to, null))
        when (result) {
            Adoption.Moved -> prefs.edit().putString(KEY_PREFIX + to, old).remove(KEY_PREFIX + from).commit()
            Adoption.Dropped -> prefs.edit().remove(KEY_PREFIX + from).commit()
            Adoption.Kept, Adoption.None -> Unit
        }
        return result
    }

    /** What [adopt] did with the space kept under the old key. */
    enum class Adoption { None, Moved, Dropped, Kept }

    fun save(glassesKey: String, records: List<Record>) {
        prefs.edit().putString(KEY_PREFIX + glassesKey, encode(records)).apply()
    }

    companion object {
        private const val KEY_PREFIX = "space:"
        private const val VERSION = "v1"

        /**
         * What a space kept under the old key ([old], encoded) does where the new key holds [new]:
         * it moves when it has windows and the new key has none (an empty space counts as none: an
         * SDK build stores one at its first close); it is dropped when it has no windows; both are
         * kept when each has windows, so that none is lost.
         */
        fun adoption(old: String?, new: String?): Adoption = when {
            old == null -> Adoption.None
            decode(old).isEmpty() -> Adoption.Dropped
            new == null || decode(new).isEmpty() -> Adoption.Moved
            else -> Adoption.Kept
        }

        /**
         * What the store holds after a change: the app windows [open] now, then those of [stored]
         * whose app has no window now and is not [dropped] (its window was closed), [max] at most.
         */
        fun merge(open: List<Record>, stored: List<Record>, dropped: String?, max: Int): List<Record> {
            fun pkg(r: Record) = r.component.substringBefore('/')
            val openPkgs = open.mapTo(mutableSetOf()) { pkg(it) }
            return (open + stored.filter { pkg(it) !in openPkgs && pkg(it) != dropped }).take(max)
        }

        /** A version line, then `component<TAB>yaw<TAB>pitch<TAB>scale<TAB>order<TAB>portrait (0|1)` for each window. */
        fun encode(records: List<Record>): String = buildString {
            append(VERSION)
            records.forEach { r ->
                append('\n').append(r.component).append('\t').append(r.yawDeg).append('\t').append(r.pitchDeg)
                    .append('\t').append(r.scale).append('\t').append(r.order).append('\t').append(if (r.portrait) 1 else 0)
            }
        }

        /**
         * What [encode] wrote; lines it can't read are left out, and anything not of this version is
         * empty. A line without the last field (written before Rotate) is a landscape window.
         */
        fun decode(s: String): List<Record> {
            val lines = s.lines()
            if (lines.firstOrNull() != VERSION) return emptyList()
            return lines.drop(1).mapNotNull { line ->
                val f = line.split('\t')
                if (f.size !in 5..6 || '/' !in f[0]) return@mapNotNull null
                val yaw = f[1].toFloatOrNull() ?: return@mapNotNull null
                val pitch = f[2].toFloatOrNull() ?: return@mapNotNull null
                val scale = f[3].toFloatOrNull() ?: return@mapNotNull null
                val order = f[4].toIntOrNull() ?: return@mapNotNull null
                if (!yaw.isFinite() || !pitch.isFinite() || !scale.isFinite()) return@mapNotNull null
                Record(f[0], yaw, pitch, scale, order, f.getOrNull(5) == "1")
            }
        }
    }
}
