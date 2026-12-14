package dev.nargarnd.xrbuddy.space

import android.content.ComponentName
import dev.nargarnd.xrbuddy.shell.IShellService
import dev.nargarnd.xrbuddy.space.render.SpaceScene
import dev.nargarnd.xrbuddy.space.render.SpaceSurfaces
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The windows of XR Space, as far as the renderer needs them: each has a texture ([SpaceSurfaces])
 * and, for an app, a display of its own that draws into it ([SpaceDisplay]). For now the diag
 * checks open them (`space:window`, `space:text`); placing, moving and keeping them come with the
 * windows phase.
 *
 * Main thread; the shell calls run on the IO dispatcher.
 */
class SpaceWindows(
    private val surfaces: SpaceSurfaces,
    private val scene: SpaceScene,
    private val shell: () -> IShellService?,
    /** Starts an app on a display through the shell ([dev.nargarnd.xrbuddy.session.AppLauncher.launch]). */
    private val launch: (IShellService, ComponentName, Int) -> String,
    private val log: (String) -> Unit,
) {
    sealed interface Content {
        data class App(val component: ComponentName) : Content
        /** [SpaceTextPage], drawn by XR Buddy itself. */
        data object TextPage : Content
    }

    private class Win(val content: Content, val entry: SpaceSurfaces.Entry, var displayId: Int, var state: SpaceScene.Window)

    private val wins = LinkedHashMap<Int, Win>()
    private var nextId = 1

    val count: Int get() = wins.size

    /** Called (main thread) with the number of windows whenever they change. */
    var onChange: ((Int) -> Unit)? = null

    /**
     * Opens a window showing [content], [width] x [height] pixels at [densityDpi], in the next free
     * place of a ring at eye height. Its display runs at [refreshHz]. Returns its id; null when it
     * could not be made (the log says why).
     */
    suspend fun open(content: Content, width: Int, height: Int, densityDpi: Int, refreshHz: Float, scale: Float = 1f): Int? {
        val id = nextId++
        val entry = surfaces.create(id, width, height)
        var displayId = -1
        when (content) {
            Content.TextPage -> SpaceTextPage.draw(entry.surface, width, height, densityDpi / 160f)
            is Content.App -> {
                val service = shell() ?: return fail(id, "no shell service")
                displayId = withContext(Dispatchers.IO) {
                    runCatching { SpaceDisplay.create(service, "XR Buddy space $id", width, height, densityDpi, entry.surface, refreshHz) }.getOrDefault(-1)
                }
                if (displayId < 0) return fail(id, "the system refused its display (see logcat XrBuddyShell)")
                val out = withContext(Dispatchers.IO) {
                    runCatching { service.setDisplayImePolicy(displayId, SpaceDisplay.IME_HIDE) }
                    launch(service, content.component, displayId)
                }
                log("XR Space: window $id: ${content.component.flattenToShortString()} on display $displayId: $out")
            }
        }
        wins.values.forEach { it.state = it.state.copy(focused = false) }
        val slot = SLOTS_DEG.firstOrNull { y -> wins.values.none { it.state.yawDeg == y } } ?: 0f
        wins[id] = Win(content, entry, displayId, SpaceScene.Window(id, width, height, slot, 0f, SpaceScene.clampScale(scale), order = id, focused = true))
        publish()
        return id
    }

    private suspend fun fail(id: Int, why: String): Int? {
        surfaces.release(id)
        log("XR Space: no window ($why)")
        return null
    }

    /** The window [id] at [scale] (clamped, and snapped to 1 near it); false if there is no such window. */
    fun setScale(id: Int, scale: Float): Boolean {
        val w = wins[id] ?: return false
        w.state = w.state.copy(scale = SpaceScene.clampScale(scale))
        publish()
        return true
    }

    /** The newest window's id, or null. */
    fun newest(): Int? = wins.keys.lastOrNull()

    /** The id of a window that shows [content], or null. */
    fun idOf(content: Content): Int? = wins.entries.firstOrNull { it.value.content == content }?.key

    /** Closes every window: their displays are released (their apps move to the phone). */
    suspend fun closeAll() {
        val all = wins.values.toList()
        wins.clear()
        publish()
        withContext(Dispatchers.IO) {
            val service = shell()
            all.forEach { w -> if (w.displayId >= 0) runCatching { service?.releaseVirtualDisplay(w.displayId) } }
        }
        all.forEach { surfaces.release(it.entry.id) }
        if (all.isNotEmpty()) log("XR Space: ${all.size} window(s) closed")
    }

    /**
     * The host goes for a while (a session restart): every display turns off and its app stops
     * drawing ([IShellService.setVirtualDisplaySurface] with no surface). [resume] gives the
     * surfaces back; a display that is gone (the shell service died) closes its window.
     */
    suspend fun suspend() = withContext(Dispatchers.IO) {
        val service = shell() ?: return@withContext
        wins.values.forEach { w -> if (w.displayId >= 0) runCatching { service.setVirtualDisplaySurface(w.displayId, null) } }
    }

    suspend fun resume(densityDpi: Int) {
        val lost = withContext(Dispatchers.IO) {
            val service = shell()
            wins.values.filter { w ->
                w.displayId >= 0 && runCatching { service?.setVirtualDisplaySurface(w.displayId, w.entry.surface) == true }.getOrDefault(false).not()
            }
        }
        wins.values.filter { it.content == Content.TextPage }.forEach { SpaceTextPage.draw(it.entry.surface, it.entry.width, it.entry.height, densityDpi / 160f) }
        if (lost.isEmpty()) return
        lost.forEach { wins.remove(it.state.id); surfaces.release(it.entry.id) }
        publish()
        log("XR Space: ${lost.size} window(s) lost with their display")
    }

    private fun publish() {
        scene.windows = wins.values.map { it.state }
        summary = summarize()
        onChange?.invoke(wins.size)
    }

    /** For diag `space:state`; any thread. */
    fun describe(): String = summary

    /** Written on the main thread whenever the windows change; any thread reads it. */
    @Volatile private var summary = "no windows"

    private fun summarize(): String = if (wins.isEmpty()) "no windows" else wins.values.joinToString { w ->
        val what = when (val c = w.content) { is Content.App -> c.component.packageName; Content.TextPage -> "text page" }
        "${w.state.id}: $what ${w.state.width}x${w.state.height} at %.0f° x%.2f%s".format(w.state.yawDeg, w.state.scale, if (w.state.focused) " (focused)" else "")
    }

    private companion object {
        /** (ref) Where diag windows go, by yaw: straight ahead, then alternately right and left. */
        val SLOTS_DEG = listOf(0f, -46f, 46f, -92f, 92f, -138f, 138f, 180f)
    }
}
