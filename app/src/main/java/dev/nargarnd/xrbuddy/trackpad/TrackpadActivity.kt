package dev.nargarnd.xrbuddy.trackpad

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.res.stringResource
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.text.UiText
import dev.nargarnd.xrbuddy.ui.theme.XrCard
import dev.nargarnd.xrbuddy.ui.theme.RemoteSurface
import dev.nargarnd.xrbuddy.ui.theme.RemoteScaffold
import dev.nargarnd.xrbuddy.ui.theme.RemoteHints
import dev.nargarnd.xrbuddy.ui.theme.RemoteAction
import androidx.compose.material.icons.filled.AspectRatio
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.Close
import androidx.compose.foundation.layout.width
import dev.nargarnd.xrbuddy.ui.theme.Xr
import androidx.compose.material.icons.automirrored.filled.KeyboardReturn
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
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
import dev.nargarnd.xrbuddy.ui.theme.XrTheme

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
        // The film stopped (Stop film, Back, its end) while the remote was in front: back to the SBS screen.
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

    /** Any touch on the remotes brings a black picture on the glasses back (#235); the pointer's part of it stays here ([dev.nargarnd.xrbuddy.session.WakingSink]). */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> app.session.protection.touch(down = true)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> app.session.protection.touch(down = false)
        }
        return super.dispatchTouchEvent(event)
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
    val restarting by app.session.restarting.collectAsStateWithLifecycle()
    val settings by app.session.settings.collectAsStateWithLifecycle()
    val glasses by app.glasses.state.collectAsStateWithLifecycle()
    val locked by app.session.lock.locked.collectAsStateWithLifecycle()
    // What reaches the glasses also wakes their black picture (#235).
    val sink = app.session.pointer
    val pointer = remember(sink) { sink?.let { dev.nargarnd.xrbuddy.session.WakingSink(it, app.session.protection) } }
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
        // XR Space open: its remote, with the space's pointer. Both share the remotes' layout (#143).
        if (inSpace) SpaceTrackpad(
            app, pointer, locked,
            onType = { showTyping = true }, onGlasses = { showGlasses = true }, onApp = onOpenSettings,
            onCalibrate = onCalibrate, onSettings = onSpaceSettings,
        ) else {
            val noSession = if (active) null else stringResource(R.string.trackpad_no_session)
            val dof = dofName(glasses.dof)
            RemoteScaffold(
                paneTitle = UiText(R.string.trackpad_title),
                status = when {
                    session is SessionManager.State.Active -> mode.label + (if (dof.isNotEmpty()) " · $dof" else "")
                    // A change of display mode restarts the session (#173): not "Idle" meanwhile.
                    restarting -> stringResource(R.string.trackpad_restarting)
                    session is SessionManager.State.Starting -> stringResource(R.string.trackpad_starting)
                    else -> stringResource(R.string.trackpad_idle)
                },
                // Read by TalkBack (the message line is a live region): the picture is gone for a moment.
                message = if (restarting && session !is SessionManager.State.Active) stringResource(R.string.trackpad_picture_off) else null,
                statusOn = active, exit = null,
                lockEnabled = active, lockDescription = stringResource(R.string.remote_lock), lockModifier = Modifier.tourAnchor("trackpad.lock"),
                onLock = { app.session.lockRequested(onTrackpad = true) },
                tools = listOf(
                    // Standard / Wide / 3D / 3D Game / HUD: one choice; the session restarts as needed.
                    RemoteAction(Icons.Filled.AspectRatio, stringResource(R.string.trackpad_mode), unavailable = noSession, selected = showModes, modifier = Modifier.tourAnchor("trackpad.mode")) { showModes = !showModes },
                    RemoteAction(Icons.Filled.Keyboard, stringResource(R.string.remote_type), unavailable = noSession, modifier = Modifier.tourAnchor("trackpad.type")) { showTyping = true },
                    RemoteAction(Icons.Filled.Visibility, stringResource(R.string.common_glasses), modifier = Modifier.tourAnchor("trackpad.glasses")) { showGlasses = true },
                    RemoteAction(Icons.Filled.Tune, stringResource(R.string.common_app_name_plain), modifier = Modifier.tourAnchor("trackpad.app")) { onOpenSettings() },
                ),
                back = RemoteAction(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back), unavailable = noSession, modifier = Modifier) { pointer?.key(KeyEvent.KEYCODE_BACK) },
                main = RemoteAction(Icons.Filled.Home, stringResource(R.string.on_glasses_home), unavailable = noSession) { app.session.goHome() },
                list = RemoteAction(Icons.Filled.Apps, stringResource(R.string.trackpad_recents), unavailable = noSession) { app.session.showRecents() },
                locked = locked, navModifier = Modifier.tourAnchor("trackpad.nav"),
                // An external mouse and keyboard: where they are, and the switch (#123).
                top = { ExternalInputBar(app, Modifier.align(Alignment.CenterHorizontally).padding(top = 10.dp)) },
                // What the glasses show: opened by the Mode tool, closed by a pick or the tool.
                panel = if (showModes && active) ({
                    XrCard(raised = true, padding = 14.dp) {
                        SectionLabel(stringResource(R.string.trackpad_modes))
                        Spacer(Modifier.height(10.dp))
                        // Modes these glasses can't show are greyed; tapping one says why (#144).
                        dev.nargarnd.xrbuddy.ui.DisplayModeSelector(app) { showModes = false }
                    }
                }) else null,
            ) {
                RemoteSurface(Modifier.tourAnchor("trackpad.surface")) {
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
                    // The gestures; pointer events fall through to the view underneath.
                    if (active) {
                        RemoteHints(
                            listOf(
                                stringResource(R.string.remote_hint_move), stringResource(R.string.remote_hint_click),
                                stringResource(R.string.remote_hint_drag), stringResource(R.string.remote_hint_scroll),
                            ),
                            label = stringResource(R.string.trackpad_title), modifier = Modifier.align(Alignment.Center),
                        )
                        RemoteHints(listOf(stringResource(R.string.remote_hint_back), stringResource(R.string.trackpad_hint_home)), Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp))
                    } else {
                        RemoteHints(listOf(stringResource(R.string.trackpad_hint_no_session), stringResource(R.string.trackpad_hint_start)), Modifier.align(Alignment.Center))
                    }
                }
            }
        }
    }

    // The glasses' sheet and the Type dialog are over the trackpad: TalkBack's touches must reach them (#172).
    CoverTouchPassthrough(showGlasses || showTyping)
    if (showGlasses) {
        GlassesSheet(app) { showGlasses = false }
    }

    if (showTyping) {
        var text by remember { mutableStateOf("") }
        // The field has a label that stays, Send is next to it, the keys are below, and Close is
        // an × at the top, away from Backspace (#154).
        AlertDialog(
            onDismissRequest = { showTyping = false },
            title = {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(stringResource(R.string.type_title), Modifier.weight(1f))
                    dev.nargarnd.xrbuddy.ui.theme.IconSquare(Icons.Filled.Close, stringResource(R.string.common_close), size = 48.dp) { showTyping = false }
                }
            },
            text = {
                androidx.compose.foundation.layout.Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = text, onValueChange = { text = it }, modifier = Modifier.weight(1f), label = { Text(stringResource(R.string.type_field)) }, singleLine = true,
                            // The keyboard's action key sends, as the Send button does.
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Send),
                            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSend = { if (text.isNotEmpty()) { pointer?.typeText(text); text = "" } }),
                        )
                        dev.nargarnd.xrbuddy.ui.theme.FixedRoom(1.3f) { dev.nargarnd.xrbuddy.ui.theme.PrimaryButton(stringResource(R.string.type_send), enabled = text.isNotEmpty(), modifier = Modifier.width(96.dp)) { pointer?.typeText(text); text = "" } }
                    }
                    Text(stringResource(R.string.type_caption), color = Xr.TextDim, fontSize = dev.nargarnd.xrbuddy.ui.theme.XrType.Small)
                    Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp)) {
                        dev.nargarnd.xrbuddy.ui.theme.FixedRoom(1.3f) { dev.nargarnd.xrbuddy.ui.theme.SecondaryButton(stringResource(R.string.type_enter), Icons.AutoMirrored.Filled.KeyboardReturn, Modifier.weight(1f)) { pointer?.key(KeyEvent.KEYCODE_ENTER) } }
                        dev.nargarnd.xrbuddy.ui.theme.FixedRoom(1.3f) { dev.nargarnd.xrbuddy.ui.theme.SecondaryButton(stringResource(R.string.type_backspace), Icons.AutoMirrored.Filled.Backspace, Modifier.weight(1f)) { pointer?.key(KeyEvent.KEYCODE_DEL) } }
                    }
                }
            },
            confirmButton = {},
        )
    }
}
