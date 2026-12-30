package dev.nargarnd.xrbuddy.space.input

import android.content.ComponentName
import android.os.Handler
import android.os.Looper
import android.os.RemoteException
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import dev.nargarnd.xrbuddy.session.AppLauncher
import dev.nargarnd.xrbuddy.shell.IShellService
import dev.nargarnd.xrbuddy.space.render.SpaceCamera
import dev.nargarnd.xrbuddy.space.render.SpaceChromeAtlas
import dev.nargarnd.xrbuddy.space.render.SpaceChromeAtlas.Handle
import dev.nargarnd.xrbuddy.space.render.SpaceMarkers
import dev.nargarnd.xrbuddy.space.render.SpaceScene
import dev.nargarnd.xrbuddy.space.windows.SpaceWindows
import dev.nargarnd.xrbuddy.text.us
import dev.nargarnd.xrbuddy.trackpad.PointerSink
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * The trackpad's pointer while XR Space is open (the plan, 6.2). The cursor is a point on the
 * picture that moves with the head: each event turns it into a ray from the camera, as the view drew
 * the last frame, and the ray finds what it points at ([hit]): a handle, a corner, a window's
 * content, the close menu or the dock. Content gets mouse events on its window's display; the
 * handle bar grabs the window; a held corner resizes it.
 *
 * Main thread (the trackpad's and the diag's); the shell calls run on a worker of their own.
 */
