package dev.nargarnd.xrbuddy.trackpad

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.glasses.Canvas
import dev.nargarnd.xrbuddy.session.KeyAccessibilityService
import dev.nargarnd.xrbuddy.session.SessionManager
import dev.nargarnd.xrbuddy.tour.TourHost
import dev.nargarnd.xrbuddy.tour.Tours
import dev.nargarnd.xrbuddy.tour.rememberTourState
import dev.nargarnd.xrbuddy.tour.tourAnchor
import dev.nargarnd.xrbuddy.ui.GlassesSheet
import dev.nargarnd.xrbuddy.ui.MainActivity
import dev.nargarnd.xrbuddy.ui.dofName
import dev.nargarnd.xrbuddy.ui.theme.SectionLabel
import dev.nargarnd.xrbuddy.ui.theme.StatusDot
import dev.nargarnd.xrbuddy.ui.theme.Xr
import dev.nargarnd.xrbuddy.ui.theme.XrTheme
import androidx.compose.ui.draw.alpha
import dev.nargarnd.xrbuddy.ui.theme.XrType
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.selectable

/**
 * Fullscreen trackpad on the phone. Drives the [PointerController] owned by the session and hosts
 * Lock mode: while locked, a long press on Volume Down unlocks; other volume presses are swallowed.
 */
class TrackpadActivity : ComponentActivity() {

