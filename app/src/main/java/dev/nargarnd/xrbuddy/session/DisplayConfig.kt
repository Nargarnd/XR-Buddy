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
     * Configures the glasses display apps run on, and journals what it changed. Returns whether
     * Android keeps the letterbox setting asked for: false where it overrides it (Android 17 keeps
     * ignoring orientation requests whatever is set). Read back only when the setting had to change.
     */
    fun apply(shell: IShellService, displayId: Int, uniqueId: String?, prefs: Prefs): Boolean {
        if (journal != null) {
            log("Journal not empty; restoring previous session first")
            restore(shell)
        }
        val densityOut = shell.exec("wm density -d $displayId")
        val prevDensity = Regex("""Override density: (\d+)""").find(densityOut)?.groupValues?.get(1)?.toInt()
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
        )

        log("Display $displayId: density ${prevDensity ?: "default"} -> ${prefs.density}, ignoreOrientation ${prevIgnore} -> ${prefs.ignoreOrientation}")
        run("wm density ${prefs.density} -d $displayId", shell)
        run("wm set-ignore-orientation-request -d $displayId ${prefs.ignoreOrientation}", shell)
        if (prefs.forceDesktopMode) {
            run("settings put global force_desktop_mode_on_external_displays 1", shell)
        }
        if (prefs.freeform) {
            run("settings put global enable_freeform_support 1", shell)
            run("settings put global force_resizable_activities 1", shell)
            run("settings put global enable_non_resizable_multi_window 1", shell)
        }
        return prevIgnore == prefs.ignoreOrientation || ignoreOrientation(shell, displayId).let { it == null || it == prefs.ignoreOrientation }
    }

    /**
     * The letterbox setting on the virtual work display, where apps run when the glasses display
     * can't host them (or in the 3D desktop and HUD). Nothing to journal: the display goes with the
     * session. Set only when Android's value differs (one command otherwise); returns whether
     * Android keeps [ignore] there. A value that can't be read counts as kept: nothing to grey out.
     */
    fun applyOrientationTo(shell: IShellService, displayId: Int, ignore: Boolean): Boolean {
        val now = ignoreOrientation(shell, displayId) ?: return true
        if (now == ignore) return true
        run("wm set-ignore-orientation-request -d $displayId $ignore", shell)
        return ignoreOrientation(shell, displayId).let { it == null || it == ignore }
    }

    /** What Android applies on [displayId] (not what was last set: Android may override it), or null if unreadable. */
    private fun ignoreOrientation(shell: IShellService, displayId: Int): Boolean? =
        Regex("""ignoreOrientationRequest (true|false)""").find(shell.exec("wm get-ignore-orientation-request -d $displayId"))
            ?.groupValues?.get(1)?.toBoolean()

    fun restore(shell: IShellService) {
        val j = journal ?: return
        val target = if (j.uniqueId != null) "-u ${j.uniqueId}" else "-d ${j.displayId}"
        log("Restoring display ${j.displayId} configuration")
        run("wm density ${j.prevDensityOverride ?: "reset"} $target", shell)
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

    private fun run(cmd: String, shell: IShellService) {
        val out = shell.exec(cmd)
        if (out.isNotBlank() && (out.contains("Error", true) || out.contains("Exception") || out.contains("not found", true))) {
            log("  $cmd -> $out")
        }
    }

    companion object { private const val KEY_JOURNAL = "journal" }
}
