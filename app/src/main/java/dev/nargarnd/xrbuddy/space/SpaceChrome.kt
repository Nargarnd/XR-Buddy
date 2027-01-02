package dev.nargarnd.xrbuddy.space

import android.app.Presentation
import android.content.Context
import android.graphics.Color as AndroidColor
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowManager
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.home.AppCatalog
import dev.nargarnd.xrbuddy.home.AppEntry
import dev.nargarnd.xrbuddy.home.HomeLayout
import dev.nargarnd.xrbuddy.space.render.SpaceChromeAtlas
import dev.nargarnd.xrbuddy.space.render.SpaceChromeAtlas.Part
import dev.nargarnd.xrbuddy.space.render.SpaceSurfaces
import dev.nargarnd.xrbuddy.text.UiText
import dev.nargarnd.xrbuddy.ui.theme.StatusDot
import dev.nargarnd.xrbuddy.ui.theme.Xr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import androidx.compose.ui.layout.onSizeChanged

/**
 * The space's own controls (mockup 2A): the head-locked status line, the handle bar under each
 * window, the dock and the hint of an empty space. Compose draws them, with the app's theme, on a small display of the app's
 * own ([SpaceChromeAtlas.WIDTH] x [SpaceChromeAtlas.HEIGHT]); its frames go into the texture
 * [SpaceChromeAtlas.ID] of [surfaces], and the renderer draws each part at its place.
 *
 * The display lives from [show] to [release], across hosts that come and go. Main thread.
 */