    private val app by lazy { XrBuddyApp.from(this) }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // A phone maker tip may have taken the focus (see VendorTip).
        if (!hasFocus) app.vendorTip.checkSoon()
        // Android gives the pointer capture only to a window with the focus, and takes it with the focus.
        if (hasFocus) capture(app.session.input.trackpadCaptureWanted.value)
    }

    override fun onResume() {
        super.onResume()
        app.session.input.setTrackpadFront(true)
    }

    override fun onPause() {
        super.onPause()
        app.session.input.setTrackpadFront(false)
        capture(false)
    }

    private fun capture(wanted: Boolean) {
        val view = window.decorView
        when {
            wanted && !view.hasPointerCapture() && hasWindowFocus() -> view.requestPointerCapture()
            !wanted && view.hasPointerCapture() -> view.releasePointerCapture()
        }
    }

    override fun onPointerCaptureChanged(hasCapture: Boolean) {
        super.onPointerCaptureChanged(hasCapture)
        app.session.input.setTrackpadCapture(hasCapture)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (display.displayId != android.view.Display.DEFAULT_DISPLAY) {
            // Never live on the glasses: close here and reopen on the phone.
            app.log.log("Trackpad opened on display ${display.displayId}; moving to the phone")
            // It shares the main screen's task (#121): only a task of its own goes with it.
            if (isTaskRoot) finishAndRemoveTask() else finish()
            // Reopened, it comes into the same task: if that task stays on the glasses, it would
            // come back here again and again. One reopen, then it waits for the next open.
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastReopen < REOPEN_GUARD_MS) {
                app.log.log("Trackpad: on the glasses again; not reopened (open it from the phone)")
            } else {
                lastReopen = now
                // A first lock from the notification or the tile: the reopened trackpad explains it (#122).
                if (intent?.action == ACTION_LOCK) app.session.lockRequested() else app.session.openTrackpad()
            }
            return
        }
        // The session ended (a stop, an unplug, an error): the main screen shows under it, not an
        // idle trackpad. A restart's Restoring and Starting keep it.
        lifecycleScope.launch {
            var wasRunning = false
            app.session.state.collect { s ->
                // No lock outside a session: the unlock explanation closes with it (#122).
                if (s !is SessionManager.State.Active) app.session.lockExplainCancel()
                val running = s !is SessionManager.State.Idle && s !is SessionManager.State.Error
                if (wasRunning && !running && !app.sbs.state.value.isFilm) {
                    app.log.log("Trackpad: the session ended; closed")
                    // No main screen under it: open one, but only when the trackpad is in front.
                    if (isTaskRoot && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        startActivity(Intent(this@TrackpadActivity, MainActivity::class.java))
                    }
                    finish()
                }
                wasRunning = running
            }
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Lock from the notification or the tile, the first time: the unlock is explained here first (#122).
        if (savedInstanceState == null) lockFromIntent(intent)
        // Back shows the main screen: it is under the trackpad, or, when the session opened the
        // trackpad with no main screen open, it is started first (#121).
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isTaskRoot) startActivity(Intent(this@TrackpadActivity, MainActivity::class.java))
                finish()
            }
        })
        // The phone is only a trackpad here: dim its panel while this activity is in front.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.session.settings.collect { s ->
                    window.attributes = window.attributes.apply {
                        screenBrightness = if (s.dimTrackpad) DIM_BRIGHTNESS else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                    }
                }
            }
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        setContent {
            XrTheme {
                // While a film plays the phone is its remote, not a trackpad (#36).
                val film by app.sbs.state.collectAsStateWithLifecycle()
                val explainLock by app.session.lockExplain.collectAsStateWithLifecycle()
                if (explainLock) LockExplainDialog { app.tours.setLockExplained(true); app.session.lockExplainDone() }
                if (film.isFilm) FilmRemote(app)
                // The main screen's pages open above the trackpad, in its task: Back returns here (#121).
                else TrackpadScreen(app, onOpenSettings = {
                    startActivity(Intent(this, MainActivity::class.java))
                }, onCalibrate = {
                    startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_SCREEN, MainActivity.SCREEN_SPACE_CALIBRATE))
                }, onSpaceSettings = {
                    startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_SCREEN, MainActivity.SCREEN_SPACE_SETTINGS))
                })
            }
        }
        // An external mouse, with the key service off: this screen holds it while in front (#123).
        window.decorView.setOnCapturedPointerListener { _, e -> app.session.input.onMotion(e) }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                app.session.input.trackpadCaptureWanted.collect { wanted -> capture(wanted) }
            }
        }
        // The film stopped (Stop and exit, Back, its end) while the remote was in front: back to the SBS screen.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                var wasFilm = app.sbs.state.value.isFilm
                app.sbs.state.collect { s ->
                    if (wasFilm && !s.isFilm) {
                        app.log.log("Film remote: the film stopped; back to the SBS screen")
                        startActivity(Intent(this@TrackpadActivity, MainActivity::class.java).putExtra(MainActivity.EXTRA_SCREEN, MainActivity.SCREEN_SBS))
                    }
                    wasFilm = s.isFilm
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        lockFromIntent(intent)
    }

    private fun lockFromIntent(intent: Intent?) {
        if (intent?.action == ACTION_LOCK) app.session.lockRequested(onTrackpad = true)
    }

    override fun onStop() {
        super.onStop()
        app.session.lockExplainCancel()
        // If we are no longer in front, nothing keeps the device awake or the volume keys ours.
        if (app.session.lock.locked.value) app.session.lock.unlock("trackpad left the foreground")
    }

    /**
     * Fallback when the key accessibility service is not enabled: same policy, activity scope only.
     * An external keyboard's keys go to the glasses from here then (#123).
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        app.session.handleGlobalKey(event) ||
            // With the key service on, it has seen this key already and left it to the phone.
            (!KeyAccessibilityService.connected.value && app.session.input.onKey(event)) ||
            super.dispatchKeyEvent(event)

    companion object {
        private const val DIM_BRIGHTNESS = 0.1f
        /** A second open on the glasses within this time is not reopened ([onCreate]). */
        private const val REOPEN_GUARD_MS = 3_000L
        private var lastReopen = 0L
        private const val ACTION_LOCK = "dev.nargarnd.xrbuddy.action.TRACKPAD_LOCK"

        /**
         * Opens the trackpad and locks from there: the notification's and the tile's Lock while the
         * unlock was never explained (#122), so that the explanation shows on the trackpad first.
         */
        fun lockIntent(context: android.content.Context): Intent =
            Intent(context, TrackpadActivity::class.java).setAction(ACTION_LOCK).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        /** [lockIntent] as a PendingIntent, on the phone's display as [SessionManager.openTrackpad] does. */
        fun lockPendingIntent(context: android.content.Context, requestCode: Int): android.app.PendingIntent =
            android.app.PendingIntent.getActivity(
                context, requestCode, lockIntent(context), android.app.PendingIntent.FLAG_IMMUTABLE,
                android.app.ActivityOptions.makeBasic().setLaunchDisplayId(android.view.Display.DEFAULT_DISPLAY).toBundle(),
            )
    }
}

