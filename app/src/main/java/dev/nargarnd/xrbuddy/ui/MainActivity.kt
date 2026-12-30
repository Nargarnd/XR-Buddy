package dev.nargarnd.xrbuddy.ui

import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.media.SbsSession
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import dev.nargarnd.xrbuddy.session.KeyAccessibilityService
import dev.nargarnd.xrbuddy.session.PeekLayout
import dev.nargarnd.xrbuddy.session.SessionManager
import dev.nargarnd.xrbuddy.shell.ShellClient
import dev.nargarnd.xrbuddy.ui.theme.ChevronRow
import dev.nargarnd.xrbuddy.ui.theme.HeroNumber
import dev.nargarnd.xrbuddy.ui.theme.PrimaryButton
import dev.nargarnd.xrbuddy.ui.theme.QuietButton
import dev.nargarnd.xrbuddy.ui.theme.SectionLabel
import dev.nargarnd.xrbuddy.ui.theme.StatusDot
import dev.nargarnd.xrbuddy.ui.theme.ValueSlider
import dev.nargarnd.xrbuddy.ui.theme.Xr
import dev.nargarnd.xrbuddy.ui.theme.XrCard
import dev.nargarnd.xrbuddy.ui.theme.XrTheme
import dev.nargarnd.xrbuddy.glasses.Viture
import dev.nargarnd.xrbuddy.ui.theme.AvailableWhen
import dev.nargarnd.xrbuddy.setup.SetupModel
import dev.nargarnd.xrbuddy.setup.SetupWizard
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import dev.nargarnd.xrbuddy.tour.TourHost
import dev.nargarnd.xrbuddy.tour.rememberTourState
import dev.nargarnd.xrbuddy.tour.tourAnchor
import dev.nargarnd.xrbuddy.util.text
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import dev.nargarnd.xrbuddy.ui.theme.XrType
import androidx.compose.ui.semantics.Role
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode

/** Phone-side control panel: one hero card answers "is it working, what next?"; everything else is a row away. */
class MainActivity : ComponentActivity() {

    /** A touch here says that the user is there: a black or dark picture on the glasses comes back (#235). */
    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        val protection = XrBuddyApp.from(this).session.protection
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> protection.touch(down = true)
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> protection.touch(down = false)
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = isTaskRoot
        // What is under this instance in its task: read only when it is not the root (#194).
        val task = if (root) null else runCatching {
            getSystemService(android.app.ActivityManager::class.java).appTasks
                .firstNotNullOfOrNull { t -> t.taskInfo.takeIf { it.taskId == taskId } }
        }.getOrNull()
        val launch = mainLaunch(
            root, intent?.action, intent?.hasCategory(Intent.CATEGORY_LAUNCHER) == true,
            screenOf(intent?.getStringExtra(EXTRA_SCREEN)),
            oursBelow = oursBelow(task?.baseActivity?.packageName, packageName, task?.numActivities ?: 0),
        )
        if (!root) {
            XrBuddyApp.from(this).log.log(
                "Main screen: ${intent?.action ?: "no action"} into a task with base ${task?.baseActivity?.flattenToShortString() ?: "unknown"}, " +
                    "${task?.numActivities ?: "?"} activities: ${launch::class.simpleName}",
            )
        }
        if (launch == MainLaunch.Duplicate) {
            handleUsbIntent(intent)
            finish()
            return
        }
        enableEdgeToEdge()
        // An instance that was above the trackpad stays one when the activity is made again, also when
        // the trackpad under it is gone meanwhile; and it keeps a screen that replaced its first one ([onNewIntent]).
        val saved = savedInstanceState?.getString(STATE_ABOVE)?.let { name -> Screen.entries.firstOrNull { it.name == name } }
        if (launch is MainLaunch.Above || saved != null) {
            aboveScreen = saved ?: (launch as MainLaunch.Above).screen
            // A screen asked for later replaces the first one: the pages start again from it.
            setContent { XrTheme { aboveScreen?.let { s -> key(s) { Root(start = s, onExit = ::finish) } } } }
            return
        }
        handleUsbIntent(intent)
        handleScreenIntent(intent)
        setContent { XrTheme { Root() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleUsbIntent(intent)
        if (aboveScreen == null) { handleScreenIntent(intent); return }
        // Above the trackpad: a screen asked for is this instance's own (the main instance does not
        // get it), and Back from it still returns to the trackpad. Asked again, the screen stays as it is.
        aboveSwap(aboveScreen, screenOf(intent.getStringExtra(EXTRA_SCREEN)))?.let { aboveScreen = it }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        aboveScreen?.let { outState.putString(STATE_ABOVE, it.name) }
    }

    /**
     * The screen an instance above the trackpad ([MainLaunch.Above]) starts from: the one it was
     * opened for, or the one asked for since; null in the main instance.
     */
    private var aboveScreen by mutableStateOf<Screen?>(null)

    /**
     * [EXTRA_SCREEN] "sbs": the SBS screen, as when a film stops on the film remote; "space_calibrate":
     * XR Space's calibration (the trackpad's suggestion); "space_settings": Settings › XR Space (the
     * XR Space trackpad's settings button, #133).
     */
    private fun handleScreenIntent(intent: Intent?) {
        screenOf(intent?.getStringExtra(EXTRA_SCREEN))?.let { screenRequests.value = it }
    }

    companion object {
        const val EXTRA_SCREEN = "dev.nargarnd.xrbuddy.SCREEN"
        const val SCREEN_SBS = "sbs"
        const val SCREEN_SPACE_CALIBRATE = "space_calibrate"
        const val SCREEN_SPACE_SETTINGS = "space_settings"
        private const val STATE_ABOVE = "above_screen"
        /** A screen to show, asked by an intent; Root shows it and clears it. */
        internal val screenRequests = kotlinx.coroutines.flow.MutableStateFlow<Screen?>(null)
    }

    override fun onResume() {
        super.onResume()
        XrBuddyApp.from(this).shell.refresh()
        XrBuddyApp.from(this).session.refreshSibling()
    }

    private fun handleUsbIntent(intent: Intent?) {
        if (intent?.action != UsbManager.ACTION_USB_DEVICE_ATTACHED) return
        val device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java) ?: return
        val app = XrBuddyApp.from(this)
        app.log.log("USB attached: ${device.productName} (pid 0x${device.productId.toString(16)})")
        app.viture?.connect(device)
    }
}

