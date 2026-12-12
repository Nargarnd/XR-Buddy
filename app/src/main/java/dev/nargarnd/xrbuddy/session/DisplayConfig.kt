package dev.nargarnd.xrbuddy.session

import android.content.Context
import dev.nargarnd.xrbuddy.shell.IShellService
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Applies the per-session WindowManager configuration to the glasses display and records what
 * it changed in a persisted journal so it can always be undone, even after a crash or reboot.
 */
class DisplayConfig(context: Context, private val log: (String) -> Unit) {

    @Serializable
    data class Journal(
        val displayId: Int,
        val uniqueId: String? = null,
        val prevDensityOverride: Int? = null,
        val prevIgnoreOrientation: Boolean? = null,
        val prevForceDesktop: String? = null,
        val changedForceDesktop: Boolean = false,
        val prevFreeform: String? = null,
        val prevForceResizable: String? = null,
        val prevNonResizableMw: String? = null,
        val changedFreeform: Boolean = false,
        /** What this journal's session set; a restart with the same settings on the same glasses keeps it. */
        val applied: Prefs? = null,
    )

    @Serializable
    data class Prefs(
        val density: Int = 240,
        val ignoreOrientation: Boolean = true,
        val forceDesktopMode: Boolean = false,
        /** Allow side-by-side windows on the glasses (freeform task bounds). Parked: HyperOS scales freeform tasks down. */
        val freeform: Boolean = false,
    )