/** A film is starting or playing in the SBS player: the phone shows the film remote. */
private val dev.nargarnd.xrbuddy.media.SbsSession.State.isFilm: Boolean
    get() = this is dev.nargarnd.xrbuddy.media.SbsSession.State.Playing || this is dev.nargarnd.xrbuddy.media.SbsSession.State.Preparing

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TrackpadScreen(app: XrBuddyApp, onOpenSettings: () -> Unit, onCalibrate: () -> Unit, onSpaceSettings: () -> Unit) {
    val session by app.session.state.collectAsStateWithLifecycle()
    val settings by app.session.settings.collectAsStateWithLifecycle()
    val glasses by app.glasses.state.collectAsStateWithLifecycle()
    val locked by app.session.lock.locked.collectAsStateWithLifecycle()
    val pointer = app.session.pointer
    var showTyping by remember { mutableStateOf(false) }
    var showGlasses by remember { mutableStateOf(false) }
    var showModes by remember { mutableStateOf(false) }
    val active = session is SessionManager.State.Active && pointer != null
    val mode = app.session.displayMode(settings, Canvas.of(glasses.displayMode))
    val inSpace = (session as? SessionManager.State.Active)?.space != null
    // Each layout has its own tour; the space's waits while the space asks a question (#122).
    val asking by dev.nargarnd.xrbuddy.space.windows.SpaceAskActivity.asking.collectAsStateWithLifecycle()
    val tour = rememberTourState(if (inSpace) Tours.Space else Tours.Trackpad)

    TourHost(tour, enabled = active && !locked && !(inSpace && asking), modifier = Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize().background(
                Brush.radialGradient(listOf(Xr.Glow, Xr.BgDeep), center = Offset.Unspecified, radius = 1400f),
            ),
        ) {
            // XR Space open: its own layout (mockup 3A), with the space's pointer.
            if (inSpace) Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                SpaceTrackpad(app, pointer, onType = { showTyping = true }, onCalibrate = onCalibrate, onSettings = onSpaceSettings)
            } else Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                // ---- gesture surface with the status pill and lock on top
                Box(Modifier.fillMaxWidth().weight(1f).tourAnchor("trackpad.surface")) {
                    if (active) {
                        AndroidView(
                            factory = { ctx -> TrackpadView(ctx) },
                            update = { v ->
                                v.pointer = pointer
                                v.speed = settings.pointerSpeed
                                v.scrollSpeed = settings.scrollSpeed
                                v.onThreeFingerTap = { app.session.goHome() }
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    // Centre hint; pointer events fall through to the view underneath.
                    Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(Modifier.size(72.dp).clip(CircleShape).background(Color.Transparent), contentAlignment = Alignment.Center) {
                            Box(Modifier.size(8.dp).background(Xr.Text.copy(alpha = 0.35f), CircleShape))
                        }
                        Text(if (active) "Trackpad" else "No session", color = Xr.Text.copy(alpha = 0.35f), fontSize = XrType.Small, letterSpacing = 0.08.em)
                        Text(
                            if (active) "tap · hold to drag · two fingers scroll" else "Start it from the XR Buddy main screen",
                            color = Xr.Text.copy(alpha = 0.35f), fontSize = XrType.Small,
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp).align(Alignment.TopCenter),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            Modifier.clip(RoundedCornerShape(999.dp)).background(Xr.SurfaceHi.copy(alpha = 0.9f)).padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            StatusDot(if (active) Xr.Good else Xr.TextDim)
                            val dof = dofName(glasses.dof)
                            Text(
                                if (session is SessionManager.State.Active) mode.label + (if (dof.isNotEmpty()) " · $dof" else "") else "Idle",
                                color = Xr.TextMuted, fontSize = XrType.Small,
                            )
                        }
                        Box(Modifier.weight(1f))
                        Box(
                            Modifier.tourAnchor("trackpad.lock").size(44.dp).clip(CircleShape).background(Xr.SurfaceHi.copy(alpha = 0.9f)).clickable(role = Role.Button, enabled = active) { app.session.lockRequested(onTrackpad = true) },
                            contentAlignment = Alignment.Center,
                        ) { Icon(Icons.Filled.Lock, "Lock phone screen", Modifier.size(22.dp), tint = if (active) Xr.TextMuted else Xr.TextFaint) }
                    }
                    // An external mouse and keyboard: where they are, and the switch (#123).
                    ExternalInputBar(app, Modifier.align(Alignment.TopCenter).padding(top = 80.dp, start = 20.dp, end = 20.dp))
                    // What the glasses show: opened by the Mode button, closed by a pick or the button.
                    if (showModes && active) {
                        Column(
                            Modifier.align(Alignment.BottomCenter).padding(horizontal = 20.dp, vertical = 12.dp).fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp)).background(Xr.SurfaceHi).padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            SectionLabel("Glasses show")
                            // Modes these glasses can't show are greyed; tapping one says why.
                            val caps by app.glasses.capabilities.collectAsStateWithLifecycle()
                            val glassesDisplay by app.displays.display.collectAsStateWithLifecycle()
                            val link = dev.nargarnd.xrbuddy.ui.glassesControlInputs(app)
                            var why by remember { mutableStateOf<String?>(null) }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                SessionManager.DisplayMode.entries.forEach { m ->
                                    val selected = m == mode
                                    val reason = remember(caps, glassesDisplay, session, *link) { app.session.unavailableReason(m) }
                                    Box(
                                        Modifier.weight(1f).height(48.dp).alpha(if (reason != null && !selected) 0.38f else 1f).clip(RoundedCornerShape(12.dp))
                                            .background(if (selected) Xr.Accent else Xr.Surface)
                                            .selectable(selected = selected, role = Role.RadioButton) {
                                                if (reason != null) why = reason
                                                else { showModes = false; why = null; app.session.setDisplayMode(m) }
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            m.short, color = if (selected) Xr.OnAccent else Xr.TextMuted, fontSize = XrType.Body,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                            // Five to a row: "3D Game" may need two lines.
                                            maxLines = 2, lineHeight = 17.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                        )
                                    }
                                }
                            }
                            why?.let { Text(it, color = Xr.TextDim, fontSize = XrType.Small) }
                        }
                    }
                }

                // ---- quiet tool row
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                ) {
                    // Standard / Wide / 3D / HUD: one choice; the session restarts as needed.
                    Box(Modifier.tourAnchor("trackpad.mode")) { ModeButton(mode.label, open = showModes, enabled = active) { showModes = !showModes } }
                    Box(Modifier.tourAnchor("trackpad.type")) { QuietTool(Icons.Filled.Keyboard, "Type text", enabled = active) { showTyping = true } }
                    Box(Modifier.tourAnchor("trackpad.glasses")) { QuietTool(Icons.Filled.Visibility, "Glasses controls") { showGlasses = true } }
                    Box(Modifier.tourAnchor("trackpad.app")) { QuietTool(Icons.Filled.Tune, "XR Buddy app") { onOpenSettings() } }
                }

                // ---- three big navigation circles
                Box(Modifier.fillMaxWidth().padding(bottom = 28.dp), contentAlignment = Alignment.Center) {
                    Row(Modifier.tourAnchor("trackpad.nav"), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                        NavCircle(Icons.AutoMirrored.Filled.ArrowBack, "Back", enabled = active) { pointer?.key(KeyEvent.KEYCODE_BACK) }
                        NavCircle(Icons.Filled.Home, "Glasses Home", primary = true, enabled = active) { app.session.goHome() }
                        NavCircle(Icons.Filled.Apps, "Running apps", enabled = active) { app.session.showRecents() }
                    }
                }
            }

            if (locked) {
                Box(Modifier.fillMaxSize().background(Xr.Black), contentAlignment = Alignment.Center) {
                    Text("Locked. Hold Volume Down to unlock.", color = Xr.LockText)
                }
            }
        }
    }

    if (showGlasses) {
        GlassesSheet(app) { showGlasses = false }
    }

    if (showTyping) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showTyping = false },
            title = { Text("Type on the glasses") },
            text = {
                OutlinedTextField(value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Text goes to the focused field") })
            },
            confirmButton = {
                TextButton(onClick = { pointer?.typeText(text); text = "" }) { Text("Send") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { pointer?.key(KeyEvent.KEYCODE_ENTER) }) { Text("Enter") }
                    TextButton(onClick = { pointer?.key(KeyEvent.KEYCODE_DEL) }) { Text("Backspace") }
                    TextButton(onClick = { showTyping = false }) { Text("Close") }
                }
            },
        )
    }
}