/**
 * The main screen's pages from [start]. [onExit]: this instance shows one screen above the trackpad
 * ([MainLaunch.Above]); Back past [start] calls it, and the first-run setup and the screen requests
 * are the main instance's.
 */
@Composable
private fun Root(start: Screen = Screen.Home, onExit: (() -> Unit)? = null) {
    val context = LocalContext.current
    val app = XrBuddyApp.from(context)
    var screen by rememberSaveable { mutableStateOf(start) }
    // The tours wait until it is known whether the guided setup shows (#122).
    var setupChecked by remember { mutableStateOf(false) }
    // First run: the guided setup, unless this phone is already set up (an update from before it existed).
    LaunchedEffect(Unit) {
        if (onExit == null && !SetupModel.wizardDone(context)) {
            withTimeoutOrNull(2_500) { app.shell.state.first { it is ShellClient.State.Ready } }
            if (SetupModel.essentialsOk(context, app.shell.state.value)) SetupModel.setWizardDone(context, true)
            else screen = Screen.Wizard
        }
        setupChecked = true
    }
    val screenRequest by MainActivity.screenRequests.collectAsStateWithLifecycle()
    LaunchedEffect(screenRequest) { if (onExit == null) screenRequest?.let { screen = it; MainActivity.screenRequests.value = null } }
    val showRequest by SetupModel.showRequests.collectAsStateWithLifecycle()
    LaunchedEffect(showRequest) { if (showRequest > 0) screen = Screen.Wizard }
    // Settings' subsections return to Settings, the calibration to XR Space (parentOf); above the
    // trackpad, Back from the first screen returns to the trackpad.
    val back = { if (onExit != null && screen == start) onExit() else screen = parentOf(screen) }
    BackHandler(enabled = screen != Screen.Home && screen != Screen.Wizard) { back() }
    // Each screen's tour (#122): not during the guided setup or a film, nor over the new display's question.
    val film by app.sbs.state.collectAsStateWithLifecycle()
    val filmOn = film is dev.nargarnd.xrbuddy.media.SbsSession.State.Playing || film is dev.nargarnd.xrbuddy.media.SbsSession.State.Preparing
    val unknownDisplay by app.displays.unknown.collectAsStateWithLifecycle()
    // Nor while the notice of the last crash shows (#194): it may have been the tour. Only the main
    // instance shows the notice; a screen above the trackpad keeps its tour.
    val crashNotice by dev.nargarnd.xrbuddy.util.CrashRecord.unseen.collectAsStateWithLifecycle()
    val crash = crashNotice.takeIf { onExit == null }
    // The pages change with a short cross-fade, not in one frame: on the POCO F8 Ultra a one-frame
    // swap after the phone's Back button made its panel flash between the two pages for about a
    // second (below the composed picture: a screen recording does not show it; not the refresh
    // rate, the predictive-back path or the hardware overlays). The fade stopped it (#138).
    Crossfade(targetState = screen, animationSpec = tween(SCREEN_FADE_MS), label = "screen") { shown ->
        key(shown) {
            val tour = tourOf(shown)?.let { rememberTourState(it) }
            TourHost(tour, enabled = setupChecked && shown != Screen.Wizard && !filmOn && unknownDisplay == null && crash == null, modifier = Modifier.fillMaxSize().background(Xr.Bg)) {
                Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                    when (shown) {
                        Screen.Wizard -> SetupWizard(onFinish = { screen = Screen.Home })
                        Screen.Home -> HomeScreen(onOpen = { screen = it })
                        Screen.Sbs -> SbsScreen(onBack = back)
                        Screen.Setup -> SetupScreen(onBack = back, onWizard = { screen = Screen.Wizard })
                        Screen.Settings -> SettingsScreen(onBack = back, onOpen = { screen = it })
                        Screen.Settings3D -> Settings3DScreen(onBack = back)
                        Screen.SettingsCamera -> CameraSettingsScreen(onBack = back)
                        Screen.Diagnostics -> DiagnosticsScreen(onBack = back, onOpen = { screen = it })
                        Screen.HeadCheck -> HeadCheckScreen(onBack = back)
                        Screen.SettingsDisplay -> DisplaySettingsScreen(onBack = back, onOpen = { screen = it })
                        Screen.SettingsProtection -> ProtectionSettingsScreen(onBack = back)
                        Screen.SettingsHud -> HudSettingsScreen(onBack = back)
                        Screen.SettingsSession -> SessionSettingsScreen(onBack = back)
                        Screen.SettingsSound -> SoundSettingsScreen(onBack = back)
                        Screen.SettingsTrackpad -> TrackpadSettingsScreen(onBack = back)
                        Screen.SpaceSettings -> SpaceSettingsScreen(onBack = back, onOpen = { screen = it })
                        Screen.SpaceCalibrate -> SpaceCalibrationScreen(onDone = back)
                        Screen.Advanced -> AdvancedSettingsScreen(onBack = back)
                        Screen.SettingsTour -> TourSettingsScreen(onBack = back)
                    }
                }
            }
        }
    }
}