class SpaceChrome(
    private val context: Context,
    private val surfaces: SpaceSurfaces,
    /** The renderer's state: the status line's width and whether it shows a notice (#151). */
    private val scene: dev.nargarnd.xrbuddy.space.render.SpaceScene,
    /** The windows, in the order they opened: each gets a marker slot with its app's icon (#151). */
    private val chips: StateFlow<List<dev.nargarnd.xrbuddy.space.windows.SpaceWindows.Chip>>,
    /** Glasses Home's layout: the dock shows its favourites. Asked for at [show] (null: an empty dock). */
    private val homeLayout: () -> StateFlow<HomeLayout>?,
    private val log: (String) -> Unit,
) {
    private var display: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var owner: Owner? = null
    private var scope: CoroutineScope? = null

    private var windowCount by mutableIntStateOf(0)
    private var tracking by mutableStateOf(true)
    private var dock by mutableStateOf<List<AppEntry>>(emptyList())
    private var notice by mutableStateOf<UiText?>(null)
    /** Goes up when the app's language changes: the texts are read again ([words]). */
    private var language by mutableIntStateOf(0)
    /** A window's marker (#151): its app's icon, or a glyph for Moonlight's window and the app picker's. */
    private data class MarkerIcon(val windowId: Int, val icon: ImageBitmap?, val moonlight: Boolean)
    /**
     * The marker slots: each window keeps the slot it got (the lowest free one) until it closes, so
     * a window that closes never moves the others' icons to other slots under the renderer.
     */
    private var markers by mutableStateOf<List<MarkerIcon?>>(List(SpaceChromeAtlas.MARKERS.size) { null })
    private val icons = java.util.concurrent.ConcurrentHashMap<String, java.util.Optional<ImageBitmap>>()
    private var noticeJob: kotlinx.coroutines.Job? = null

    val shown: Boolean get() = presentation != null

    /** The apps in the dock (diag `space:state`). */
    val dockApps: Int get() = dock.size

    /** The dock's apps, in its order (the pointer's clicks on it). */
    fun dockComponents(): List<android.content.ComponentName> = dock.map { it.component }

    /**
     * Makes the display and shows the controls on it, for glasses [glassesHeightPx] pixels tall.
     * Nothing happens if they are shown already. False (logged) if the system refused.
     */
    fun show(glassesHeightPx: Int): Boolean {
        if (presentation != null) return true
        // Compose content for the glasses: about 540 dp tall on any panel (the plan, 4.2).
        val density = maxOf(2f, glassesHeightPx / 540f)
        val entry = surfaces[SpaceChromeAtlas.ID] ?: surfaces.create(SpaceChromeAtlas.ID, SpaceChromeAtlas.WIDTH, SpaceChromeAtlas.HEIGHT)
        return runCatching {
            val vd = context.getSystemService(DisplayManager::class.java).createVirtualDisplay(
                "XR Space controls", SpaceChromeAtlas.WIDTH, SpaceChromeAtlas.HEIGHT, (160 * density).roundToInt(), entry.surface, 0,
            )
            display = vd
            val o = Owner().also { owner = it }
            val p = Presentation(context, vd.display)
            p.window?.apply {
                setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
                setFormat(PixelFormat.TRANSLUCENT)
                clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            }
            val view = ComposeView(p.context).apply { setContent { Controls() } }
            p.setContentView(view)
            p.window?.decorView?.let { it.setViewTreeLifecycleOwner(o); it.setViewTreeSavedStateRegistryOwner(o) }
            p.show()
            presentation = p
            watchDock()
            true
        }.getOrElse { e ->
            log("XR Space: the controls could not be shown ($e)")
            release()
            false
        }
    }

    /** The space has [count] windows; head tracking runs or not. */
    fun update(count: Int, tracking: Boolean) {
        windowCount = count
        this.tracking = tracking
    }

    /** Shows [text] in the status line for a few seconds ("Close a window first"). */
    fun notice(text: UiText) {
        notice = text
        scene.statusNotice = true
        noticeJob?.cancel()
        noticeJob = scope?.launch { kotlinx.coroutines.delay(NOTICE_MS); notice = null; scene.statusNotice = false }
    }

    /** The app's language changed: the texts that show are drawn again, in the new one. */
    fun languageChanged() { language++ }

    fun release() {
        noticeJob = null; notice = null; scene.statusNotice = false
        scope?.cancel(); scope = null
        presentation?.let { runCatching { it.dismiss() } }; presentation = null
        owner?.destroy(); owner = null
        display?.release(); display = null
        surfaces.release(SpaceChromeAtlas.ID)
    }

    /** The dock follows Glasses Home's favourites, in the order of the app list. */
    private fun watchDock() {
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main).also { scope = it }
        s.launch {
            chips.collect { list ->
                val loaded = withContext(Dispatchers.IO) {
                    list.associate { c ->
                        val icon = c.packageName?.let { p ->
                            icons.getOrPut(p) {
                                java.util.Optional.ofNullable(
                                    runCatching { context.packageManager.getApplicationIcon(p).toBitmap(MARKER_ICON_PX, MARKER_ICON_PX).asImageBitmap() }.getOrNull(),
                                )
                            }.orElse(null)
                        }
                        c.id to MarkerIcon(c.id, icon, c.moonlight)
                    }
                }
                markers = SpaceChromeAtlas.markerSlots(markers.map { it?.windowId }, list.map { it.id }).map { id -> id?.let { loaded[it] } }
            }
        }
        val layout = homeLayout() ?: return
        s.launch {
            combine(layout, AppCatalog.version) { l, _ -> l }.collect { l ->
                val apps = withContext(Dispatchers.IO) { runCatching { AppCatalog.load(context) }.getOrDefault(emptyList()) }
                dock = apps.filter { it.component.flattenToString() in l.favourites }.take(MAX_DOCK_APPS)
            }
        }
    }

    /**
     * A text in the app's language. Read from the app's own resources, not from those of this display's
     * context (`stringResource`): Android does not promise to tell this window of a new language.
     */
    private fun words(@StringRes id: Int, vararg args: Any): String = language.let { context.getString(id, *args) }

    @Composable
    private fun Controls() {
        Box(Modifier.fillMaxSize()) {
            Part(SpaceChromeAtlas.STATUS, Alignment.CenterStart) { StatusLine() }
            Part(SpaceChromeAtlas.BAR, Alignment.Center) { HandleBar() }
            Part(SpaceChromeAtlas.BAR_PORTRAIT, Alignment.Center) { HandleBar() }
            Part(SpaceChromeAtlas.DOCK, Alignment.Center) { Dock() }
            Part(SpaceChromeAtlas.BAR_LEFT, Alignment.Center) { HandleBar(note = words(R.string.space_app_left)) }
            Part(SpaceChromeAtlas.CLOSE_MENU, Alignment.Center) { CloseMenu() }
            Part(SpaceChromeAtlas.RESIZE, Alignment.Center) { ResizeMarker() }
            Part(SpaceChromeAtlas.HINT, Alignment.Center) { Hint() }
            Part(SpaceChromeAtlas.ARROW, Alignment.Center) { MarkerArrow() }
            markers.forEachIndexed { i, m -> if (m != null) Part(SpaceChromeAtlas.MARKERS[i], Alignment.Center) { Marker(m) } }
        }
        // The renderer draws a window's marker from its slot once it is composed here.
        val slots = buildMap { markers.forEachIndexed { i, m -> if (m != null) put(m.windowId, i) } }
        SideEffect { scene.markerSlots = slots }
    }

    /** A window out of view (#151): its app's icon in a raised circle, as the dock shows apps. */
    @Composable
    private fun Marker(m: MarkerIcon) {
        Box(
            Modifier.fillMaxSize().clip(CircleShape).background(Xr.SurfaceHi).border(px(2), Xr.Border, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            when {
                m.icon != null -> Image(m.icon, null, Modifier.size(px(MARKER_ICON_PX)).clip(CircleShape))
                m.moonlight -> Icon(Icons.Filled.SportsEsports, words(R.string.moonlight_name), Modifier.size(px(34)), tint = Xr.Accent)
                else -> Icon(Icons.Filled.Apps, words(R.string.home_apps), Modifier.size(px(34)), tint = Xr.TextMuted)
            }
        }
    }

    /** The arrow beside a marker, pointing right: the renderer turns it toward the window. */
    @Composable
    private fun MarkerArrow() {
        Box(Modifier.fillMaxSize().clip(CircleShape).background(Xr.Bg), contentAlignment = Alignment.Center) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(px(26)), tint = Xr.Accent)
        }
    }

    /** In an empty space (#151): how to open a window. On a pill of the background colour, as the status line. */
    @Composable
    private fun Hint() {
        Box(Modifier.clip(CircleShape).background(Xr.Bg).padding(horizontal = px(20), vertical = px(6))) {
            Text(words(R.string.space_hint), color = Xr.TextMuted, fontSize = textPx(22), maxLines = 1)
        }
    }

    @Composable
    private fun Part(part: Part, alignment: Alignment, content: @Composable BoxScope.() -> Unit) {
        Box(
            Modifier.offset { IntOffset(part.x, part.y) }.size(px(part.width), px(part.height)),
            contentAlignment = alignment, content = content,
        )
    }

    /** On a pill of the background colour: it stays readable over a light window. */
    @Composable
    private fun StatusLine() {
        Row(
            Modifier.onSizeChanged { scene.statusWidthPx = it.width.toFloat() }
                .clip(CircleShape).background(Xr.Bg).padding(horizontal = px(14), vertical = px(4)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusDot(if (tracking) Xr.Good else Xr.TextFaint, px(9))
            Spacer(Modifier.width(px(10)))
            val says = notice?.let { language.let { _ -> it.text(context) } }
                ?: if (windowCount == 0) words(R.string.space_no_windows)
                else language.let { context.resources.getQuantityString(R.plurals.space_windows, windowCount, windowCount) }
            Text(
                words(if (tracking) R.string.space_status_tracking else R.string.space_status_not_tracking, says),
                color = if (notice != null) Xr.Warn else Xr.TextDim, fontSize = textPx(20), maxLines = 1,
            )
        }
    }

    /**
     * Back on the left, the grab bar in the middle, Rotate and Close on the right (the plan, 4.2).
     * With a [note], the note in place of the grab bar.
     */
    @Composable
    private fun HandleBar(note: String? = null) {
        Box(
            Modifier.fillMaxSize().clip(RoundedCornerShape(px(32))).background(Xr.SurfaceHi)
                .border(px(1), Xr.Border, RoundedCornerShape(px(32))),
        ) {
            Row(Modifier.fillMaxSize().padding(horizontal = px(SpaceChromeAtlas.BAR_PAD_PX)), verticalAlignment = Alignment.CenterVertically) {
                Handle(Icons.AutoMirrored.Filled.KeyboardArrowLeft, words(R.string.common_back), Xr.TextMuted)
                Spacer(Modifier.weight(1f))
                Handle(Icons.Filled.ScreenRotation, words(R.string.space_rotate), Xr.TextMuted)
                Spacer(Modifier.width(px(SpaceChromeAtlas.HANDLE_GAP_PX)))
                Handle(Icons.Filled.Close, words(R.string.common_close), Xr.Bad)
            }
            if (note != null) Text(note, Modifier.align(Alignment.Center), color = Xr.Warn, fontSize = textPx(22), maxLines = 1)
            else Box(Modifier.align(Alignment.Center).size(px(300), px(8)).clip(CircleShape).background(Xr.Accent))
        }
    }

    /** The two ways a window closes (the plan, 5.6): its app to the phone, or the app stopped. */
    @Composable
    private fun CloseMenu() {
        val shape = RoundedCornerShape(px(32))
        Row(
            Modifier.fillMaxSize().clip(shape).background(Xr.SurfaceHi).border(px(1), Xr.Border, shape).padding(px(8)),
            horizontalArrangement = Arrangement.spacedBy(px(8)), verticalAlignment = Alignment.CenterVertically,
        ) {
            listOf(words(R.string.space_move_to_phone) to Xr.TextMuted, words(R.string.space_close_app) to Xr.Bad).forEach { (label, tint) ->
                Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(px(24))).background(Xr.Bg), contentAlignment = Alignment.Center) {
                    Text(label, color = tint, fontSize = textPx(20), maxLines = 1)
                }
            }
        }
    }

    /** An L on the bottom-right corner, in the accent colour; mirrored for the other corners. */
    @Composable
    private fun ResizeMarker() {
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.align(Alignment.BottomEnd).size(px(6), px(40)).clip(CircleShape).background(Xr.Accent))
            Box(Modifier.align(Alignment.BottomEnd).size(px(40), px(6)).clip(CircleShape).background(Xr.Accent))
        }
    }

    @Composable
    private fun Handle(icon: ImageVector, description: String, tint: Color) {
        Box(Modifier.size(px(SpaceChromeAtlas.HANDLE_PX)).clip(CircleShape).background(Xr.Bg), contentAlignment = Alignment.Center) {
            Icon(icon, description, Modifier.size(px(26)), tint = tint)
        }
    }

    /** Up to 6 favourites and Moonlight (#132), a separator, then "+" (all apps) and Recenter (2A). */
    @Composable
    private fun Dock() {
        val shape = RoundedCornerShape(px(30))
        Row(
            Modifier.clip(shape).background(Xr.Surface).border(px(1), Xr.Line, shape)
                .padding(horizontal = px(SpaceChromeAtlas.DOCK_PAD_PX), vertical = px(SpaceChromeAtlas.DOCK_PAD_Y_PX)),
            horizontalArrangement = Arrangement.spacedBy(px(SpaceChromeAtlas.DOCK_GAP_PX)), verticalAlignment = Alignment.CenterVertically,
        ) {
            dock.forEach { app ->
                Image(app.icon, app.label, Modifier.size(px(SpaceChromeAtlas.DOCK_BUTTON_PX)).clip(RoundedCornerShape(px(20))))
            }
            // Moonlight, as Glasses Home's row shows it: the accent, with the game controller.
            Box(Modifier.size(px(SpaceChromeAtlas.DOCK_BUTTON_PX)).clip(RoundedCornerShape(px(20))).background(Xr.Accent), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.SportsEsports, words(R.string.moonlight_name), Modifier.size(px(40)), tint = Xr.OnAccent)
            }
            Box(Modifier.size(px(SpaceChromeAtlas.DOCK_SEPARATOR_PX), px(56)).background(Xr.Border))
            // In the atlas' order: the pointer finds each button by its place there.
            SpaceChromeAtlas.DOCK_BUTTONS.forEach { item ->
                when (item) {
                    SpaceChromeAtlas.DockItem.Add -> DockButton(Icons.Filled.Add, words(R.string.space_all_apps), Xr.Accent)
                    SpaceChromeAtlas.DockItem.Recenter -> DockButton(Icons.Filled.CenterFocusStrong, words(R.string.glasses_recenter), Xr.TextMuted)
                    is SpaceChromeAtlas.DockItem.App, SpaceChromeAtlas.DockItem.Moonlight -> Unit
                }
            }
        }
    }

    @Composable
    private fun DockButton(icon: ImageVector, description: String, tint: Color) {
        val shape = RoundedCornerShape(px(20))
        Box(
            Modifier.size(px(SpaceChromeAtlas.DOCK_BUTTON_PX)).clip(shape).background(Xr.Bg).border(px(2), Xr.Border, shape),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, description, Modifier.size(px(32)), tint = tint) }
    }

    /** Sizes are written in pixels of the glasses, as in the mockup. */
    @Composable
    private fun px(n: Int): Dp = with(LocalDensity.current) { n.toDp() }

    @Composable
    private fun textPx(n: Int): TextUnit = with(LocalDensity.current) { (n / density / fontScale).sp }

    /** A lifecycle for Compose outside an activity: resumed from creation until [destroy]. */
    private class Owner : LifecycleOwner, SavedStateRegistryOwner {
        private val registry = LifecycleRegistry(this)
        private val saved = SavedStateRegistryController.create(this)
        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry

        init {
            saved.performRestore(null as Bundle?)
            registry.currentState = Lifecycle.State.RESUMED
        }

        fun destroy() { registry.currentState = Lifecycle.State.DESTROYED }
    }

    private companion object {
        const val MAX_DOCK_APPS = 6
        const val MARKER_ICON_PX = 44
        const val NOTICE_MS = 4_000L
    }
}