class SpacePointer(
    private val scene: SpaceScene,
    private val windows: SpaceWindows,
    private val shell: () -> IShellService?,
    val viewWidth: Int,
    val viewHeight: Int,
    private val fovDiagonalDeg: Float,
    /** Runs a change of the windows with the session's lock held. */
    private val act: (String, suspend (SpaceWindows) -> Unit) -> Unit,
    /** The dock's apps, in its order. */
    private val dockApps: () -> List<ComponentName>,
    private val recenter: () -> Unit,
    /** The controls (handle bars, close menu, dock) are drawn: only then can they be hit. */
    private val controlsDrawn: () -> Boolean,
    private val log: (String) -> Unit,
) : PointerSink {
    /** The cursor, in view pixels from the picture's top-left corner. */
    var x = viewWidth / 2f; private set
    var y = viewHeight / 2f; private set

    /** What the cursor points at. */
    sealed interface Hit {
        data class Handle(val window: Int, val handle: SpaceChromeAtlas.Handle) : Hit
        /** The handle bar, away from its handles: grabs the window. */
        data class Bar(val window: Int) : Hit
        /** A corner of the window (0 top-left, 1 top-right, 2 bottom-left, 3 bottom-right): resizes it. */
        data class Corner(val window: Int, val corner: Int, val ax: Float, val ay: Float) : Hit
        /** The window's content at its app's pixel ([ax], [ay]). */
        data class Content(val window: Int, val ax: Float, val ay: Float) : Hit
        data class Menu(val window: Int, val how: SpaceWindows.Close) : Hit
        data class Dock(val item: SpaceChromeAtlas.DockItem) : Hit
        /** The marker at the picture's edge of a window out of view (#151): brings it here. */
        data class Marker(val window: Int) : Hit
        data object Empty : Hit
    }

    private sealed interface Mode {
        data object None : Mode
        /** A mouse drag inside the window's app. */
        data class Drag(val window: Int, val displayId: Int, val downTime: Long) : Mode
        /** The window follows the cursor, keeping the angle between them. */
        data class Grab(val window: Int, val dYawDeg: Float, val dPitchDeg: Float) : Mode
        /** The window's scale follows the cursor's distance from its centre. */
        data class Resize(val window: Int, val startDistPx: Float, val startScale: Float) : Mode
    }

    private var mode: Mode = Mode.None
    private val camera = SpaceCamera()
    private val pose = FloatArray(4)
    private val shift = FloatArray(2)
    private val ray = FloatArray(3)
    private val local = FloatArray(2)
    private val main = Handler(Looper.getMainLooper())

    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "space-pointer").apply { isDaemon = true } }
    @Volatile private var goneLogged = false
    private val hoverScheduled = AtomicBoolean(false)

    /** A move to inject: a hover, or ([downTime] > 0) a drag's move with the button down. */
    private data class Move(val displayId: Int, val x: Float, val y: Float, val downTime: Long)

    /** The newest move not injected yet; the worker takes it. */
    @Volatile private var pending: Move? = null

    /** Where a drag in an app is now: its button is let go there. */
    private var dragAt: Move? = null

    /** After [release]: the trackpad may still send a trailing event, which changes nothing. */
    private var released = false

    /** The last handle the cursor was over, and until when it stays drawn larger (the plan, 6.2). */
    private var lingering: SpaceScene.Hover? = null
    private var lingerUntil = 0L
    private val endLinger = Runnable { lingerUntil = 0L; update() }

    init {
        update()
    }

    private fun shellCall(block: (IShellService) -> Unit) {
        if (executor.isShutdown) return
        runCatching {
            executor.execute {
                try {
                    shell()?.let(block)
                } catch (e: RemoteException) {
                    if (!goneLogged) log("XR Space pointer: the shell service is gone ($e)")
                    goneLogged = true
                }
            }
        }
    }

    // ---- PointerSink ----------------------------------------------------------------------------

    /** Settings › XR Space (Advanced): on top of the trackpad's own speed. */
    @Volatile var speed = 1f

    override fun move(dx: Float, dy: Float) = moveTo(x + dx * GAIN * speed, y + dy * GAIN * speed)

    /** The cursor to ([px], [py]) view pixels (diag `space:move`). */
    fun moveTo(px: Float, py: Float) {
        if (released) return
        x = px.coerceIn(0f, viewWidth - 1f)
        y = py.coerceIn(0f, viewHeight - 1f)
        when (val m = mode) {
            is Mode.Grab -> {
                aim()
                val (yaw, pitch) = rayAngles()
                windows.moveTo(m.window, yaw - m.dYawDeg, pitch - m.dPitchDeg, keep = false)
            }
            is Mode.Resize -> {
                val w = window(m.window) ?: return endGone()
                aim()
                if (SpaceCamera.hitPlane(ray, w.yawDeg, w.pitchDeg, camera.pxPerRad, local)) {
                    val dist = hypot(local[0], local[1])
                    windows.setScale(m.window, dist / m.startDistPx * m.startScale, keep = false)
                }
            }
            is Mode.Drag -> {
                val w = window(m.window) ?: return endGone()
                aim()
                if (SpaceCamera.hitPlane(ray, w.yawDeg, w.pitchDeg, camera.pxPerRad, local)) {
                    val ax = (local[0] / w.scale + w.width / 2f).coerceIn(0f, w.width - 1f)
                    val ay = (w.height / 2f - local[1] / w.scale).coerceIn(0f, w.height - 1f)
                    Move(m.displayId, ax, ay, m.downTime).also { dragAt = it; queue(it) }
                }
            }
            Mode.None -> {
                val h = hit()
                if (h is Hit.Content) windows.displayOf(h.window).takeIf { it >= 0 }?.let { queue(Move(it, h.ax, h.ay, 0L)) }
            }
        }
        update()
    }

    /** The window of a drag or resize went: the gesture ends, the cursor goes on. */
    private fun endGone() {
        mode = Mode.None
        dragAt = null
        update()
    }

    override fun click(button: Int) {
        if (released) return
        val h = hit()
        val menuOpen = scene.closeMenu
        if (menuOpen != null) {
            scene.closeMenu = null
            if (h is Hit.Menu) {
                log("XR Space: window ${h.window}: ${h.how.label}")
                act("close") { it.close(h.window, h.how) }
            }
            update()
            return
        }
        when (h) {
            is Hit.Handle -> {
                windows.focus(h.window)
                log("XR Space: ${h.handle} of window ${h.window}")
                when (h.handle) {
                    Handle.Back -> windows.displayOf(h.window).takeIf { it >= 0 }?.let { d -> shellCall { it.injectKey(d, KeyEvent.KEYCODE_BACK) } }
                    Handle.Rotate -> act("rotate") { it.rotate(h.window) }
                    // Moonlight's window holds no app to move to the phone: it closes at once.
                    Handle.Close -> if (windows.closesAtOnce(h.window)) act("close") { it.close(h.window, SpaceWindows.Close.App) } else scene.closeMenu = h.window
                }
            }
            is Hit.Bar -> windows.focus(h.window)
            is Hit.Corner -> clickContent(h.window, h.ax, h.ay, button)
            is Hit.Content -> clickContent(h.window, h.ax, h.ay, button)
            is Hit.Dock -> {
                log("XR Space: dock: ${h.item}")
                when (val item = h.item) {
                    is SpaceChromeAtlas.DockItem.App -> dockApps().getOrNull(item.index)?.let { c ->
                        act("open") { it.open(SpaceWindows.Content.App(c)) }
                    }
                    SpaceChromeAtlas.DockItem.Moonlight -> act("open") { it.open(SpaceWindows.Content.Moonlight) }
                    SpaceChromeAtlas.DockItem.Add -> act("open") { it.open(SpaceWindows.Content.Home) }
                    SpaceChromeAtlas.DockItem.Recenter -> recenter()
                }
            }
            is Hit.Marker -> {
                log("XR Space: the marker of window ${h.window}: ${if (windows.bringHere(h.window)) "brought here" else "gone"}")
            }
            is Hit.Menu, Hit.Empty -> Unit
        }
        update()
    }

    private fun clickContent(window: Int, ax: Float, ay: Float, button: Int) {
        windows.focus(window)
        val d = windows.displayOf(window)
        val at = "window $window at (%.0f, %.0f)".us(ax, ay)
        if (d < 0) { log("XR Space: click on $at: the window has no display"); return }
        shellCall { log("XR Space: click on $at, display $d: ${if (it.injectClick(d, ax, ay, button)) "delivered" else "refused"}") }
    }

    override fun scroll(vertical: Float, horizontal: Float) {
        if (released) return
        val m = mode
        // A drag in an app or a corner resize: the wheel would turn under a pressed button.
        if (m is Mode.Drag || m is Mode.Resize) return
        if (m is Mode.Grab) {
            // While a window is held, two fingers resize it (the plan, 6.2).
            val w = window(m.window) ?: return
            windows.setScale(m.window, w.scale * (1f + vertical * RESIZE_PER_TICK), keep = false)
            return
        }
        val h = hit()
        val (window, ax, ay) = when (h) {
            is Hit.Content -> Triple(h.window, h.ax, h.ay)
            is Hit.Corner -> Triple(h.window, h.ax, h.ay)
            else -> return
        }
        val d = windows.displayOf(window).takeIf { it >= 0 } ?: return
        shellCall { it.injectMouse(d, MotionEvent.ACTION_SCROLL, ax, ay, 0, vertical, horizontal, 0L) }
    }

    override fun dragStart() {
        if (released || mode != Mode.None) return
        scene.closeMenu = null
        when (val h = hit()) {
            is Hit.Bar, is Hit.Handle -> {
                val id = (h as? Hit.Bar)?.window ?: (h as Hit.Handle).window
                val w = window(id) ?: return
                windows.focus(id)
                val (yaw, pitch) = rayAngles()
                mode = Mode.Grab(id, yaw - w.yawDeg, pitch - w.pitchDeg)
                log("XR Space: window $id grabbed")
            }
            is Hit.Corner -> {
                val w = window(h.window) ?: return
                windows.focus(h.window)
                // The point held, from the window's centre, in view pixels.
                val dx = (h.ax - w.width / 2f) * w.scale; val dy = (h.ay - w.height / 2f) * w.scale
                mode = Mode.Resize(h.window, hypot(dx, dy).coerceAtLeast(1f), w.scale)
                log("XR Space: window ${h.window} resized from a corner")
            }
            is Hit.Content -> {
                val d = windows.displayOf(h.window).takeIf { it >= 0 } ?: return
                windows.focus(h.window)
                val down = SystemClock.uptimeMillis()
                mode = Mode.Drag(h.window, d, down)
                dragAt = Move(d, h.ax, h.ay, down)
                // A hover still queued is not sent after the press.
                pending = null
                shellCall {
                    it.injectMouse(d, MotionEvent.ACTION_DOWN, h.ax, h.ay, MotionEvent.BUTTON_PRIMARY, 0f, 0f, down)
                    it.injectMouse(d, MotionEvent.ACTION_BUTTON_PRESS, h.ax, h.ay, MotionEvent.BUTTON_PRIMARY, 0f, 0f, down)
                }
            }
            else -> Unit
        }
        update()
    }

    override fun dragEnd() {
        when (val m = mode) {
            is Mode.Drag -> {
                val at = dragAt ?: Move(m.displayId, 0f, 0f, m.downTime)
                dragAt = null
                shellCall {
                    it.injectMouse(at.displayId, MotionEvent.ACTION_BUTTON_RELEASE, at.x, at.y, 0, 0f, 0f, m.downTime)
                    it.injectMouse(at.displayId, MotionEvent.ACTION_UP, at.x, at.y, 0, 0f, 0f, m.downTime)
                }
            }
            is Mode.Grab, is Mode.Resize -> windows.keep()
            Mode.None -> Unit
        }
        mode = Mode.None
        update()
    }

    override fun key(keyCode: Int) {
        if (released) return
        val d = windows.focused()?.let { windows.displayOf(it) }?.takeIf { it >= 0 } ?: run { log("XR Space: no window to send the key to"); return }
        shellCall { if (!it.injectKey(d, keyCode)) log("XR Space: key ${KeyEvent.keyCodeToString(keyCode)} not injected") }
    }

    override val keyDisplayId: Int
        get() = if (released) -1 else windows.focused()?.let { windows.displayOf(it) }?.takeIf { it >= 0 } ?: -1

    override fun typeText(text: String) {
        if (released || text.isEmpty()) return
        val id = windows.focused()
        val d = id?.let { windows.displayOf(it) }?.takeIf { it >= 0 } ?: run { log("XR Space: no window to type into"); return }
        shellCall {
            // `input text` prints an error only when the command itself fails: "delivered" means
            // the events were injected, not that a field on that display took them.
            val out = it.exec("input -d $d text ${AppLauncher.shellQuote(text.replace(" ", "%s"))}").trim()
            log("XR Space: typed ${text.length} character(s) into window $id, display $d: ${if (out.isEmpty()) "delivered" else "refused (${out.take(120)})"}")
        }
    }

    /** The trackpad is gone or the space closes: a drag in progress ends, the worker stops. */
    fun release() {
        dragEnd()
        released = true
        scene.cursor = null
        scene.hover = null
        scene.closeMenu = null
        main.removeCallbacks(endLinger)
        executor.shutdown()
    }

    // ---- What the cursor points at ---------------------------------------------------------------

    /** The ray under the cursor, from the pose the view drew last. */
    private fun aim() {
        camera.setLens(scene.fovOverrideDeg ?: fovDiagonalDeg, viewWidth, viewHeight)
        if (scene.drawn.valid) scene.drawn.get(pose, shift) else { pose[0] = 1f; pose[1] = 0f; pose[2] = 0f; pose[3] = 0f; shift[0] = 0f; shift[1] = 0f }
        camera.setPose(pose, scene.pitchOffsetDeg, scene.rollOffsetDeg)
        camera.setShift(shift[0], shift[1])
        camera.ray(x, y, ray)
    }

    /** The ray's direction as yaw (+ left) and pitch (+ up), in degrees. */
    private fun rayAngles(): Pair<Float, Float> = Pair(
        Math.toDegrees(atan2(-ray[0].toDouble(), -ray[2].toDouble())).toFloat(),
        Math.toDegrees(asin(ray[1].toDouble().coerceIn(-1.0, 1.0))).toFloat(),
    )

    private fun window(id: Int): SpaceScene.Window? = scene.windows.firstOrNull { it.id == id }

    /**
     * What the cursor points at: the close menu if open, the dock while paused, the markers of
     * windows out of view, then for each window from the top, its handles, its bar, its corners and
     * its content; then the dock (the plan, 6.2).
     */
    fun hit(): Hit {
        aim()
        val pxPerRad = camera.pxPerRad
        val controls = controlsDrawn()
        if (controls) scene.closeMenu?.let { id ->
            val w = window(id) ?: return@let
            val bar = SpaceChromeAtlas.barFor(w.width, w.height, w.left)
            val menu = SpaceChromeAtlas.CLOSE_MENU
            val below = barBelow(w, bar)
            val ox = (bar.width - menu.width) / 2f * w.scale
            val oy = below + (bar.height / 2f + SpaceChromeAtlas.CLOSE_MENU_GAP_PX + menu.height / 2f) * w.scale
            if (SpaceCamera.hitPlane(ray, w.yawDeg, w.pitchDeg, pxPerRad, local, ox, -oy)) {
                val mx = local[0] / w.scale + menu.width / 2f; val my = menu.height / 2f - local[1] / w.scale
                if (mx in 0f..menu.width.toFloat() && my in 0f..menu.height.toFloat()) {
                    return Hit.Menu(id, if (mx < menu.width / 2f) SpaceWindows.Close.Phone else SpaceWindows.Close.App)
                }
            }
        }
        // Paused, the dock is drawn on the picture, over the windows (#136); not while a close menu
        // is open (it is drawn over the dock then, and a click anywhere closes it).
        if (controls && scene.paused && scene.closeMenu == null) {
            SpaceChromeAtlas.pausedDockItemAt(x, y, viewWidth, viewHeight, dockApps().size, DOCK_PAD_PX)?.let { return Hit.Dock(it) }
        }
        // The markers of windows out of view lie over the picture, where the last frame drew them.
        if (controls && !scene.paused) SpaceMarkers.at(scene.markers, x, y)?.let { return Hit.Marker(it.windowId) }
        for (w in scene.windows.sortedByDescending { it.order }) {
            val bar = SpaceChromeAtlas.barFor(w.width, w.height, w.left)
            if (controls && SpaceCamera.hitPlane(ray, w.yawDeg, w.pitchDeg, pxPerRad, local, 0f, -barBelow(w, bar))) {
                val bx = local[0] / w.scale + bar.width / 2f; val by = bar.height / 2f - local[1] / w.scale
                for (handle in Handle.entries) {
                    val pad = if (handle == Handle.Close) CLOSE_PAD_PX else HANDLE_PAD_PX
                    val d = hypot(bx - SpaceChromeAtlas.handleX(handle, bar.width), by - bar.height / 2f)
                    if (d <= SpaceChromeAtlas.HANDLE_PX / 2f + pad) return Hit.Handle(w.id, handle)
                }
                if (bx in 0f..bar.width.toFloat() && by in 0f..bar.height.toFloat()) return Hit.Bar(w.id)
            }
            if (SpaceCamera.hitPlane(ray, w.yawDeg, w.pitchDeg, pxPerRad, local)) {
                val ax = local[0] / w.scale + w.width / 2f; val ay = w.height / 2f - local[1] / w.scale
                val inside = ax in 0f..w.width.toFloat() && ay in 0f..w.height.toFloat()
                // A corner: within its reach of both edges, inside or a little outside (view pixels).
                val reach = CORNER_PX / w.scale; val out = CORNER_OUT_PX / w.scale
                val left = ax in -out..reach; val right = ax in (w.width - reach)..(w.width + out)
                val top = ay in -out..reach; val bottom = ay in (w.height - reach)..(w.height + out)
                if ((left || right) && (top || bottom)) {
                    val corner = (if (right) 1 else 0) + (if (bottom) 2 else 0)
                    return Hit.Corner(w.id, corner, ax.coerceIn(0f, w.width - 1f), ay.coerceIn(0f, w.height - 1f))
                }
                if (inside) return Hit.Content(w.id, ax, ay)
            }
        }
        if (controls && !scene.paused) {
            if (SpaceCamera.hitPlane(ray, 0f, scene.dockPitchDeg, pxPerRad, local, tiltDeg = SpaceChromeAtlas.DOCK_TILT_DEG)) {
                val half = SpaceChromeAtlas.DOCK_BUTTON_PX / 2f + DOCK_PAD_PX
                for ((item, cx) in SpaceChromeAtlas.dockItems(dockApps().size)) {
                    if (kotlin.math.abs(local[0] - cx) <= half && kotlin.math.abs(local[1]) <= half) return Hit.Dock(item)
                }
            }
        }
        return Hit.Empty
    }

    /**
     * Where the things the pointer can hit are on the picture now, as `name x,y` (diag
     * `space:where`): each window's centre, grab bar, handles and bottom-right corner, the dock's
     * buttons and the markers of windows out of view. Off-picture ones are left out.
     */
    fun where(): List<String> {
        aim()
        val m = FloatArray(16); val p = FloatArray(2)
        val out = mutableListOf<String>()
        fun at(name: String, yaw: Float, pitch: Float, ox: Float, oy: Float, tilt: Float = 0f) {
            camera.windowMatrix(yaw, pitch, 0f, 0f, m, ox, oy, tilt)
            if (!SpaceCamera.projectWith(m, 0f, 0f, 0f, 1f, p)) return
            val px = (p[0] + 1f) / 2f * viewWidth; val py = (1f - p[1]) / 2f * viewHeight
            if (px in 0f..viewWidth.toFloat() && py in 0f..viewHeight.toFloat()) out += "$name %.0f,%.0f".us(px, py)
        }
        for (w in scene.windows) {
            val bar = SpaceChromeAtlas.barFor(w.width, w.height, w.left)
            val below = barBelow(w, bar)
            at("w${w.id}", w.yawDeg, w.pitchDeg, 0f, 0f)
            at("w${w.id}.grab", w.yawDeg, w.pitchDeg, -100f * w.scale, -below)
            for (h in Handle.entries) at("w${w.id}.${h.name.lowercase()}", w.yawDeg, w.pitchDeg, (SpaceChromeAtlas.handleX(h, bar.width) - bar.width / 2f) * w.scale, -below)
            at("w${w.id}.corner", w.yawDeg, w.pitchDeg, (w.width / 2f - 10f) * w.scale, -(w.height / 2f - 10f) * w.scale)
            if (scene.closeMenu == w.id) {
                val menu = SpaceChromeAtlas.CLOSE_MENU
                val ox = (bar.width - menu.width) / 2f * w.scale
                val oy = below + (bar.height / 2f + SpaceChromeAtlas.CLOSE_MENU_GAP_PX + menu.height / 2f) * w.scale
                at("w${w.id}.phone", w.yawDeg, w.pitchDeg, ox - menu.width / 4f * w.scale, -oy)
                at("w${w.id}.app", w.yawDeg, w.pitchDeg, ox + menu.width / 4f * w.scale, -oy)
            }
        }
        for (mk in scene.markers) out += "marker.w${mk.windowId} %.0f,%.0f".us(mk.x, mk.y)
        if (scene.chrome) for ((item, cx) in SpaceChromeAtlas.dockItems(dockApps().size)) {
            val name = when (item) { is SpaceChromeAtlas.DockItem.App -> "dock.app${item.index}"; SpaceChromeAtlas.DockItem.Moonlight -> "dock.moonlight"; SpaceChromeAtlas.DockItem.Add -> "dock.add"; SpaceChromeAtlas.DockItem.Recenter -> "dock.recenter" }
            if (scene.paused) {
                if (scene.closeMenu != null) continue
                val px = SpaceChromeAtlas.pausedDockX(viewWidth) + cx * SpaceChromeAtlas.PAUSED_DOCK_SCALE
                out += "$name %.0f,%.0f".us(px, SpaceChromeAtlas.pausedDockY(viewHeight))
            } else at(name, 0f, scene.dockPitchDeg, cx, 0f, SpaceChromeAtlas.DOCK_TILT_DEG)
        }
        return out
    }

    /** How far below a window's centre its handle bar's centre is, in view pixels. */
    private fun barBelow(w: SpaceScene.Window, bar: SpaceChromeAtlas.Part): Float =
        (w.height / 2f + SpaceChromeAtlas.BAR_GAP_PX + bar.height / 2f) * w.scale

    /** The cursor's disc and what it shows (the plan, 4.2 and 6.2). */
    private fun update() {
        if (released) return
        val m = mode
        val h = if (m == Mode.None) hit() else null
        val kind = when {
            m is Mode.Grab || m is Mode.Resize -> SpaceScene.CursorKind.Grabbing
            m is Mode.Drag -> SpaceScene.CursorKind.Window
            h is Hit.Handle || h is Hit.Bar || h is Hit.Corner || h is Hit.Menu || h is Hit.Dock || h is Hit.Marker -> SpaceScene.CursorKind.Handle
            h is Hit.Content -> SpaceScene.CursorKind.Window
            else -> SpaceScene.CursorKind.Empty
        }
        scene.cursor = SpaceScene.Cursor(x, y, kind)
        val now = SystemClock.uptimeMillis()
        val hover = when {
            m is Mode.Resize -> window(m.window)?.let { SpaceScene.Hover(it.id, corner = scene.hover?.corner) }
            h is Hit.Handle -> SpaceScene.Hover(h.window, handle = h.handle)
            h is Hit.Corner -> SpaceScene.Hover(h.window, corner = h.corner)
            else -> null
        }
        if (hover?.handle != null) {
            lingering = hover; lingerUntil = now + LINGER_MS
            main.removeCallbacks(endLinger); main.postDelayed(endLinger, LINGER_MS)
        }
        // A handle the cursor just left stays larger for a moment, so it does not flicker at its edge.
        scene.hover = hover ?: lingering?.takeIf { now < lingerUntil }
    }

    /**
     * A hover or drag move, coalesced: a fast finger never queues up. What it injects was decided
     * here, on the main thread, so a press or a release queued after it can't change it.
     */
    private fun queue(move: Move) {
        pending = move
        if (!hoverScheduled.compareAndSet(false, true)) return
        shellCall { s ->
            hoverScheduled.set(false)
            val m = pending ?: return@shellCall
            pending = null
            if (m.downTime > 0L) s.injectMouse(m.displayId, MotionEvent.ACTION_MOVE, m.x, m.y, MotionEvent.BUTTON_PRIMARY, 0f, 0f, m.downTime)
            else s.injectMouse(m.displayId, MotionEvent.ACTION_HOVER_MOVE, m.x, m.y, 0, 0f, 0f, 0L)
        }
    }

    companion object {
        /** (ref) Trackpad movement to cursor movement: one pixel of the glasses each, as on a display. */
        const val GAIN = 1f
        /** A handle's hit area reaches this much past its circle; Close's further (the plan, 6.2). */
        const val HANDLE_PAD_PX = 12f
        const val CLOSE_PAD_PX = 20f
        /** A corner reaches this far into the window, and this far out of it. */
        const val CORNER_PX = 40f
        const val CORNER_OUT_PX = 16f
        /** A dock button's hit area past its square. */
        const val DOCK_PAD_PX = 6f
        /** How long a handle the cursor left stays larger. */
        const val LINGER_MS = 500L
        /** A wheel tick while a window is held: 60 px of finger at 0.004 each (the plan, 6.2). */
        const val RESIZE_PER_TICK = 0.24f
    }
}