/** How long the main screen's pages take to fade from one to the next. */
private const val SCREEN_FADE_MS = 150

/** Setup facts the hero card summarises. Re-read on every resume (permissions change outside the app). */
@Composable
internal fun rememberSetupStatus(): SetupStatus {
    val context = LocalContext.current
    val app = XrBuddyApp.from(context)
    val shellState by app.shell.state.collectAsStateWithLifecycle()
    var tick by remember { mutableStateOf(0) }
    LifecycleResumeEffect(Unit) { tick++; onPauseOrDispose { } }
    @Suppress("UNUSED_EXPRESSION") tick
    return SetupStatus(
        shizuku = shellState is ShellClient.State.Ready,
        overlay = android.provider.Settings.canDrawOverlays(context),
        keys = KeyAccessibilityService.isEnabled(context),
        notifications = context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED,
        phone = app.session.calls.hasPermissions,
    )
}

internal data class SetupStatus(val shizuku: Boolean, val overlay: Boolean, val keys: Boolean, val notifications: Boolean, val phone: Boolean) {
    val missing: Int get() = listOf(shizuku, overlay, keys, notifications, phone).count { !it }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun HomeScreen(onOpen: (Screen) -> Unit) {
    val context = LocalContext.current
    val app = XrBuddyApp.from(context)
    val display by app.displays.display.collectAsStateWithLifecycle()
    val unknownDisplay by app.displays.unknown.collectAsStateWithLifecycle()
    val session by app.session.state.collectAsStateWithLifecycle()
    val shellState by app.shell.state.collectAsStateWithLifecycle()
    val glasses by app.glasses.state.collectAsStateWithLifecycle()
    // The release doesn't take the glasses from a debug build that holds them.
    val siblingHolds by app.session.sibling.holds.collectAsStateWithLifecycle()
    val siblingName = remember { app.session.sibling.name }
    val heldBy = if (siblingHolds && !app.session.sibling.takesOver) siblingName else null
    val cameraOn by app.session.camera.on.collectAsStateWithLifecycle()
    val cameraSize by app.session.camera.size.collectAsStateWithLifecycle()
    val cameraWaiting by app.session.camera.waiting.collectAsStateWithLifecycle()
    val caps by app.glasses.capabilities.collectAsStateWithLifecycle()
    val setup = rememberSetupStatus()
    var showGlasses by rememberSaveable { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(top = 12.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        val connected = glasses.phase == dev.nargarnd.xrbuddy.glasses.GlassesController.Phase.Connected
        var lastName by remember { mutableStateOf<String?>(null) }
        display?.productName?.ifEmpty { null }?.let { if (it != lastName) lastName = it }
        Row(verticalAlignment = Alignment.Bottom) {
            Text("XR Buddy", Modifier.weight(1f), color = Xr.Text, fontSize = XrType.TitleSmall, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.02).em)
            Text(
                // The name of the glasses, the same with and without a session (#145); the firmware is
                // in the glasses' controls sheet and in the device report.
                display?.productName?.ifEmpty { null }
                    // While the display re-plugs for a mode change: the name it had, not a shorter one.
                    ?: lastName.takeIf { connected }
                    ?: glasses.marketName.ifEmpty { null }?.takeIf { connected }
                    ?: display?.name
                    ?: if (connected) "Glasses" else "No glasses",
                color = Xr.TextDim, fontSize = XrType.Small,
            )
        }

        // ---- XR Buddy closed by an error last time (#194): what to send in a bug report.
        val crash by dev.nargarnd.xrbuddy.util.CrashRecord.unseen.collectAsStateWithLifecycle()
        crash?.let { r ->
            XrCard(raised = true, radius = 24.dp, padding = 22.dp) {
                SectionLabel("XR Buddy closed last time")
                Spacer(Modifier.height(10.dp))
                Text(r.headline, color = Xr.Text, fontSize = XrType.Body, fontWeight = FontWeight.Bold, maxLines = 3, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Spacer(Modifier.height(6.dp))
                Text(
                    "An error closed XR Buddy. Copy the details and add them to a bug report on GitHub. They give the app's version, the phone and the error, with file paths and network addresses removed. Read the text before you post it.",
                    color = Xr.TextMuted, fontSize = XrType.Body,
                )
                Spacer(Modifier.height(14.dp))
                PrimaryButton("Copy") {
                    context.getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText("XR Buddy crash", r.text))
                    app.log.log("Crash record: copied")
                }
                Spacer(Modifier.height(4.dp))
                QuietButton("Dismiss", Modifier.fillMaxWidth()) { dev.nargarnd.xrbuddy.util.CrashRecord.dismiss(context) }
            }
        }

        // ---- an external display the app doesn't know: glasses, or a monitor / TV to leave alone?
        unknownDisplay?.let { d ->
            XrCard(raised = true, radius = 24.dp, padding = 22.dp) {
                SectionLabel("New display")
                Spacer(Modifier.height(10.dp))
                Text("${d.productName.ifEmpty { d.name }} · ${d.width} × ${d.height}", color = Xr.Text, fontSize = XrType.BodyLarge, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text("Are these XR glasses? XR Buddy only takes over displays you say are glasses.", color = Xr.TextMuted, fontSize = XrType.Body)
                Spacer(Modifier.height(14.dp))
                PrimaryButton("Use as XR glasses") { app.glassesStore.accept(d.key) }
                Spacer(Modifier.height(4.dp))
                QuietButton("Not glasses", Modifier.fillMaxWidth()) { app.glassesStore.reject(d.key) }
            }
        }

        // ---- what the glasses show (#145), for the hero card
        val sbsNow by app.sbs.state.collectAsStateWithLifecycle()
        val stream by dev.nargarnd.xrbuddy.moonlight.MoonlightScreens.stream.collectAsStateWithLifecycle()
        val windows by app.session.space.windows.chips.collectAsStateWithLifecycle()
        // Read from the flows above, so that it changes with them.
        val onGlasses = remember(sbsNow, stream, windows, session) { onGlassesNow(app) }

        // ---- hero card
        XrCard(Modifier.tourAnchor("main.session"), raised = true, radius = 24.dp, padding = 22.dp) {
            SectionLabel("Session")
            Spacer(Modifier.height(12.dp))
            val restarting by app.session.restarting.collectAsStateWithLifecycle()
            // One word through a restart (#173), not Restoring, Idle and Starting in two seconds.
            val (word, color) = if (restarting && session !is SessionManager.State.Active && session !is SessionManager.State.Error) "Restarting" to Xr.Warn
            else when (val s = session) {
                SessionManager.State.Idle -> "Idle" to Xr.TextDim
                is SessionManager.State.Starting -> "Starting" to Xr.Warn
                is SessionManager.State.Active -> "Active" to Xr.Good
                SessionManager.State.Restoring -> "Restoring" to Xr.Warn
                is SessionManager.State.Error -> "Error" to Xr.Bad
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatusDot(color, size = 12.dp, halo = true)
                // A live region: TalkBack reads the session starting, active or stopped (#173).
                Text(word, style = HeroNumber, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            Spacer(Modifier.height(8.dp))
            Text(
                when (val s = session) {
                    is SessionManager.State.Starting -> s.step.replaceFirstChar { it.uppercase() } + "…"
                    is SessionManager.State.Error -> s.message.text()
                    else -> display?.let { d ->
                        val hz = runCatching { context.getSystemService(DisplayManager::class.java).getDisplay(d.displayId)?.refreshRate }.getOrNull()
                        "Glasses connected · ${d.width} × ${d.height}" + (hz?.let { " · ${it.toInt()} Hz" } ?: "")
                    } ?: if (app.session.hasPendingRestore) "Plug in the glasses · display settings pending restore" else "Plug in the glasses to start"
                },
                color = if (session is SessionManager.State.Error) Xr.Bad else Xr.TextMuted, fontSize = XrType.Body,
            )
            // What the glasses show now (#145): a film, XR Space, a stream, or Glasses Home.
            onGlasses?.line?.let { what ->
                Spacer(Modifier.height(6.dp))
                Text(
                    buildAnnotatedString {
                        append("On the glasses: ")
                        withStyle(SpanStyle(color = Xr.Text, fontWeight = FontWeight.Bold)) { append(what) }
                    },
                    color = Xr.TextMuted, fontSize = XrType.Body,
                )
            }
            // What the glasses show, changed here too (#144): the same control as the trackpad's Mode panel.
            if (session is SessionManager.State.Active) {
                Spacer(Modifier.height(14.dp))
                SectionLabel("Glasses show")
                Spacer(Modifier.height(8.dp))
                DisplayModeSelector(app)
            }
            // Only what still needs fixing; all of it lives under Setup.
            if (!setup.shizuku || !setup.overlay || !setup.keys) {
                Spacer(Modifier.height(14.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Each chip goes to its fix (#147); a fix of more than one step is on the Setup page.
                    if (!setup.shizuku) {
                        // Shizuku stops at each restart of the phone: the chip users see most.
                        val shizukuApp = remember { context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE) }
                        val stopped = shellState == ShellClient.State.Unavailable && shizukuApp != null
                        StatusChip(if (stopped) "Shizuku stopped · Start it" else "Shizuku", false, if (stopped) "Open the Shizuku app" else "Fix Shizuku") {
                            when {
                                stopped -> context.startActivity(shizukuApp)
                                shellState == ShellClient.State.NeedsPermission -> app.shell.requestPermission()
                                else -> onOpen(Screen.Setup)
                            }
                        }
                    }
                    // The system page where each is given, as the Setup page's own buttons open.
                    if (!setup.overlay) StatusChip("Overlay", false, "Allow drawing over other apps") {
                        SetupModel.manualIntent(context, SetupModel.Item.Overlay)?.let { context.startActivity(it) }
                    }
                    if (!setup.keys) StatusChip("Volume keys", false, "Open the accessibility settings") {
                        SetupModel.manualIntent(context, SetupModel.Item.Keys)?.let { context.startActivity(it) }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            when (session) {
                // The trackpad's screen is the film's or the space's remote while they run: say which (#145).
                is SessionManager.State.Active -> PrimaryButton(
                    onGlasses?.button ?: "Open trackpad", Icons.Filled.TouchApp,
                ) { app.session.openTrackpad() }
                is SessionManager.State.Starting, SessionManager.State.Restoring -> PrimaryButton("Working…", enabled = false) {}
                else -> PrimaryButton(if (display != null) "Start session" else "Plug in the glasses", enabled = display != null && heldBy == null) { app.session.requestStart() }
            }
            if (heldBy != null && session !is SessionManager.State.Active) {
                Spacer(Modifier.height(6.dp))
                Text("The glasses are in use by $heldBy. Stop its session there to start here.", color = Xr.TextMuted, fontSize = XrType.Body)
            }
            if (session is SessionManager.State.Active || session is SessionManager.State.Error) {
                Spacer(Modifier.height(4.dp))
                QuietButton("Stop session", Modifier.fillMaxWidth()) { app.session.requestStop() }
            }
        }

        // ---- video and camera
        val sbsState = sbsNow
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ActionTile(
                Icons.Filled.PlayCircle, "Play a video",
                when (sbsState) {
                    is dev.nargarnd.xrbuddy.media.SbsSession.State.Playing -> "Playing"
                    is dev.nargarnd.xrbuddy.media.SbsSession.State.Preparing -> "Starting…"
                    else -> "3D films, or make one 3D"
                },
                Modifier.weight(1f).tourAnchor("main.video"),
            ) { onOpen(Screen.Sbs) }
            ActionTile(
                Icons.Filled.Videocam, "Camera peek",
                when {
                    cameraOn && cameraWaiting -> "Accept the USB dialog · tap to cancel"
                    cameraOn && cameraSize == PeekLayout.Size.Small -> "Small · tap for full view"
                    cameraOn -> "Full view · tap to close"
                    !caps.camera -> "Not on these glasses"
                    session is SessionManager.State.Active -> "See the room"
                    else -> "Needs a session"
                },
                Modifier.weight(1f).tourAnchor("main.camera"), enabled = session is SessionManager.State.Active && caps.camera, selected = cameraOn,
            ) { app.session.stepCamera() }
        }

        // ---- glasses card
        XrCard(Modifier.tourAnchor("main.glasses"), padding = 18.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Glasses", Modifier.weight(1f), color = Xr.Text, fontSize = XrType.Body, fontWeight = FontWeight.Bold)
                QuietButton("All controls ›", color = Xr.Accent) { showGlasses = true }
            }
            Spacer(Modifier.height(10.dp))
            // Display-only glasses: the presets and brightness are greyed (their own buttons do that).
            val controlReason = if (caps.dof || caps.brightness) null else "Use the buttons on ${glasses.marketName.ifEmpty { "the glasses" }}"
            AvailableWhen(controlReason) { PresetChips(app.glasses, app.presets) }
            Spacer(Modifier.height(14.dp))
            AvailableWhen(if (caps.brightness) null else controlReason, showReason = false) {
                ValueSlider(
                    "Brightness", glasses.brightness.toFloat(), 0f..Viture.BEAST_BRIGHTNESS_MAX.toFloat(), Viture.BEAST_BRIGHTNESS_MAX - 1,
                    { v -> if (glasses.brightness < 0) "—" else "${v.toInt()} / ${Viture.BEAST_BRIGHTNESS_MAX}" },
                ) { app.glasses.setBrightness(it.toInt()) }
            }
        }

        // ---- rows
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Xr.Surface)) {
            ChevronRow("Settings") { onOpen(Screen.Settings) }
            ChevronRow(
                "Setup & permissions",
                trailing = if (setup.missing == 0) "All good" else "${setup.missing} to fix",
                trailingColor = if (setup.missing == 0) Xr.Good else Xr.Warn,
                divider = false,
            ) { onOpen(Screen.Setup) }
        }
    }

    if (showGlasses) {
        GlassesSheet(app) { showGlasses = false }
    }
}

/** A big square-ish shortcut card: icon, title, one line of state. */
@Composable
private fun ActionTile(
    icon: ImageVector,
    title: String,
    caption: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    Column(
        modifier.clip(RoundedCornerShape(20.dp)).background(if (selected) Xr.AccentSoft else Xr.Surface)
            .clickable(role = Role.Button, enabled = enabled, onClick = onClick).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, null, Modifier.size(24.dp), tint = if (enabled) Xr.Accent else Xr.TextFaint)
        Text(title, color = if (enabled) Xr.Text else Xr.TextDim, fontSize = XrType.Body, fontWeight = FontWeight.Bold)
        Text(caption, color = Xr.TextDim, fontSize = XrType.Caption, maxLines = 2)
    }
}

@Composable
private fun StatusChip(label: String, ok: Boolean, action: String? = null, onClick: () -> Unit) {
    Row(
        // [action]: what a tap does, for TalkBack (#147).
        Modifier.clip(RoundedCornerShape(999.dp)).background(Xr.Surface).clickable(role = Role.Button, onClickLabel = action, onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        StatusDot(if (ok) Xr.Good else Xr.Bad)
        Text(label, color = Xr.TextMuted, fontSize = XrType.Caption)
    }
}

/** The Shizuku app, which the "Shizuku stopped" chip opens (#147). */
private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
