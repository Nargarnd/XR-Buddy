package dev.nargarnd.xrbuddy.home

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.lifecycleScope
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.XrBuddyApp
import androidx.compose.material.icons.filled.ViewInAr
import dev.nargarnd.xrbuddy.space.SpaceEntryState
import dev.nargarnd.xrbuddy.space.SpaceRules
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nargarnd.xrbuddy.text.ResourceTexts
import dev.nargarnd.xrbuddy.ui.theme.LaunchRow
import dev.nargarnd.xrbuddy.ui.theme.LaunchStack
import dev.nargarnd.xrbuddy.glasses.Canvas
import dev.nargarnd.xrbuddy.session.AppLauncher
import dev.nargarnd.xrbuddy.session.SessionManager
import dev.nargarnd.xrbuddy.session.TaskLister
import dev.nargarnd.xrbuddy.ui.dofName
import dev.nargarnd.xrbuddy.ui.theme.PrimaryButton
import dev.nargarnd.xrbuddy.ui.theme.SectionLabel
import dev.nargarnd.xrbuddy.ui.theme.Xr
import dev.nargarnd.xrbuddy.ui.theme.hudFrame
import dev.nargarnd.xrbuddy.ui.theme.LocalHudLook
import dev.nargarnd.xrbuddy.ui.theme.glassesViewWidth
import dev.nargarnd.xrbuddy.ui.theme.XrTheme
import dev.nargarnd.xrbuddy.util.text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Date
import dev.nargarnd.xrbuddy.session.PhoneProfile
import dev.nargarnd.xrbuddy.ui.theme.XrType
import dev.nargarnd.xrbuddy.ui.theme.consumeTaps
import dev.nargarnd.xrbuddy.tour.Tours
import androidx.compose.ui.semantics.Role

/**
 * The launcher shown on the glasses display. It must stay resident as the root task of that
 * display: without a task there, HyperOS falls back to mirroring the phone.
 *
 * Layout ("Calm cockpit", docs/design/CockpitHome.dc.html): clock, mode readout and running list
 * on the left; search and a six-column grid on the right. Sizes are the artboard's pixels at the
 * glasses' 240 dpi (1 px = 2/3 dp).
 *
 * Above the grid, up to one row of favourites stays pinned; folders come first in the grid and their
 * apps show only inside them ([HomeLayout]). Long-press a tile (hold a finger still on the trackpad)
 * for its menu; folder names are typed with the trackpad keyboard.
 */
class GlassesHomeActivity : ComponentActivity() {

