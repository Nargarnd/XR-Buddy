package dev.nargarnd.xrbuddy.space.windows

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import dev.nargarnd.xrbuddy.home.SpaceHomeActivity
import dev.nargarnd.xrbuddy.shell.IShellService
import dev.nargarnd.xrbuddy.space.SpaceDisplay
import dev.nargarnd.xrbuddy.space.SpaceTextPage
import dev.nargarnd.xrbuddy.space.render.SpaceScene
import dev.nargarnd.xrbuddy.space.render.SpaceSurfaces
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The windows of XR Space (the plan, phase 5). Each has a texture ([SpaceSurfaces]) and, for an app
 * or the app picker, a display of its own that draws into it ([SpaceDisplay]). A new window goes to
 * the next place of the ring ([SpacePlacement]); app windows are kept per pair of glasses
 * ([SpaceStore]) for "Resume", and their apps can't go into picture-in-picture while they are in a
 * window ([PipGuard]).
 *
 * Main thread; the shell calls run on the IO dispatcher.
 */
class SpaceWindows(
    private val context: Context,
    private val surfaces: SpaceSurfaces,
    private val scene: SpaceScene,
    private val shell: () -> IShellService?,
    private val log: (String) -> Unit,
) {
    sealed interface Content {
        data class App(val component: ComponentName) : Content
        /** XR Buddy's app picker ([SpaceHomeActivity]): a tap opens the app in its place. */
        data object Home : Content
        /** [SpaceTextPage], drawn by XR Buddy itself (diag `space:text`). */
        data object TextPage : Content
    }

    /** How a window closes (the plan, 5.6). */
    enum class Close(val label: String) {
        /** Its display goes and Android moves the app to the phone. */
        Phone("moved to the phone"),
        /** The app is stopped (`am force-stop`), then its display goes. */
        App("app closed"),
    }

    /** Where a window is: its yaw and pitch on the ring, its scale, and whether it is turned upright (Rotate). */
    data class Place(val yawDeg: Float, val pitchDeg: Float = 0f, val scale: Float = 1f, val portrait: Boolean = false)

    private class Win(val content: Content, val entry: SpaceSurfaces.Entry, val displayId: Int, var state: SpaceScene.Window, var dpi: Int) {
        /** The frame the last "is the app still there?" check saw ([SpaceSurfaces.Entry.lastFrameNs]). */
        var checkedFrameNs = -1L
        /** The app left once and was started in the window again. */
        var restarted = false
    }

    private val wins = LinkedHashMap<Int, Win>()
    private var nextId = 1
    private val store = SpaceStore(context)
    val pip = PipGuard(context, log)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watch: Job? = null

    /** Where the head looks now, in degrees of yaw (+ left). */
    var gazeYawDeg: () -> Float = { 0f }
    /** View pixels per radian on these glasses (SpaceCamera.pxPerRad). */
    var pxPerRad: () -> Float = { DEFAULT_PX_PER_RAD }
    /** The glasses display's refresh rate: the windows' displays run at it. */
    var refreshHz: () -> Float = { 60f }
    /** Which pair of glasses the store keeps this space for. */
    var glassesKey: () -> String = { "glasses" }
    /** The density the text page is drawn at (the work display's, which its sizes were judged at). */
    var textDensityDpi: () -> Int = { DENSITY_DPI }
    /** The windows' displays' density: Settings › XR Space › Text size. */
    var densityDpi: () -> Int = { DENSITY_DPI }

    /** One window as the phone's trackpad lists it (mockup 3A). */
    data class Chip(val id: Int, val label: String, val packageName: String?, val focused: Boolean)

    private val _chips = kotlinx.coroutines.flow.MutableStateFlow<List<Chip>>(emptyList())
    /** The windows in the order they opened, for the trackpad's strip. */
    val chips: kotlinx.coroutines.flow.StateFlow<List<Chip>> = _chips
    private val labels = HashMap<String, String>()

    /** Called (main thread) with the number of windows whenever they change. */
    var onChange: ((Int) -> Unit)? = null
    /** Called (main thread) when the user closed the last window: the space starts straight ahead again. */
    var onEmptied: (() -> Unit)? = null
    /** Called (main thread) with a short message for the status line. */
    var onNotice: ((String) -> Unit)? = null
    /** Runs a block with the session's lock held: the watch's checks must not cross an open, a close or a resume. */
    var locked: suspend (suspend () -> Unit) -> Unit = { it() }

    /** Between [suspend] and the end of [resume]: the displays may be gone, the watch does nothing. */
    private var suspended = false

    val count: Int get() = wins.size

    /**
     * Opens a window showing [content], at [at] or else at the next place of the ring. An app that
     * has a window already gets the focus instead of a second one (and is started there again if it
     * left it). Returns the window's id; null when it could not be made (the log says why).
     */
    suspend fun open(content: Content, at: Place? = null, scale: Float = 1f): Int? {
        if (content is Content.App) idOfPackage(content.component.packageName)?.let { id ->
            focus(id)
            val w = wins[id]
            if (w == null || !w.state.left) {
                log("XR Space: ${content.component.packageName} has window $id already; focused")
                return id
            }
            val service = shell() ?: return id
            val why = withContext(Dispatchers.IO) { startApp(service, content.component, w.displayId) }
            if (wins[id] === w && why == null) {
                w.restarted = false
                w.checkedFrameNs = -1L
                setLeft(w, false)
            }
            log("XR Space: ${content.component.packageName} started again in window $id" + (why?.let { " failed: $it" } ?: ""))
            return id
        }
        if (wins.size >= MAX_WINDOWS) {
            onNotice?.invoke("Close a window first")
            log("XR Space: no window for ${what(content)} (the space has $MAX_WINDOWS, the most it holds)")
            return null
        }
        val id = nextId++
        val place = at ?: Place(nextYaw(WIDTH * SpaceScene.clampScale(scale)), 0f, scale)
        val (width, height) = if (place.portrait) HEIGHT to WIDTH else WIDTH to HEIGHT
        val entry = surfaces.create(id, width, height)
        var displayId = -1
        when (content) {
            Content.TextPage -> SpaceTextPage.draw(entry.surface, width, height, textDensityDpi() / 160f)
            is Content.App, Content.Home -> {
                val service = shell() ?: return fail(id, "no shell service")
                displayId = withContext(Dispatchers.IO) { createDisplay(service, id, entry, width, height) }
                if (displayId < 0) return fail(id, "the system refused its display (see logcat XrBuddyShell)")
                val why = when (content) {
                    is Content.App -> withContext(Dispatchers.IO) { startApp(service, content.component, displayId) }
                    else -> startPicker(service, displayId)
                }
                if (why != null) {
                    withContext(Dispatchers.IO) { releaseDisplay(service, displayId, (content as? Content.App)?.component?.packageName) }
                    return fail(id, "${what(content)} did not start: $why")
                }
                log("XR Space: window $id: ${what(content)} on display $displayId")
            }
        }
        val order = (wins.values.maxOfOrNull { it.state.order } ?: 0) + 1
        wins.values.forEach { it.state = it.state.copy(focused = false) }
        wins[id] = Win(content, entry, displayId, SpaceScene.Window(
            id, width, height, SpacePlacement.wrap(place.yawDeg), place.pitchDeg, SpaceScene.clampScale(place.scale), order, focused = true,
        ), densityDpi())
        publish()
        save()
        if (content is Content.App) startWatch()
        return id
    }

    /** The picker on [pickerDisplayId] picked [component]: the app opens in the picker's place. */
    suspend fun picked(pickerDisplayId: Int, component: ComponentName) {
        val picker = wins.values.firstOrNull { it.content == Content.Home && it.displayId == pickerDisplayId } ?: run {
            log("XR Space: a pick from display $pickerDisplayId, which is no picker of the space")
            return
        }
        val place = Place(picker.state.yawDeg, picker.state.pitchDeg, picker.state.scale, picker.state.height > picker.state.width)
        close(picker.state.id, Close.Phone, emptied = false)
        open(Content.App(component), at = if (idOfPackage(component.packageName) == null) place else null)
    }

    private fun createDisplay(service: IShellService, id: Int, entry: SpaceSurfaces.Entry, width: Int, height: Int): Int {
        val displayId = runCatching {
            SpaceDisplay.create(service, "XR Buddy space $id", width, height, densityDpi(), entry.surface, refreshHz())
        }.getOrDefault(-1)
        if (displayId < 0) return -1
        // No soft keyboard in a window (text comes from the phone); some builds make a display off;
        // and it must not sleep while the phone's own screen is off (the plan, 5.2 step 3).
        runCatching { service.setDisplayImePolicy(displayId, SpaceDisplay.IME_HIDE) }
        runCatching { service.requestDisplayPower(displayId, true) }
        runCatching { service.keepDisplayAwake(displayId, true) }
        return displayId
    }

    /** IO: picture-in-picture off, then the app on its display. Null when it is there, else why not. */
    private fun startApp(service: IShellService, component: ComponentName, displayId: Int): String? {
        val pkg = component.packageName
        runCatching { pip.block(service, pkg) }.onFailure { log("XR Space: picture-in-picture of $pkg not turned off ($it)") }
        return runCatching { SpaceLaunch.start(service, component, displayId, context.packageName, log) }.getOrElse { "the shell service is gone ($it)" }
    }

    /** XR Buddy's own picker, a task of its own on [displayId]; through the shell if Android refuses the app. */
    private suspend fun startPicker(service: IShellService, displayId: Int): String? {
        val flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK
        val direct = runCatching {
            context.startActivity(
                Intent(context, SpaceHomeActivity::class.java).addFlags(flags),
                ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle(),
            )
        }.exceptionOrNull() ?: return null
        log("XR Space: the picker could not start directly ($direct); through the shell")
        val out = withContext(Dispatchers.IO) {
            runCatching {
                service.exec("am start --display $displayId -f 0x${Integer.toHexString(flags)} -n " +
                    dev.nargarnd.xrbuddy.session.AppLauncher.shellQuote(ComponentName(context, SpaceHomeActivity::class.java).flattenToShortString()))
            }.getOrElse { "Error: $it" }
        }
        return dev.nargarnd.xrbuddy.session.AppLauncher.refusal(out)
    }

    /** IO: puts the app's picture-in-picture back and lets the display go (its wake lock first). */
    private fun releaseDisplay(service: IShellService?, displayId: Int, pkg: String?) {
        if (service == null) return
        pkg?.let { p -> runCatching { pip.restore(service, p) }.onFailure { log("XR Space: picture-in-picture of $p not put back ($it)") } }
        runCatching { service.keepDisplayAwake(displayId, false) }
        runCatching { service.releaseVirtualDisplay(displayId) }
    }

    private suspend fun fail(id: Int, why: String): Int? {
        surfaces.release(id)
        log("XR Space: no window ($why)")
        return null
    }

    /** Closes window [id] [how]; false if there is no such window. */
    suspend fun close(id: Int, how: Close, emptied: Boolean = true): Boolean {
        val w = wins.remove(id) ?: return false
        if (w.state.focused) wins.values.maxByOrNull { it.state.order }?.let { it.state = it.state.copy(focused = true) }
        publish()
        if (w.content == Content.Home) SpaceHomeActivity.finishOn(w.displayId)
        val pkg = (w.content as? Content.App)?.component?.packageName
        if (pkg != null) save(dropped = pkg)
        if (w.displayId >= 0) withContext(Dispatchers.IO) {
            val service = shell()
            if (how == Close.App && pkg != null) runCatching { service?.exec("am force-stop ${dev.nargarnd.xrbuddy.session.AppLauncher.shellQuote(pkg)}") }
            releaseDisplay(service, w.displayId, pkg)
        }
        surfaces.release(w.entry.id)
        dev.nargarnd.xrbuddy.session.TaskLister.changed()
        log("XR Space: window $id closed (${what(w.content)}, ${if (pkg != null) how.label else "closed"})")
        if (wins.isEmpty() && emptied) onEmptied?.invoke()
        return true
    }

    /** The user closes every window [how]: each leaves the store, and the last recenters. */
    suspend fun closeEach(how: Close) {
        wins.keys.toList().forEach { close(it, how) }
    }

    /**
     * Releases every window, as a session stop, an unplug or the other build taking the glasses
     * close the space: their displays go and their apps move to the phone. The store keeps them for
     * "Resume". (Exit keeps them instead: [park].)
     */
    suspend fun closeAll() {
        val all = wins.values.toList()
        wins.clear()
        parked = false
        suspended = false
        watch?.cancel(); watch = null
        publish()
        all.filter { it.content == Content.Home }.forEach { SpaceHomeActivity.finishOn(it.displayId) }
        withContext(Dispatchers.IO) {
            val service = shell()
            all.forEach { w -> if (w.displayId >= 0) releaseDisplay(service, w.displayId, (w.content as? Content.App)?.component?.packageName) }
        }
        all.forEach { surfaces.release(it.entry.id) }
        if (all.isNotEmpty()) { dev.nargarnd.xrbuddy.session.TaskLister.changed(); log("XR Space: ${all.size} window(s) closed") }
    }

    /**
     * Opens again the app windows the store kept for these glasses, at their places; apps that are
     * gone are left out. Windows open already stay. Returns how many opened.
     */
    suspend fun resumeStored(): Int {
        val records = store.load(glassesKey()).sortedBy { it.order }
        if (records.isEmpty()) { log("XR Space: nothing to resume"); return 0 }
        var opened = 0
        var gone = 0
        for (r in records) {
            val component = ComponentName.unflattenFromString(r.component) ?: continue
            if (!installed(component.packageName)) { gone++; continue }
            if (idOfPackage(component.packageName) != null) continue
            if (open(Content.App(component), freePlace(Place(r.yawDeg, r.pitchDeg, r.scale, r.portrait))) != null) opened++
        }
        log("XR Space: resumed $opened of ${records.size} window(s)" + if (gone > 0) " ($gone app(s) no longer installed)" else "")
        return opened
    }

    /**
     * [p], or if a window opened since is there, the next free place beside it: a window opened
     * before "Resume" does not end up under a resumed one.
     */
    private fun freePlace(p: Place): Place {
        val width = SpacePlacement.widthDeg((if (p.portrait) HEIGHT else WIDTH) * SpaceScene.clampScale(p.scale), pxPerRad())
        val yaws = wins.values.map { it.state.yawDeg }
        val minGap = SpacePlacement.MIN_GAP_SPACINGS * (width + SpacePlacement.GAP_DEG)
        if (yaws.all { SpacePlacement.distance(it, p.yawDeg) >= minGap }) return p
        return p.copy(yawDeg = SpacePlacement.yawFor(p.yawDeg, width, yaws), pitchDeg = 0f)
    }

    private fun installed(pkg: String): Boolean =
        runCatching { context.packageManager.getPackageInfo(pkg, 0); true }.getOrDefault(false)

    /**
     * The window [id] at [scale] (clamped, and snapped to 1 near it); false if there is no such
     * window. [keep]: written to the store (not while a resize is under way).
     */
    fun setScale(id: Int, scale: Float, keep: Boolean = true): Boolean {
        val w = wins[id] ?: return false
        w.state = w.state.copy(scale = SpaceScene.clampScale(scale))
        publish()
        if (keep) save()
        return true
    }

    /** The window [id] at [yawDeg], [pitchDeg] (clamped to ±60°); [keep] as for [setScale]. */
    fun moveTo(id: Int, yawDeg: Float, pitchDeg: Float, keep: Boolean = true): Boolean {
        val w = wins[id] ?: return false
        w.state = w.state.copy(yawDeg = SpacePlacement.wrap(yawDeg), pitchDeg = pitchDeg.coerceIn(-MAX_PITCH_DEG, MAX_PITCH_DEG))
        publish()
        if (keep) save()
        return true
    }

    /** Writes the windows' places to the store (after a grab or a resize ends). */
    fun keep() = save()

    /**
     * Turns window [id] between 1600 x 900 and 900 x 1600 (Rotate): its display is resized, and an
     * upright window opens at scale 0.7, as 1600 pixels would not fit the picture's height (the
     * plan, 4.2). False if it can't be turned (the text page has no display).
     */
    suspend fun rotate(id: Int): Boolean {
        val w = wins[id] ?: return false
        if (w.displayId < 0) return false
        val portrait = w.state.width > w.state.height
        val (width, height) = if (portrait) HEIGHT to WIDTH else WIDTH to HEIGHT
        val service = shell() ?: return false
        val dpi = densityDpi()
        val ok = withContext(Dispatchers.IO) { runCatching { service.resizeVirtualDisplay(w.displayId, width, height, dpi) }.getOrDefault(false) }
        if (!ok || wins[id] !== w) { log("XR Space: window $id not turned (the system refused)"); return false }
        w.dpi = dpi
        w.entry.resize(width, height)
        w.state = w.state.copy(width = width, height = height, scale = if (portrait) PORTRAIT_SCALE else 1f)
        publish()
        save()
        log("XR Space: window $id turned ${if (portrait) "upright" else "back"} (${width}x$height)")
        return true
    }

    /**
     * Each window's display at the density [densityDpi] gives now, where it is another (Text size
     * changed, also while the space was suspended); their apps lay out again.
     */
    suspend fun applyDensity() {
        val service = shell() ?: return
        val dpi = densityDpi()
        val due = wins.values.filter { it.displayId >= 0 && it.dpi != dpi }
        if (due.isEmpty()) return
        val done = withContext(Dispatchers.IO) {
            due.filter { w -> runCatching { service.resizeVirtualDisplay(w.displayId, w.state.width, w.state.height, dpi) }.getOrDefault(false) }
        }
        done.forEach { it.dpi = dpi }
        log("XR Space: ${done.size} window(s) at $dpi dpi" + if (done.size < due.size) "; ${due.size - done.size} refused by the system" else "")
    }

    /** Window [id] to where the head looks, on the ring (the trackpad's strip: a double tap). */
    fun bringHere(id: Int): Boolean = moveTo(id, gazeYawDeg(), 0f).also { if (it) focus(id) }

    /** The display of window [id], -1 for none (the text page) or no such window. */
    fun displayOf(id: Int): Int = wins[id]?.displayId ?: -1

    /** The focused window's id, or null. */
    fun focused(): Int? = wins.values.firstOrNull { it.state.focused }?.state?.id

    /** Window [id] gets the focus and is drawn over the others. */
    fun focus(id: Int): Boolean {
        val w = wins[id] ?: return false
        val top = wins.values.maxOf { it.state.order }
        wins.values.forEach { it.state = it.state.copy(focused = false) }
        w.state = w.state.copy(focused = true, order = if (w.state.order == top) top else top + 1)
        publish()
        return true
    }

    /** How many windows "Resume" would open from the store for these glasses: the kept apps still installed. */
    fun storedCount(): Int = store.load(glassesKey()).count { r ->
        ComponentName.unflattenFromString(r.component)?.packageName?.let { installed(it) } == true
    }

    /** The newest window's id, or null. */
    fun newest(): Int? = wins.keys.lastOrNull()

    /** The id of a window that shows [content], or null. */
    fun idOf(content: Content): Int? = wins.entries.firstOrNull { it.value.content == content }?.key

    private fun idOfPackage(pkg: String): Int? =
        wins.entries.firstOrNull { (it.value.content as? Content.App)?.component?.packageName == pkg }?.key

    private fun nextYaw(widthPx: Float): Float =
        SpacePlacement.yawFor(gazeYawDeg(), SpacePlacement.widthDeg(widthPx, pxPerRad()), wins.values.map { it.state.yawDeg })

    /**
     * The host goes for a while (a session restart): every display turns off and its app stops
     * drawing ([IShellService.setVirtualDisplaySurface] with no surface). [resume] gives the
     * surfaces back.
     */
    suspend fun suspend() {
        if (wins.isEmpty()) return
        suspended = true
        withContext(Dispatchers.IO) {
            val service = shell() ?: return@withContext
            wins.values.forEach { w -> if (w.displayId >= 0) runCatching { service.setVirtualDisplaySurface(w.displayId, null) } }
        }
    }

    /**
     * The space closes and the session goes on (Exit, or a failure that closes the space): the
     * windows stay, as on a session restart (the plan, 3b.2). Each display turns off (no surface)
     * and lets its wake lock go; its app stays in it, as it was, until [resume] gives the surface
     * back. A session stop or an unplug releases them ([closeAll]).
     */
    suspend fun park() {
        if (wins.isEmpty()) return
        suspended = true
        parked = true
        // Nothing to watch while the displays are off; resume starts it again.
        watch?.cancel(); watch = null
        withContext(Dispatchers.IO) {
            val service = shell() ?: return@withContext
            wins.values.forEach { w ->
                if (w.displayId < 0) return@forEach
                runCatching { service.setVirtualDisplaySurface(w.displayId, null) }
                runCatching { service.keepDisplayAwake(w.displayId, false) }
            }
        }
        log("XR Space: ${wins.size} window(s) kept with their apps, their displays off")
    }

    /** The windows wait, displays off, for the space to open again ([park]). */
    var parked = false
        private set

    /**
     * After [suspend]: each display gets its surface back. A display that is gone (the shell
     * service's process died, and its displays with it) is made again, with its app, in the same
     * place (the plan, 3b.2).
     */
    suspend fun resume() {
        val wasParked = parked
        try { resumeDisplays() } finally {
            suspended = false
            parked = false
            if (wasParked) {
                // A parked display let its wake lock go, so its display group may have gone to sleep
                // (the phone's screen off meanwhile): wake it as a new window's is, then hold it
                // awake again. The shell holds one lock a display, so asking again is safe.
                withContext(NonCancellable + Dispatchers.IO) {
                    val service = shell() ?: return@withContext
                    wins.values.forEach { w ->
                        if (w.displayId < 0) return@forEach
                        runCatching { service.requestDisplayPower(w.displayId, true) }
                        runCatching { service.keepDisplayAwake(w.displayId, true) }
                    }
                }
                log("XR Space: ${wins.size} kept window(s) back")
            }
            if (wins.values.any { it.content is Content.App }) startWatch()
        }
    }

    private suspend fun resumeDisplays() {
        val lost = withContext(Dispatchers.IO) {
            val service = shell()
            wins.values.filter { w ->
                w.displayId >= 0 && runCatching { service?.setVirtualDisplaySurface(w.displayId, w.entry.surface) == true }.getOrDefault(false).not()
            }.onEach { w -> releaseDisplay(service, w.displayId, null) }
        }
        wins.values.filter { it.content == Content.TextPage }.forEach { SpaceTextPage.draw(it.entry.surface, it.entry.width, it.entry.height, textDensityDpi() / 160f) }
        if (lost.isEmpty()) { applyDensity(); return }
        log("XR Space: ${lost.size} window(s) lost with their display; opening them again")
        lost.forEach { wins.remove(it.state.id); surfaces.release(it.entry.id) }
        publish()
        var back = 0
        for (w in lost.sortedBy { it.state.order }) {
            if (w.content == Content.Home) SpaceHomeActivity.finishOn(w.displayId)
            if (open(w.content, Place(w.state.yawDeg, w.state.pitchDeg, w.state.scale, w.state.height > w.state.width)) != null) back++
        }
        log("XR Space: $back of ${lost.size} window(s) back")
        applyDensity()
    }

    /**
     * "Is the app still there?" (the plan, 5.2): an app window that has drawn nothing for a while is
     * checked once (an app that left draws its display's last frame first). If its task went, it is
     * started in the window once more; if it goes again, the handle bar says so.
     */
    private fun startWatch() {
        if (watch?.isActive == true) return
        watch = scope.launch {
            while (isActive) {
                delay(WATCH_MS)
                if (wins.values.none { it.content is Content.App }) break
                locked {
                    if (!suspended) for (w in wins.values.filter { it.content is Content.App }) check(w)
                }
            }
        }
    }

    private suspend fun check(w: Win) {
        val last = w.entry.lastFrameNs
        if (System.nanoTime() - last < QUIET_NS || last == w.checkedFrameNs) return
        w.checkedFrameNs = last
        val component = (w.content as Content.App).component
        val service = shell() ?: return
        val there = withContext(Dispatchers.IO) { runCatching { SpaceLaunch.on(service, component.packageName, w.displayId) }.getOrDefault(true) }
        if (wins[w.state.id] !== w) return
        if (there) { if (w.state.left) setLeft(w, false); return }
        if (!w.restarted) {
            w.restarted = true
            log("XR Space: ${component.packageName} left window ${w.state.id}; starting it there again")
            val why = withContext(Dispatchers.IO) { runCatching { SpaceLaunch.start(service, component, w.displayId, context.packageName, log) }.getOrElse { "$it" } }
            if (why == null || wins[w.state.id] !== w) return
        }
        if (!w.state.left) {
            log("XR Space: ${component.packageName} left window ${w.state.id}")
            setLeft(w, true)
        }
    }

    private fun setLeft(w: Win, left: Boolean) {
        w.state = w.state.copy(left = left)
        publish()
    }

    /**
     * The app windows, for the store; the picker and the text page are not kept. Windows the store
     * had that are not open now stay in it (a space opened and used before "Resume" does not lose the
     * last one), unless the user closed that app's window ([dropped]). At most [MAX_WINDOWS].
     */
    private fun save(dropped: String? = null) {
        val open = wins.values.mapNotNull { w ->
            val c = w.content as? Content.App ?: return@mapNotNull null
            SpaceStore.Record(c.component.flattenToString(), w.state.yawDeg, w.state.pitchDeg, w.state.scale, w.state.order, w.state.height > w.state.width)
        }
        store.save(glassesKey(), SpaceStore.merge(open, store.load(glassesKey()), dropped, MAX_WINDOWS))
    }

    private fun publish() {
        scene.windows = wins.values.map { it.state }
        _chips.value = wins.values.map { w -> Chip(w.state.id, label(w.content), (w.content as? Content.App)?.component?.packageName, w.state.focused) }
        summary = summarize()
        onChange?.invoke(wins.size)
    }

    /** For diag `space:state`; any thread. */
    fun describe(): String = summary

    /** Written on the main thread whenever the windows change; any thread reads it. */
    @Volatile private var summary = "no windows"

    private fun summarize(): String = if (wins.isEmpty()) "no windows" else wins.values.joinToString { w ->
        "${w.state.id}: ${what(w.content)} ${w.state.width}x${w.state.height} at %.0f° x%.2f%s%s".format(
            w.state.yawDeg, w.state.scale, if (w.state.focused) " (focused)" else "", if (w.state.left) " (app left)" else "",
        )
    }

    /** For diag `space:layout`: one line for each window, in drawing order. */
    fun layout(): List<String> = wins.values.sortedBy { it.state.order }.map { w ->
        "window ${w.state.id}: ${what(w.content)}, display ${w.displayId}, yaw %.1f pitch %.1f scale %.2f order %d%s%s".format(
            w.state.yawDeg, w.state.pitchDeg, w.state.scale, w.state.order,
            if (w.state.focused) ", focused" else "", if (w.state.left) ", app left" else "",
        )
    }

    /** What the trackpad's chip says: the app's name. */
    private fun label(c: Content): String = when (c) {
        is Content.App -> labels.getOrPut(c.component.packageName) {
            runCatching { context.packageManager.let { pm -> pm.getApplicationLabel(pm.getApplicationInfo(c.component.packageName, 0)).toString() } }
                .getOrDefault(c.component.packageName)
        }
        Content.Home -> "Apps"
        Content.TextPage -> "Text page"
    }

    private fun what(c: Content): String = when (c) {
        is Content.App -> c.component.packageName
        Content.Home -> "app picker"
        Content.TextPage -> "text page"
    }

    companion object {
        /** The most windows the space holds: each display's buffers cost about 17 MB (the plan, 5.6). */
        const val MAX_WINDOWS = 6
        /** An app's display (the plan, 4.2 and 5.2): 1600 x 900 at 200 dpi, 1280 x 720 dp. */
        const val WIDTH = 1600
        const val HEIGHT = 900
        /** (ref) Settings will set it (phase 7). */
        const val DENSITY_DPI = 200
        /** An upright window's scale: 1600 pixels tall at scale 1 would not fit the picture (1200). */
        const val PORTRAIT_SCALE = 0.7f
        /** How far above or below the horizon a window can be moved. */
        const val MAX_PITCH_DEG = 60f
        /** The Beast's, until the space gives the glasses' own. */
        const val DEFAULT_PX_PER_RAD = 2428f
        /** How often the windows are checked, and how long an app draws nothing before its window is. */
        const val WATCH_MS = 1_000L
        const val QUIET_NS = 2_000_000_000L
    }
}