@Composable
private fun QuietTool(icon: ImageVector, description: String, enabled: Boolean = true, selected: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.size(44.dp).clip(RoundedCornerShape(12.dp))
            .background(if (selected && enabled) Xr.AccentSoft else Color.Transparent)
            .clickable(role = Role.Button, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, description, Modifier.size(22.dp), tint = when { !enabled -> Xr.TextFaint; selected -> Xr.Accent; else -> Xr.TextDim })
    }
}

/** Same footprint as [QuietTool], with a short label instead of an icon; [selected] tints it with the accent. */
@Composable
private fun ModeButton(label: String, open: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.height(44.dp).clip(RoundedCornerShape(12.dp))
            .background(if (open && enabled) Xr.Accent else if (enabled) Xr.AccentSoft else Color.Transparent)
            .clickable(role = Role.Button, enabled = enabled, onClickLabel = "Choose what the glasses show", onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "Mode: $label",
            color = when { !enabled -> Xr.TextFaint; open -> Xr.OnAccent; else -> Xr.Accent },
            fontSize = XrType.Small, fontWeight = FontWeight.ExtraBold, letterSpacing = 0.02.em,
        )
    }
}

@Composable
private fun NavCircle(icon: ImageVector, description: String, primary: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.size(68.dp).clip(CircleShape)
            .background(if (primary && enabled) Xr.Accent else Xr.SurfaceHi)
            .clickable(role = Role.Button, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, description, Modifier.size(28.dp), tint = when { !enabled -> Xr.TextFaint; primary -> Xr.OnAccent; else -> Xr.Text })
    }
}