    private val store = context.getSharedPreferences("display_config", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    var journal: Journal?
        get() = store.getString(KEY_JOURNAL, null)?.let { runCatching { json.decodeFromString<Journal>(it) }.getOrNull() }
        private set(value) {
            store.edit().apply {
                if (value == null) remove(KEY_JOURNAL) else putString(KEY_JOURNAL, json.encodeToString(value))
            }.apply()
        }

    /**
     * Configures the glasses display apps run on, and journals what it changed. Returns what Android
     * did with the letterbox setting ([LetterboxCheck]); null when it could not be read. [known]: the
     * outcome already known for this Android build, which saves reading the setting back.
     * [densityNow]: the display's density as Android reports it now, null if unknown; see [keeps].
     */
    fun apply(shell: IShellService, displayId: Int, displayUniqueId: String?, prefs: Prefs, known: LetterboxCheck.Outcome? = null, densityNow: Int? = null): LetterboxCheck.Outcome? {
        val uniqueId = displayUniqueId ?: uniqueIdOf(shell, displayId)
        val kept = journal
        if (keeps(kept, uniqueId, prefs, densityNow)) {
            // A restart on the same glasses (a mode switch re-plugs the display, often under a new
            // id): WindowManager keeps the density and letterbox setting per unique id, so they are
            // still in place. Setting them again would change the density twice (restore, apply) and
            // make the apps there relaunch. Only the id moves, for the orientation restore.
            kept!!
            if (kept.displayId != displayId) journal = kept.copy(displayId = displayId)
            log("Display $displayId: configuration kept from the last session on the same glasses")
            return known
        }
        if (kept != null) {
            log("Journal not empty; restoring previous session first")
            restore(shell)
        }
        val prevDensity = densityOverride(shell, displayId)
        // An override that equals the session's own density may be one a session left behind
        // (it ended without its restore): kept as the user's, but said, so it can be told apart.
        if (prevDensity == prefs.density) log("Display $displayId: its density override ($prevDensity) is XR Buddy's own; kept as the user's")
        val prevIgnore = ignoreOrientation(shell, displayId)
        // The global settings are read only when this session changes them: restore() puts them back
        // only then. Each read is a shell command (a process and a binder call to system_server).
        fun setting(name: String) = shell.exec("settings get global $name").trim().let { if (it == "null") null else it }
        val prevForce = if (prefs.forceDesktopMode) setting("force_desktop_mode_on_external_displays") else null
        val prevFreeform = if (prefs.freeform) setting("enable_freeform_support") else null
        val prevForceResizable = if (prefs.freeform) setting("force_resizable_activities") else null
        val prevNonResizableMw = if (prefs.freeform) setting("enable_non_resizable_multi_window") else null

        journal = Journal(
            displayId = displayId,
            uniqueId = uniqueId,
            prevDensityOverride = prevDensity,
            prevIgnoreOrientation = prevIgnore,
            prevForceDesktop = prevForce,
            changedForceDesktop = prefs.forceDesktopMode,
            prevFreeform = prevFreeform,
            prevForceResizable = prevForceResizable,
            prevNonResizableMw = prevNonResizableMw,
            changedFreeform = prefs.freeform,
            applied = prefs,
        )

        log("Display $displayId: density ${prevDensity ?: "default"} -> ${prefs.density}, ignoreOrientation ${prevIgnore} -> ${prefs.ignoreOrientation}")
        setDensity("wm density ${prefs.density} -d $displayId", displayId, shell)
        run("wm set-ignore-orientation-request -d $displayId ${prefs.ignoreOrientation}", shell)
        if (prefs.forceDesktopMode) {
            run("settings put global force_desktop_mode_on_external_displays 1", shell)
        }
        if (prefs.freeform) {
            run("settings put global enable_freeform_support 1", shell)
            run("settings put global force_resizable_activities 1", shell)
            run("settings put global enable_non_resizable_multi_window 1", shell)
        }
        return when {
            prevIgnore == null -> null
            prevIgnore == prefs.ignoreOrientation -> LetterboxCheck.Outcome.Default
            known != null -> known
            else -> outcome(ignoreOrientation(shell, displayId), prefs.ignoreOrientation)
        }
    }

    /**
     * The letterbox setting on the virtual work display, where apps run when the glasses display
     * can't host them (or in the 3D desktop and HUD). Nothing to journal: the display goes with the
     * session. With the outcome [known] for this Android build it runs one command at most (none
     * for [LetterboxCheck.Outcome.Default] and [LetterboxCheck.Outcome.Forced]); otherwise it reads
     * Android's value, sets [ignore] if it differs and reads it back. Null when it could not be read.
     */
    fun applyOrientationTo(shell: IShellService, displayId: Int, ignore: Boolean, known: LetterboxCheck.Outcome?): LetterboxCheck.Outcome? {
        when (known) {
            LetterboxCheck.Outcome.Default, LetterboxCheck.Outcome.Forced -> return known
            LetterboxCheck.Outcome.Set -> { run("wm set-ignore-orientation-request -d $displayId $ignore", shell); return known }
            null -> {}
        }
        val now = ignoreOrientation(shell, displayId) ?: return null
        if (now == ignore) return LetterboxCheck.Outcome.Default
        run("wm set-ignore-orientation-request -d $displayId $ignore", shell)
        return outcome(ignoreOrientation(shell, displayId), ignore)
    }

    /**
     * [displayId]'s unique id as `dumpsys display` gives it, for when Display.toString() leaves it out
     * (One UI 7 does). WindowManager keeps a display's settings per unique id, and a restore by unique
     * id still reaches a display that was re-plugged under a new id. Null if not found.
     */
    private fun uniqueIdOf(shell: IShellService, displayId: Int): String? =
        uniqueIdIn(shell.exec("dumpsys display | grep -m1 'displayId $displayId,.*uniqueId \"'"))

    /** After setting [wanted]: Android's value [now] says whether it took it. */
    private fun outcome(now: Boolean?, wanted: Boolean): LetterboxCheck.Outcome? = when (now) {
        null -> null
        wanted -> LetterboxCheck.Outcome.Set
        else -> LetterboxCheck.Outcome.Forced
    }

    /** What Android applies on [displayId] (not what was last set: Android may override it), or null if unreadable. */
    private fun ignoreOrientation(shell: IShellService, displayId: Int): Boolean? =
        Regex("""ignoreOrientationRequest (true|false)""").find(shell.exec("wm get-ignore-orientation-request -d $displayId"))
            ?.groupValues?.get(1)?.toBoolean()

    fun restore(shell: IShellService) {
        val j = journal ?: return
        val target = if (j.uniqueId != null) "-u ${j.uniqueId}" else "-d ${j.displayId}"
        log("Restoring display ${j.displayId} configuration")
        setDensity("wm density ${j.prevDensityOverride ?: "reset"} $target", j.displayId, shell)
        // The orientation command has no -u form; harmless if the display is gone.
        run("wm set-ignore-orientation-request -d ${j.displayId} ${j.prevIgnoreOrientation ?: "reset"}", shell)
        if (j.changedForceDesktop) {
            if (j.prevForceDesktop == null) run("settings delete global force_desktop_mode_on_external_displays", shell)
            else run("settings put global force_desktop_mode_on_external_displays ${j.prevForceDesktop}", shell)
        }
        if (j.changedFreeform) {
            fun restoreSetting(name: String, prev: String?) {
                if (prev == null) run("settings delete global $name", shell) else run("settings put global $name $prev", shell)
            }
            restoreSetting("enable_freeform_support", j.prevFreeform)
            restoreSetting("force_resizable_activities", j.prevForceResizable)
            restoreSetting("enable_non_resizable_multi_window", j.prevNonResizableMw)
        }
        journal = null
    }

    /** The phone's built-in panels (display ids), read once per process; see [setDensity]. */
    @Volatile private var panels: List<Int>? = null

    /**
     * Runs the density command [cmd] for the glasses display [displayId] and puts back what it changed
     * on the phone's own panels. MagicOS (Honor Magic V3, Android 17) also writes an external display's
     * density override to the built-in panel that is off (the inner one, folded), and a reset of the
     * glasses' density leaves that copy: the panel then shows everything at half size until it is
     * reset by hand. Only a phone with two or more panels is checked, as the copy goes to the panel
     * that is off: there each density command costs two more shell calls (about 0.1 s each on the
     * Magic V3); elsewhere one `dumpsys display` per process. A phone whose panels can't be read is
     * left as before. Up to Android 15 the panels are read from `dumpsys window displays`, as
     * `wm density -d` reads display 0 there ([densityOverride]). That lists only the displays
     * WindowManager has: a panel that is off may not be there, and is then left as it is (not
     * checked on a foldable with Android 15).
     */
    private fun setDensity(cmd: String, displayId: Int, shell: IShellService) {
        val ids = panels ?: panelIds(shell.exec(
            "dumpsys display | grep -E 'mBaseDisplayInfo=.*type INTERNAL' | grep -oE 'displayId [0-9]+'"
        )).also { if (it.isNotEmpty()) panels = it }  // none read (shell not ready?): ask again next time
        if (ids.size < 2) { run(cmd, shell); return }
        val before = panelOverrides(ids, shell)
        run(cmd, shell)
        if (before.isEmpty()) return
        val after = panelOverrides(ids, shell)
        for ((id, density) in strays(before, after, displayId)) {
            log("Display $id: density changed with display $displayId's (vendor bug), put back to ${density ?: "default"}")
            run("wm density ${density ?: "reset"} -d $id", shell)
        }
    }

    /**
     * The density override on [displayId] before the session, or null for none.
     *
     * From Android 16 `wm density -d` gives it. Up to Android 15 the read form of that command
     * answers for display 0, the phone's own screen, whatever display is asked for (AOSP's
     * WindowManagerShellCommand takes `-d` for the density there; rewritten in Android 16): on a
     * Galaxy Tab S8 it gives `Physical density: 340` for the glasses too, and for a display that
     * does not exist (#34). Its answer would then be the phone screen's override (Display size,
     * Screen zoom), which a restore would put on the glasses. So up to Android 15 the display's
     * line in `dumpsys window displays` is read instead ([windowDensities]): an override is its
     * `base=` density where that differs from `init=`. An override equal to the display's own
     * density reads as none there, so the restore resets it: the same density, set no more.
     */
    private fun densityOverride(shell: IShellService, displayId: Int): Int? {
        if (wmReadsTheDisplay(android.os.Build.VERSION.SDK_INT)) {
            return OVERRIDE.find(shell.exec("wm density -d $displayId"))?.groupValues?.get(1)?.toInt()
        }
        val overrides = windowOverrides(shell.exec(windowDisplays(listOf(displayId))))
        if (displayId !in overrides) log("Display $displayId: its line in dumpsys window not found; taken as no density override")
        return overrides[displayId]
    }

    /** The density override of each of the panels [ids] (null: none); a panel that can't be read is left out. */
    private fun panelOverrides(ids: List<Int>, shell: IShellService): Map<Int, Int?> =
        if (wmReadsTheDisplay(android.os.Build.VERSION.SDK_INT)) {
            panelDensities(shell.exec(ids.joinToString("; ") { "echo display $it; wm density -d $it" }))
        } else {
            windowOverrides(shell.exec(windowDisplays(ids))).filterKeys { it in ids }
        }

    /** The lines of the displays [ids] in `dumpsys window displays`: each header and the two lines after it. */
    private fun windowDisplays(ids: List<Int>) =
        "dumpsys window displays | grep -A2 -E 'Display: mDisplayId=(${ids.joinToString("|")})( |\$)'"

    private fun run(cmd: String, shell: IShellService) {
        val out = shell.exec(cmd)
        if (out.isNotBlank() && (out.contains("Error", true) || out.contains("Exception") || out.contains("not found", true))) {
            log("  $cmd -> $out")
        }
    }

    companion object {
        private const val KEY_JOURNAL = "journal"
        private val UNIQUE_ID = Regex("""uniqueId "([^"]+)"""")
        private val PANEL = Regex("""^display (\d+)$""")
        private val OVERRIDE = Regex("""Override density: (\d+)""")
        private val INIT_DPI = Regex("""\binit=\d+x\d+ (\d+)dpi""")
        private val BASE_DPI = Regex("""\bbase=\d+x\d+ (\d+)dpi""")

        private val WINDOW_DISPLAY = Regex("""Display: mDisplayId=(\d+)""")

        /**
         * Whether `wm density -d N` reads display N on Android [sdk]: from Android 16 (36). Up to
         * Android 15 it reads display 0 ([densityOverride]).
         */
        internal fun wmReadsTheDisplay(sdk: Int): Boolean = sdk >= 36

        /**
         * The density override of each display in [dump] (`dumpsys window displays`, or the part of
         * it with their `Display: mDisplayId=N` lines): N to its `base=` density where that differs
         * from `init=`, or to null when it does not. A display with no `init=` after its line is left out.
         */
        internal fun windowOverrides(dump: String): Map<Int, Int?> {
            val result = mutableMapOf<Int, Int?>()
            var id: Int? = null
            for (line in dump.lines()) {
                val header = WINDOW_DISPLAY.find(line)
                if (header != null) { id = header.groupValues[1].toInt(); continue }
                val i = id ?: continue
                val (init, base) = windowDensities(line) ?: continue
                result[i] = base?.takeIf { it != init }
                id = null
            }
            return result
        }

        /**
         * The density a display started with and the one in use (`init=` and `base=` of its line in
         * `dumpsys window displays`; base null when the line has none), from the first line of [dump]
         * that has an `init=`; null when none has.
         */
        internal fun windowDensities(dump: String): Pair<Int, Int?>? {
            val line = dump.lineSequence().firstOrNull { INIT_DPI.containsMatchIn(it) } ?: return null
            val init = INIT_DPI.find(line)!!.groupValues[1].toInt()
            return init to BASE_DPI.find(line)?.groupValues?.get(1)?.toInt()
        }
        private val DISPLAY_ID = Regex("""displayId (\d+)""")

        /** The display ids in [out] (`displayId N` lines), each once, in order. */
        internal fun panelIds(out: String): List<Int> =
            DISPLAY_ID.findAll(out).map { it.groupValues[1].toInt() }.distinct().toList()

        /**
         * The density override of each built-in panel in [out] ("display N" lines, each followed by
         * `wm density -d N`): N to the override, or to null when there is none. A panel whose density
         * could not be read is left out.
         */
        internal fun panelDensities(out: String): Map<Int, Int?> {
            val result = mutableMapOf<Int, Int?>()
            var id: Int? = null
            var read = false
            fun close() { id?.takeIf { read }?.let { result.putIfAbsent(it, null) } }
            for (line in out.lines().map { it.trim() }) {
                val panel = PANEL.find(line)
                if (panel != null) { close(); id = panel.groupValues[1].toInt(); read = false; continue }
                val i = id ?: continue
                if (line.startsWith("Physical density:")) read = true
                OVERRIDE.find(line)?.let { result[i] = it.groupValues[1].toInt(); read = true }
            }
            close()
            return result
        }

        /**
         * The panels whose density [after] differs from [before], with the value to put back (null:
         * reset). [target] is the display the command was for, never put back; a panel missing from
         * either reading is left alone.
         */
        internal fun strays(before: Map<Int, Int?>, after: Map<Int, Int?>, target: Int): Map<Int, Int?> =
            before.filterKeys { it != target && it in after && after[it] != before[it] }

        /** The first `uniqueId "…"` in [dump] (a line of `dumpsys display`), or null. */
        internal fun uniqueIdIn(dump: String): String? = UNIQUE_ID.find(dump)?.groupValues?.get(1)

        /**
         * Whether a start on the display [uniqueId] keeps the configuration that [journal] records:
         * the same glasses, the same settings, and the density still in place ([densityNow], as
         * Android reports it; checked on One UI 7 only, so it is not taken on trust). A journal
         * written before [Journal.applied] existed never matches.
         */
        internal fun keeps(journal: Journal?, uniqueId: String?, prefs: Prefs, densityNow: Int?): Boolean =
            journal != null && uniqueId != null && journal.uniqueId == uniqueId && journal.applied == prefs &&
                densityNow == prefs.density
    }
}