    /** True while the large "running apps" panel is shown (opened by the Recents button). */
    private val showRunningPanel = mutableStateOf(false)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_SHOW_RUNNING, false)) showRunningPanel.value = true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = XrBuddyApp.from(this)
        val displayId = display.displayId
        // The display the session asked for: a phone whose glasses display refuses apps opens Glasses
        // Home on its own display, without an error (#197). The session decides what that means.
        val asked = intent.getIntExtra(EXTRA_DISPLAY, android.view.Display.INVALID_DISPLAY)
        // A test's refusal is used up by the next Glasses Home, also by one that really opened on the phone.
        val simulated = app.session.takeSimulatedHomeRefusal() && displayId != android.view.Display.DEFAULT_DISPLAY
        if (displayId == android.view.Display.DEFAULT_DISPLAY || simulated) {
            // Tasks migrate to the phone when the glasses unplug; never live there.
            if (simulated) app.log.log("Glasses Home on display $displayId acts as if it opened on the phone's display (diag home:simulate-refused); closing")
            else app.log.log("Glasses Home landed on the phone display; closing")
            refused = true
            if (asked != android.view.Display.INVALID_DISPLAY) app.session.onHomeLanded(asked, android.view.Display.DEFAULT_DISPLAY)
            finishAndRemoveTask()
            return
        }
        if (asked != android.view.Display.INVALID_DISPLAY && asked != displayId) app.session.onHomeLanded(asked, displayId)
        current = this
        app.log.log("Glasses Home created on display $displayId")
        showRunningPanel.value = intent.getBooleanExtra(EXTRA_SHOW_RUNNING, false)
        // Back closes the running panel if open; otherwise it is swallowed (predictive-back aware):
        // a finished home means the glasses mirror the phone.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { showRunningPanel.value = false }
        })

        setContent {
            XrTheme {
                HomeScreen(
                    displayId = displayId,
                    showRunningPanel = showRunningPanel,
                    onLaunch = { component, label ->
                        lifecycleScope.launch(Dispatchers.IO) {
                            val shell = app.shell.service
                            if (shell == null) {
                                app.log.log("Cannot launch $label: shell service not bound")
                            } else {
                                val out = app.session.launcher.launch(shell, component, displayId)
                                app.log.log("Launch $label on $displayId: ${AppLauncher.summary(out)}")
                            }
                        }
                    },
                    onClose = { pkg ->
                        lifecycleScope.launch(Dispatchers.IO) {
                            app.shell.call("Could not close $pkg") { it.exec("am force-stop $pkg") }?.let { app.log.log("Closed $pkg") }
                            TaskLister.changed()
                        }
                    },
                    onMoonlight = {
                        // Our built-in Moonlight (moonlight/MoonlightActivity), on this display. A task left by
                        // a window of XR Space that outlived the app's process opens the library new here.
                        startActivity(
                            android.content.Intent(this, dev.nargarnd.xrbuddy.moonlight.MoonlightActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                            android.app.ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle(),
                        )
                    },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (display.displayId == android.view.Display.DEFAULT_DISPLAY) finishAndRemoveTask()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (current === this) current = null
        // Whatever closed us, the session wants a resident home on the glasses. Not after a refusal:
        // the session decides then (a relaunch would open it on the phone again).
        if (!refused) XrBuddyApp.from(this).session.onHomeDestroyed(display.displayId)
    }

    /** Closed in [onCreate] because it opened on the phone's display (or acts as if, in a test). */
    private var refused = false

    companion object {
        const val EXTRA_SHOW_RUNNING = "dev.nargarnd.xrbuddy.SHOW_RUNNING"
        /** The display Glasses Home was started on ([AppLauncher.launchHome]). */
        const val EXTRA_DISPLAY = "dev.nargarnd.xrbuddy.HOME_DISPLAY"
        /** The live instance, so the session can close it when the glasses go away. */
        @Volatile var current: GlassesHomeActivity? = null
    }
}

/** Running apps are read again at least this often while Home is in front: #8. */
private const val RUNNING_SAFETY_TICK_MS = 45_000L

/** The second read after Home comes to the front, once a task that just finished is gone. */
private const val RUNNING_SETTLE_MS = 1_500L

private data class RunningEntry(val task: TaskLister.RunningTask, val label: String, val icon: ImageBitmap, val launch: ComponentName)

/**
 * Glasses Home's screen. As XR Space's app picker ([picker], `SpaceHomeActivity`), a tap on an app
 * goes to [onLaunch] the same way, and the parts that act on the display (Moonlight, running apps)
 * are left out.
 */
@Composable
internal fun HomeScreen(
    displayId: Int,
    showRunningPanel: MutableState<Boolean>,
    onLaunch: (ComponentName, String) -> Unit,
    onMoonlight: () -> Unit,
    onClose: (String) -> Unit,
    picker: Boolean = false,
) {
    val app = XrBuddyApp.from(LocalContext.current)
    val session by app.session.state.collectAsState()
    val settings by app.session.settings.collectAsState()
    val hud = SessionManager.hudLook(settings, session, displayId)
    CompositionLocalProvider(LocalHudLook provides hud) {
        HomeContent(displayId, showRunningPanel, onLaunch, onMoonlight, onClose, picker)
    }
}

@Composable
private fun HomeContent(
    displayId: Int,
    showRunningPanel: MutableState<Boolean>,
    onLaunch: (ComponentName, String) -> Unit,
    onMoonlight: () -> Unit,
    onClose: (String) -> Unit,
    picker: Boolean,
) {
    val context = LocalContext.current
    val app = XrBuddyApp.from(context)
    // Reloads when a package is installed or removed during the session.
    val catalogVersion by AppCatalog.version.collectAsState()
    val apps by produceState<List<AppEntry>>(emptyList(), catalogVersion) {
        value = withContext(Dispatchers.IO) { AppCatalog.load(context) }
    }
    val byPackage = remember(apps) { apps.groupBy { it.component.packageName } }
    var query by remember { mutableStateOf("") }
    val locales = LocalConfiguration.current.locales
    val clock by produceState(initialValue = "" to "", locales) {
        while (true) {
            val locale = HomeClock.locale(ResourceTexts(context.resources).locale, HomeClock.phoneLocales(context)[0])
            val now = Date()
            value = HomeClock.time(context, locale, now) to HomeClock.date(locale, now)
            // Wake just after the next minute boundary instead of polling.
            delay(60_000 - now.time % 60_000 + 50)
        }
    }
    val glasses by app.glasses.state.collectAsState()
    val display by app.displays.display.collectAsState()
    val session by app.session.state.collectAsState()
    val settings by app.session.settings.collectAsState()
    // Running apps on this display. Each read is an `am stack list` through the shell (~130 ms, a
    // system_server dump), and while Home is in front the tasks change almost only through XR Buddy
    // itself: read them when Home comes to the front, when XR Buddy launches or closes an app, and
    // on a slow safety tick for an app that ends by itself. Never while Home is in the background.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val running by produceState<List<RunningEntry>>(emptyList(), apps) {
        val exclude = PhoneProfile.notRunningApps(context)
        val kicks = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
        // On coming to the front, and again a moment later: an app that finished itself to show Home
        // is still listed while Android destroys its activity, after Home is already resumed.
        launch {
            lifecycle.currentStateFlow.collectLatest {
                if (it != androidx.lifecycle.Lifecycle.State.RESUMED) return@collectLatest
                kicks.trySend(Unit)
                delay(RUNNING_SETTLE_MS)
                kicks.trySend(Unit)
            }
        }
        launch { TaskLister.changes.collect { kicks.trySend(Unit) } }
        while (true) {
            withTimeoutOrNull(RUNNING_SAFETY_TICK_MS) { kicks.receive() }
            val shell = app.shell.service
            val resumed = lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
            if (shell != null && apps.isNotEmpty() && resumed && !picker) {
                value = withContext(Dispatchers.IO) {
                    runCatching {
                        TaskLister.runningOnDisplay(shell, displayId, exclude).map { t ->
                            val entry = byPackage[t.packageName]?.firstOrNull()
                            val pm = context.packageManager
                            val label = entry?.label ?: runCatching {
                                pm.getApplicationLabel(pm.getApplicationInfo(t.packageName, 0)).toString()
                            }.getOrDefault(t.packageName)
                            val icon = entry?.icon ?: runCatching {
                                pm.getApplicationIcon(t.packageName).toBitmap(128, 128).asImageBitmap()
                            }.getOrElse { apps.first().icon }
                            RunningEntry(t, label, icon, entry?.component ?: t.component)
                        }.also { if (dev.nargarnd.xrbuddy.BuildConfig.DEBUG) app.log.log("Home: running apps read: ${it.size} on display $displayId") }
                    }.getOrDefault(value)
                }
            }
        }
    }
    val layoutStore = app.homeLayout
    val layout by layoutStore.layout.collectAsState()
    // Forget favourites and folder entries of apps that were uninstalled.
    LaunchedEffect(apps) { if (apps.isNotEmpty()) layoutStore.prune(apps.mapTo(mutableSetOf()) { it.key }) }
    val byKey = remember(apps) { apps.associateBy { it.key } }
    val favourites = remember(apps, layout) { apps.filter { it.key in layout.favourites } }
    // Searching looks through every app, folders included; otherwise folders first, then loose apps.
    val gridItems: List<GridItem> = remember(apps, layout, query) {
        if (query.isNotBlank()) {
            apps.filter { it.label.contains(query, ignoreCase = true) }.map { GridItem.App(it) }
        } else {
            val folders = layout.folders.map { f -> f to f.apps.mapNotNull { byKey[it] } }
                .filter { it.second.isNotEmpty() }
                .sortedBy { it.first.name.lowercase() }
                .map { (f, entries) -> GridItem.Folder(f, entries) }
            val inFolders = layout.folders.flatMapTo(mutableSetOf()) { it.apps }
            folders + apps.filter { it.key !in inFolders }.map { GridItem.App(it) }
        }
    }
    var menuApp by remember { mutableStateOf<AppEntry?>(null) }
    var menuFolder by remember { mutableStateOf<AppFolder?>(null) }
    var openFolderId by remember { mutableStateOf<String?>(null) }
    var naming by remember { mutableStateOf<NameRequest?>(null) }
    val openFolder = gridItems.firstOrNull { it is GridItem.Folder && it.folder.id == openFolderId } as? GridItem.Folder
    val tileMenu: (AppEntry) -> Unit = { menuApp = it }
    // The coach card of the first session (#152): not in XR Space's app picker.
    val tourPrefs by app.tours.state.collectAsState()
    val coach = !picker && Tours.homeCoachPending(tourPrefs)
    val coachSeen = remember(app) {
        { if (Tours.homeCoachPending(app.tours.state.value)) { app.tours.markSeen(listOf(Tours.HOME_COACH)); app.log.log("Tour: home.coach seen") } }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Xr.Bg).then(if (coach) Modifier.closeOnFirstPress(coachSeen) else Modifier)) {
        // On the Wide canvas the layout keeps the Standard view's width, in the centre where the
        // user looks; the sides stay black, which is see-through on the glasses (#148).
        // Only on the Wide canvas: the 3D SBS canvas is as wide, but it is two eyes, not one view.
        val viewWidth = if (Canvas.of(glasses.displayMode) == Canvas.UltraWide) glassesViewWidth(maxWidth, maxHeight) else maxWidth
        val screenWidth = maxWidth
        // XR Space's app picker (#150): a layout for its window, with no clock and full app names.
        if (picker) CompositionLocalProvider(LocalTileLines provides 2) {
            Column(Modifier.fillMaxSize().padding(horizontal = PICKER_PAD, vertical = 28.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    Text(stringResource(R.string.home_picker_hint), Modifier.weight(1f), color = Xr.TextDim, fontSize = XrType.TitleSmall)
                    // Up to Glasses Home's width; narrower when the window is (fill = false lets the cap hold).
                    SearchField(query, onChange = { query = it }, modifier = Modifier.weight(1f, fill = false).widthIn(max = 373.dp))
                }
                if (apps.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(stringResource(R.string.home_loading), color = Xr.TextDim) }
                } else {
                    // As many columns as tiles of PICKER_TILE fit: the window's size and Text size vary.
                    val columns = pickerColumns((screenWidth - PICKER_PAD * 2).value)
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(columns),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(PICKER_GAP),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        if (favourites.isNotEmpty()) {
                            item(key = "favourites", span = { GridItemSpan(maxLineSpan) }) { SectionLabel(stringResource(R.string.home_favourites)) }
                            items(favourites, key = { "fav:" + it.key }) { e -> AppTile(e, onLongClick = { tileMenu(e) }) { onLaunch(e.component, e.label) } }
                            item(key = "apps", span = { GridItemSpan(maxLineSpan) }) { SectionLabel(stringResource(R.string.home_apps), Modifier.padding(top = 8.dp)) }
                        }
                        items(gridItems, key = { it.key }) { item ->
                            when (item) {
                                is GridItem.App -> AppTile(item.entry, onLongClick = { tileMenu(item.entry) }) { onLaunch(item.entry.component, item.entry.label) }
                                is GridItem.Folder -> FolderTile(item.folder, item.entries, onLongClick = { menuFolder = item.folder }) { openFolderId = item.folder.id }
                            }
                        }
                    }
                }
            }
        } else Row(
            Modifier.align(Alignment.Center).width(viewWidth).fillMaxHeight().padding(horizontal = 64.dp, vertical = 56.dp),
            horizontalArrangement = Arrangement.spacedBy(64.dp),
        ) {
            // ---- left column: clock, readout, Moonlight, running
            Column(Modifier.width(347.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(28.dp)) {
                Column {
                    Text(clock.first, color = Xr.Text, fontSize = XrType.Clock, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.04).em, lineHeight = 88.sp)
                    Text(clock.second, color = Xr.TextDim, fontSize = XrType.TitleSmall, modifier = Modifier.padding(top = 6.dp))
                    val dof = dofName(glasses.dof)
                    // On the 3D desktop / HUD this screen lives on the virtual display: name the mode
                    // instead of the physical canvas, and give the virtual display's own size.
                    val virtual = (session as? SessionManager.State.Active)?.let { it.desktop3d && it.workDisplayId == displayId } == true
                    val mode = if (virtual) app.session.displayMode(settings, Canvas.of(glasses.displayMode)).label
                    else Canvas.of(glasses.displayMode)?.takeIf { it != Canvas.Standard }?.userLabel
                    val size = if (virtual) context.resources.displayMetrics.let { "${it.widthPixels} × ${it.heightPixels}" }
                    else display?.let { "${it.width} × ${it.height}" }
                    val readout = listOfNotNull(
                        dof.ifEmpty { null },
                        mode,
                        size,
                        runCatching { context.display.refreshRate.toInt() }.getOrNull()?.let { "$it Hz" },
                    ).joinToString(" · ")
                    // One line in every mode, readable on the glasses (#148); two only at a large font size.
                    if (readout.isNotEmpty()) Text(
                        readout, color = Xr.TextDim, fontSize = XrType.Small, fontFamily = XrType.Readout, maxLines = 2,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp),
                    )
                }
                LaunchStack {
                    // Mockup 1C: Moonlight over the XR Space entry.
                    LaunchRow(stringResource(R.string.home_moonlight), Icons.Filled.SportsEsports, primary = true, onClick = onMoonlight)
                    SpaceEntryRow(app)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionLabel(stringResource(R.string.home_running))
                    if (running.isEmpty()) {
                        Text(stringResource(R.string.home_running_none), color = Xr.TextFaint, fontSize = XrType.BodyLarge, modifier = Modifier.padding(top = 6.dp))
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(running, key = { it.task.taskId }) { r ->
                                RunningRow(r, onOpen = { onLaunch(r.launch, r.label) }, onClose = { onClose(r.task.packageName) })
                            }
                        }
                    }
                }
            }

            // ---- right column: search + grid
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(28.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    SearchField(query, onChange = { query = it }, modifier = Modifier.width(373.dp))
                }
                if (apps.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(stringResource(R.string.home_loading), color = Xr.TextDim) }
                } else {
                    if (favourites.isNotEmpty()) {
                        // Pinned: stays put while the grid below scrolls. Same six columns as the grid.
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SectionLabel(stringResource(R.string.home_favourites))
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                for (i in 0 until HomeLayout.MAX_FAVOURITES) {
                                    Box(Modifier.weight(1f)) {
                                        favourites.getOrNull(i)?.let { e ->
                                            AppTile(e, onLongClick = { tileMenu(e) }) { onLaunch(e.component, e.label) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (favourites.isNotEmpty()) SectionLabel(stringResource(R.string.home_apps))
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(6),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            items(gridItems, key = { it.key }) { item ->
                                when (item) {
                                    is GridItem.App -> AppTile(item.entry, onLongClick = { tileMenu(item.entry) }) {
                                        onLaunch(item.entry.component, item.entry.label)
                                    }
                                    is GridItem.Folder -> FolderTile(item.folder, item.entries, onLongClick = { menuFolder = item.folder }) {
                                        openFolderId = item.folder.id
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (coach) HomeCoach(
            Modifier.align(Alignment.TopStart).padding(start = coachStart(maxWidth.value, viewWidth.value).dp, top = maxHeight / 2 + COACH_BELOW_POINTER),
        ) {
            app.log.log("Tour: home shows ${Tours.HOME_COACH}")
        }
        if (showRunningPanel.value) {
            RunningPanel(
                running = running,
                onOpen = { r -> showRunningPanel.value = false; onLaunch(r.launch, r.label) },
                onClose = { r -> onClose(r.task.packageName) },
                onDismiss = { showRunningPanel.value = false },
            )
        }
        openFolder?.let { f ->
            BackHandler { openFolderId = null }
            // In the picker, a folder's names take two lines and its columns follow the window (#150).
            CompositionLocalProvider(LocalTileLines provides if (picker) 2 else 1) {
                FolderPanel(
                    f.folder, f.entries, adaptive = picker,
                    onOpen = { e -> openFolderId = null; onLaunch(e.component, e.label) },
                    onLongClick = tileMenu,
                    onDismiss = { openFolderId = null },
                )
            }
        }
        menuApp?.let { e ->
            BackHandler { menuApp = null }
            AppMenu(
                e, layout,
                onDismiss = { menuApp = null },
                onToggleFavourite = { layoutStore.toggleFavourite(e.key); menuApp = null },
                onMoveTo = { f -> layoutStore.moveToFolder(e.key, f.id); menuApp = null },
                onNewFolder = { naming = NameRequest.NewFolder(e); menuApp = null },
                onRemoveFromFolder = { layoutStore.removeFromFolder(e.key); menuApp = null },
            )
        }
        menuFolder?.let { f ->
            BackHandler { menuFolder = null }
            FolderMenu(
                f,
                onDismiss = { menuFolder = null },
                onRename = { naming = NameRequest.Rename(f); menuFolder = null },
                onDelete = { layoutStore.deleteFolder(f.id); if (openFolderId == f.id) openFolderId = null; menuFolder = null },
            )
        }
        naming?.let { req ->
            BackHandler { naming = null }
            NameDialog(
                title = if (req is NameRequest.Rename) stringResource(R.string.home_folder_rename) else stringResource(R.string.home_folder_new),
                initial = (req as? NameRequest.Rename)?.folder?.name.orEmpty(),
                onDismiss = { naming = null },
                onDone = { name ->
                    when (req) {
                        is NameRequest.NewFolder -> layoutStore.newFolder(name, req.app.key)
                        is NameRequest.Rename -> layoutStore.renameFolder(req.folder.id, name)
                    }
                    naming = null
                },
            )
        }
    }
}

/**
 * Glasses Home's XR Space entry (mockup 1C): Ready (with the windows the last space had), why it
 * can't open (greyed), or Running (a tap brings the space back in front). The state is read again
 * every couple of seconds while Home shows, and at once when the session changes.
 */
@Composable
private fun SpaceEntryRow(app: XrBuddyApp) {
    val session by app.session.state.collectAsState()
    val settings by app.session.space.settings.collectAsState()
    var entry by remember { mutableStateOf(app.session.spaceEntry()) }
    // Only while Home is on screen, as the running apps are read.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(session, settings) {
        lifecycle.currentStateFlow.collectLatest { state ->
            if (!state.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) return@collectLatest
            while (true) { entry = app.session.spaceEntry(); delay(SPACE_ENTRY_POLL_MS) }
        }
    }
    val caps by app.glasses.capabilities.collectAsStateWithLifecycle()
    val (status, color) = when (val e = entry) {
        is SpaceEntryState.Ready -> if (e.refused != null) e.refused.text() to Xr.Warn
            else if (caps.ownTrackingByHand) stringResource(R.string.xreal_follow) to Xr.Warn
            else {
                // A model whose head tracking follows VITURE's library but that nobody checked yet (#116).
                val unverified = caps.hostImu && !caps.hostImuVerified
                SpaceRules.readyStatus(e.lastWindows, unverified).text() to if (unverified) Xr.Warn else Xr.Good
            }
        is SpaceEntryState.Unavailable -> e.reason.text() to Xr.TextDim
        // Only the mode is in the way: the row does both steps (#147).
        is SpaceEntryState.ViaStandard -> stringResource(R.string.home_space_via_standard) to Xr.Accent
        is SpaceEntryState.Running -> pluralStringResource(R.plurals.home_space_running, e.windows, e.windows) to Xr.Accent
    }
    LaunchRow(
        stringResource(R.string.common_xr_space), Icons.Filled.ViewInAr, status = status, statusColor = color,
        enabled = entry !is SpaceEntryState.Unavailable,
    ) { app.session.spaceEntryTapped() }
}

/** How often the XR Space entry reads its state while Home shows: some of its reasons have no event. */
private const val SPACE_ENTRY_POLL_MS = 2_000L

private val AppEntry.key: String get() = component.flattenToString()

private sealed interface GridItem {
    val key: String

    data class App(val entry: AppEntry) : GridItem {
        override val key get() = entry.key
    }

    data class Folder(val folder: AppFolder, val entries: List<AppEntry>) : GridItem {
        override val key get() = "folder:" + folder.id
    }
}

private sealed interface NameRequest {
    data class NewFolder(val app: AppEntry) : NameRequest
    data class Rename(val folder: AppFolder) : NameRequest
}

@Composable
private fun SearchField(value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.height(46.dp).clip(RoundedCornerShape(14.dp)).background(Xr.SurfaceHi).hudFrame(RoundedCornerShape(14.dp)).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(Icons.Filled.Search, null, Modifier.size(20.dp), tint = Xr.TextDim)
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text(stringResource(R.string.home_search), color = Xr.TextDim, fontSize = XrType.BodyLarge)
            BasicTextField(
                value = value, onValueChange = onChange, singleLine = true,
                textStyle = TextStyle(color = Xr.Text, fontSize = XrType.BodyLarge),
                cursorBrush = SolidColor(Xr.Accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (value.isNotEmpty()) {
            Box(Modifier.size(32.dp).clip(CircleShape).clickable(role = Role.Button) { onChange("") }, contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Close, stringResource(R.string.home_search_clear), Modifier.size(16.dp), tint = Xr.TextDim)
            }
        }
    }
}

@Composable
private fun RunningRow(r: RunningEntry, onOpen: () -> Unit, onClose: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(62.dp).clip(RoundedCornerShape(15.dp)).background(Xr.SurfaceHi).hudFrame(RoundedCornerShape(15.dp)).clickable(role = Role.Button, onClick = onOpen).padding(start = 14.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Image(bitmap = r.icon, contentDescription = r.label, modifier = Modifier.size(38.dp).clip(RoundedCornerShape(11.dp)))
        Text(r.label, Modifier.weight(1f), color = Xr.Text, fontSize = XrType.TitleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClose), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Close, stringResource(R.string.home_close_app, r.label), Modifier.size(20.dp), tint = Xr.TextMuted)
        }
    }
}

@Composable
private fun AppTile(entry: AppEntry, onLongClick: () -> Unit, onClick: () -> Unit) {
    Tile(entry.label, onLongClick, onClick) {
        Image(bitmap = entry.icon, contentDescription = entry.label, modifier = Modifier.size(69.dp).clip(RoundedCornerShape(19.dp)))
    }
}

/** A folder: up to four of its icons in a 2x2 block, and its name. */
@Composable
private fun FolderTile(folder: AppFolder, entries: List<AppEntry>, onLongClick: () -> Unit, onClick: () -> Unit) {
    Tile(folder.name, onLongClick, onClick) {
        Box(Modifier.size(69.dp).clip(RoundedCornerShape(19.dp)).background(Xr.SurfaceHi).padding(8.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                for (row in 0..1) Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    for (col in 0..1) {
                        val e = entries.getOrNull(row * 2 + col)
                        if (e != null) Image(bitmap = e.icon, contentDescription = null, modifier = Modifier.size(24.dp).clip(RoundedCornerShape(7.dp)))
                        else Spacer(Modifier.size(24.dp))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Tile(label: String, onLongClick: () -> Unit, onClick: () -> Unit, icon: @Composable () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .combinedClickable(role = Role.Button, onClick = onClick, onLongClick = onLongClick).padding(vertical = 10.dp, horizontal = 4.dp),
    ) {
        icon()
        Spacer(Modifier.height(9.dp))
        Text(
            // Regular in HUD mode: SemiBold labels came out heavier than the date line there.
            label, color = Xr.Text, fontSize = XrType.BodyLarge, fontWeight = if (LocalHudLook.current) FontWeight.Normal else FontWeight.SemiBold, maxLines = LocalTileLines.current,
            overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
        )
    }
}

/** Dimmed full-screen scrim; a tap outside [content] dismisses. */
@Composable
private fun Scrim(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(Xr.Scrim).clickable(role = Role.Button, onClickLabel = stringResource(R.string.common_close), onClick = onDismiss), contentAlignment = Alignment.Center) {
        // Taps on the card itself must not reach the scrim.
        Box(Modifier.padding(16.dp).consumeTaps()) { content() }
    }
}

@Composable
private fun Card(width: Dp, content: @Composable () -> Unit) {
    Column(
        // At most [width]; narrower in a small window of XR Space (#150).
        Modifier.widthIn(max = width).fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Xr.Surface).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

@Composable
private fun MenuRow(text: String, enabled: Boolean = true, icon: ImageVector? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(56.dp).clip(RoundedCornerShape(14.dp)).background(Xr.SurfaceHi)
            .clickable(role = Role.Button, enabled = enabled, onClick = onClick).padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(22.dp), tint = if (enabled) Xr.Accent else Xr.TextFaint)
        Text(text, color = if (enabled) Xr.Text else Xr.TextFaint, fontSize = XrType.TitleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun AppMenu(
    entry: AppEntry,
    layout: HomeLayout,
    onDismiss: () -> Unit,
    onToggleFavourite: () -> Unit,
    onMoveTo: (AppFolder) -> Unit,
    onNewFolder: () -> Unit,
    onRemoveFromFolder: () -> Unit,
) {
    var choosingFolder by remember { mutableStateOf(false) }
    val current = layout.folderOf(entry.key)
    Scrim(onDismiss) {
        Card(440.dp) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                Image(bitmap = entry.icon, contentDescription = null, modifier = Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)))
                Text(entry.label, color = Xr.Text, fontSize = XrType.Title, fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!choosingFolder) {
                val fav = entry.key in layout.favourites
                val full = !fav && layout.favourites.size >= HomeLayout.MAX_FAVOURITES
                MenuRow(
                    when {
                        fav -> stringResource(R.string.home_favourite_remove)
                        full -> stringResource(R.string.home_favourites_full, HomeLayout.MAX_FAVOURITES)
                        else -> stringResource(R.string.home_favourite_add)
                    },
                    enabled = !full, icon = Icons.Filled.Star, onClick = onToggleFavourite,
                )
                MenuRow(stringResource(R.string.home_move_to_folder), icon = Icons.Filled.Folder) { choosingFolder = true }
                if (current != null) MenuRow(stringResource(R.string.home_folder_take_out, current.name), icon = Icons.Filled.Close, onClick = onRemoveFromFolder)
            } else {
                SectionLabel(stringResource(R.string.home_move_to))
                val targets = layout.folders.filter { it.id != current?.id }.sortedBy { it.name.lowercase() }
                LazyColumn(Modifier.height(64.dp * minOf(5, targets.size + 1)), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(targets, key = { it.id }) { f -> MenuRow(f.name, icon = Icons.Filled.Folder) { onMoveTo(f) } }
                    item { MenuRow(stringResource(R.string.home_move_to_new), icon = Icons.Filled.Folder, onClick = onNewFolder) }
                }
            }
        }
    }
}

@Composable
private fun FolderMenu(folder: AppFolder, onDismiss: () -> Unit, onRename: () -> Unit, onDelete: () -> Unit) {
    Scrim(onDismiss) {
        Card(440.dp) {
            Text(folder.name, color = Xr.Text, fontSize = XrType.Title, fontWeight = FontWeight.ExtraBold, modifier = Modifier.padding(bottom = 8.dp))
            MenuRow(stringResource(R.string.common_rename), icon = Icons.Filled.Folder, onClick = onRename)
            MenuRow(stringResource(R.string.home_folder_delete), icon = Icons.Filled.Close, onClick = onDelete)
        }
    }
}

/** An open folder: its apps in the same tiles, over the home screen. */
@Composable
private fun FolderPanel(folder: AppFolder, entries: List<AppEntry>, adaptive: Boolean = false, onOpen: (AppEntry) -> Unit, onLongClick: (AppEntry) -> Unit, onDismiss: () -> Unit) {
    Scrim(onDismiss) {
        Card(820.dp) {
            Text(folder.name, color = Xr.Text, fontSize = XrType.Title, fontWeight = FontWeight.ExtraBold, modifier = Modifier.padding(bottom = 8.dp))
            LazyVerticalGrid(
                // Five on Glasses Home; in the picker, as many of its tiles as the card's width takes.
                columns = if (adaptive) GridCells.Adaptive(PICKER_TILE_DP.dp) else GridCells.Fixed(5),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = if (adaptive) Modifier.heightIn(max = 150.dp * 3) else Modifier.height(130.dp * minOf(3, (entries.size + 4) / 5)),
            ) {
                items(entries, key = { it.key }) { e -> AppTile(e, onLongClick = { onLongClick(e) }) { onOpen(e) } }
            }
        }
    }
}

/** Folder name, typed with the trackpad keyboard ("Type text") into the focused field. */
@Composable
private fun NameDialog(title: String, initial: String, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Scrim(onDismiss) {
        Card(520.dp) {
            Text(title, color = Xr.Text, fontSize = XrType.Title, fontWeight = FontWeight.ExtraBold)
            Text(stringResource(R.string.home_folder_type), color = Xr.TextDim, fontSize = XrType.Body)
            Box(
                Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(14.dp)).background(Xr.SurfaceHi).padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (name.isEmpty()) Text(stringResource(R.string.home_folder_name), color = Xr.TextDim, fontSize = XrType.TitleSmall)
                BasicTextField(
                    value = name, onValueChange = { name = it.take(30) }, singleLine = true,
                    textStyle = TextStyle(color = Xr.Text, fontSize = XrType.TitleSmall),
                    cursorBrush = SolidColor(Xr.Accent),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.weight(1f)) { MenuRow(stringResource(R.string.common_cancel), onClick = onDismiss) }
                Box(Modifier.weight(1f)) { MenuRow(stringResource(R.string.home_folder_save), enabled = name.isNotBlank()) { onDone(name.trim()) } }
            }
        }
    }
}

/** Large "running apps" view; the fallback when the overlay cannot be drawn. */
@Composable
private fun RunningPanel(
    running: List<RunningEntry>,
    onOpen: (RunningEntry) -> Unit,
    onClose: (RunningEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    Box(
        Modifier.fillMaxSize().background(Xr.Scrim).clickable(role = Role.Button, onClickLabel = stringResource(R.string.common_close), onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.overlay_running), color = Xr.Text, fontSize = XrType.Title, fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.height(24.dp))
            if (running.isEmpty()) {
                Text(stringResource(R.string.home_running_empty), color = Xr.TextDim)
            } else {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    items(running, key = { it.task.taskId }) { r ->
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.clip(RoundedCornerShape(20.dp)).background(Xr.SurfaceHi).clickable(role = Role.Button) { onOpen(r) }.padding(20.dp),
                        ) {
                            Image(bitmap = r.icon, contentDescription = r.label, modifier = Modifier.size(96.dp))
                            Spacer(Modifier.height(12.dp))
                            Text(r.label, color = Xr.Text, fontSize = XrType.BodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(8.dp))
                            Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button) { onClose(r) }, contentAlignment = Alignment.Center) {
                                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.home_close_app, r.label), tint = Xr.TextMuted)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Lines an app's label may take: one on Glasses Home, two in XR Space's app picker (#150). */
private val LocalTileLines = staticCompositionLocalOf { 1 }

/** The narrowest tile of the app picker: a 12-letter name fits on its two lines (#150). */
internal const val PICKER_TILE_DP = 120f
private val PICKER_GAP = 12.dp
private val PICKER_PAD = 32.dp

/** The app picker's columns in [widthDp] of grid: as many tiles of [PICKER_TILE_DP] as fit, at least two. */
internal fun pickerColumns(widthDp: Float): Int = ((widthDp + PICKER_GAP.value) / (PICKER_TILE_DP + PICKER_GAP.value)).toInt().coerceAtLeast(2)

/** The coach card's top under the pointer's start, the middle of the display (#152). */
private val COACH_BELOW_POINTER = 28.dp
