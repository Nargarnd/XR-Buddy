package dev.nargarnd.xrbuddy.trackpad

import android.view.KeyEvent
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.ui.res.stringResource
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.text.UiText
import dev.nargarnd.xrbuddy.ui.theme.RemoteAction
import dev.nargarnd.xrbuddy.ui.theme.RemoteHints
import dev.nargarnd.xrbuddy.ui.theme.LocalRemoteWide
import dev.nargarnd.xrbuddy.ui.theme.RemoteScaffold
import dev.nargarnd.xrbuddy.ui.theme.RemoteSurface
import dev.nargarnd.xrbuddy.ui.theme.WIDE_ROW_A
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.space.windows.SpaceWindows
import dev.nargarnd.xrbuddy.tour.tourAnchor
import dev.nargarnd.xrbuddy.ui.theme.AppChip
import dev.nargarnd.xrbuddy.ui.theme.QuietButton
import dev.nargarnd.xrbuddy.ui.theme.Xr
import kotlinx.coroutines.delay
import dev.nargarnd.xrbuddy.ui.theme.XrType

/**
 * The trackpad while XR Space is open, in the layout all session remotes share ([RemoteScaffold],
 * #143): Exit space and Lock at the top; one chip per window (tap: focus it; double tap: bring it to
 * where the head looks) above the space's trackpad surface; Type, Glasses, the XR Space settings
 * (above the trackpad, #133) and the XR Buddy app; then Back, Recenter and Apps, which opens the app
 * picker in a window, as the dock's "+" does. No Mode tool: Exit space leaves the space first.
 */
@Composable
internal fun SpaceTrackpad(
    app: XrBuddyApp,
    pointer: PointerSink?,
    locked: Boolean,
    onType: () -> Unit,
    onGlasses: () -> Unit,
    onApp: () -> Unit,
    onCalibrate: () -> Unit,
    onSettings: () -> Unit,
) {
    val settings by app.session.settings.collectAsStateWithLifecycle()
    val space by app.session.space.settings.collectAsStateWithLifecycle()
    val chips by app.session.space.windows.chips.collectAsStateWithLifecycle()
    val tracking = app.session.space.isOpen && !space.paused
    // The suggestion to calibrate (the plan, 2.2): looked at now and then, it changes slowly.
    var suggest by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { while (true) { suggest = app.headTracking.calibrationSuggested(); delay(SUGGEST_POLL_MS) } }
    val noPointer = if (pointer == null) stringResource(R.string.space_remote_no_pointer) else null

    val trackingText = stringResource(if (space.paused) R.string.space_remote_paused else if (tracking) R.string.space_remote_tracking else R.string.space_remote_not_tracking)

    RemoteScaffold(
        paneTitle = UiText(R.string.space_remote_title),
        status = stringResource(R.string.common_xr_space) + " · " + trackingText,
        statusOn = tracking,
        exit = RemoteAction(Icons.AutoMirrored.Filled.ExitToApp, stringResource(R.string.space_remote_exit), modifier = Modifier.tourAnchor("space.exit")) { app.session.exitSpace() },
        lockEnabled = true, lockDescription = stringResource(R.string.remote_lock), lockModifier = Modifier.tourAnchor("space.lock"),
        onLock = { app.session.lockRequested(onTrackpad = true) },
        tools = listOf(
            RemoteAction(Icons.Filled.Keyboard, stringResource(R.string.remote_type), unavailable = noPointer, onClick = onType),
            RemoteAction(Icons.Filled.Visibility, stringResource(R.string.common_glasses), onClick = onGlasses),
            RemoteAction(Icons.Filled.Settings, stringResource(R.string.space_remote_settings), modifier = Modifier.tourAnchor("space.settings"), onClick = onSettings),
            RemoteAction(Icons.Filled.Tune, stringResource(R.string.common_app_name_plain), onClick = onApp),
        ),
        back = RemoteAction(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back), unavailable = noPointer) { pointer?.key(KeyEvent.KEYCODE_BACK) },
        main = RemoteAction(Icons.Filled.CenterFocusStrong, stringResource(R.string.glasses_recenter), modifier = Modifier.tourAnchor("space.recenter")) { app.session.space.recenter() },
        // The app picker in a window (#143), as the dock's "+".
        list = RemoteAction(Icons.Filled.Add, stringResource(R.string.space_remote_apps)) { app.session.spaceOpen(SpaceWindows.Content.Home) },
        locked = locked,
        top = {
            if (suggest) QuietButton(stringResource(R.string.space_remote_calibrate), Modifier.padding(top = 4.dp), color = Xr.Accent, onClick = onCalibrate)
            ExternalInputBar(app, Modifier.align(Alignment.CenterHorizontally).padding(top = 10.dp))
        },
        // On a wide screen the windows are in the top row, and the surface keeps the height (#189).
        strip = { Box(Modifier.tourAnchor("space.windows")) { WindowStrip(app, chips, wide = true) } },
        // The screen is the XR Space remote: the row says only the tracking, and the windows get its room.
        statusWide = trackingText,
    ) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!LocalRemoteWide.current) Box(Modifier.tourAnchor("space.windows")) { WindowStrip(app, chips) }
            RemoteSurface(Modifier.weight(1f).tourAnchor("space.surface")) {
                if (pointer != null) AndroidView(
                    factory = { ctx -> TrackpadView(ctx) },
                    update = { v ->
                        v.pointer = pointer
                        v.speed = settings.pointerSpeed
                        v.scrollSpeed = settings.scrollSpeed
                        // In the space three fingers recenter: there is no Glasses Home to go to.
                        v.onThreeFingerTap = { app.session.space.recenter() }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
                // The gestures; they fall through to the view under them.
                RemoteHints(
                    listOf(stringResource(R.string.remote_hint_click), stringResource(R.string.space_remote_hint_move), stringResource(R.string.remote_hint_scroll), stringResource(R.string.space_remote_hint_resize)),
                    Modifier.align(Alignment.Center).padding(horizontal = 20.dp),
                    label = stringResource(R.string.trackpad_title),
                )
                RemoteHints(listOf(stringResource(R.string.remote_hint_back), stringResource(R.string.space_remote_hint_recenter)), Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp))
            }
        }
    }
}

/**
 * One chip per window; it scrolls sideways above [STRIP_FIT] windows. [wide]: in the top row of the
 * wide layout, where the chips are as high as the row and share its width, and scroll when a chip
 * would be narrower than [WIDE_CHIP_MIN].
 */
@Composable
private fun WindowStrip(app: XrBuddyApp, chips: List<SpaceWindows.Chip>, wide: Boolean = false) {
    if (wide) {
        if (chips.isEmpty()) Text(stringResource(R.string.space_remote_empty), color = Xr.TextDim, fontSize = XrType.Small, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        else BoxWithConstraints {
            // The chips share the row while each keeps a width its name can be read in; more scroll.
            val share = (maxWidth - WIDE_CHIP_GAP * (chips.size - 1)) / chips.size
            val fit = share >= WIDE_CHIP_MIN
            Row(
                if (fit) Modifier else Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(WIDE_CHIP_GAP),
            ) {
                chips.forEach { c -> WindowChip(app, c, Modifier.height(WIDE_ROW_A).width(if (fit) minOf(share, CHIP_W) else WIDE_CHIP_MIN)) }
            }
        }
        return
    }
    if (chips.isEmpty()) {
        Box(Modifier.fillMaxWidth().height(54.dp).clip(RoundedCornerShape(14.dp)).background(Xr.Surface), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.space_remote_empty), color = Xr.TextDim, fontSize = XrType.Small, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
        return
    }
    val fit = chips.size <= STRIP_FIT
    Row(
        Modifier.fillMaxWidth().then(if (fit) Modifier else Modifier.horizontalScroll(rememberScrollState())),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        chips.forEach { c -> WindowChip(app, c, if (fit) Modifier.weight(1f) else Modifier.width(CHIP_W)) }
    }
}

@Composable
private fun WindowChip(app: XrBuddyApp, chip: SpaceWindows.Chip, modifier: Modifier) {
    val context = LocalContext.current
    val icon: ImageBitmap? = remember(chip.packageName) {
        chip.packageName?.let { p -> runCatching { context.packageManager.getApplicationIcon(p).toBitmap(64, 64).asImageBitmap() }.getOrNull() }
    }
    AppChip(
        chip.label, icon, chip.focused, modifier,
        // Moonlight's window: the game controller of Glasses Home's row and of the dock.
        glyph = if (chip.moonlight) Icons.Filled.SportsEsports else Icons.Filled.Apps,
        onDoubleClick = { app.session.space.windows.bringHere(chip.id) },
        doubleClickLabel = stringResource(R.string.space_remote_bring), clickLabel = stringResource(R.string.space_remote_front),
        onClick = { app.session.space.windows.focus(chip.id) },
    )
}

/** Up to this many chips share the width; more scroll. */
private const val STRIP_FIT = 4
private val CHIP_W = 120.dp
private val WIDE_CHIP_GAP = 8.dp
/** The narrowest chip of the wide layout's top row: its icon and about six letters. */
private val WIDE_CHIP_MIN = 92.dp
private const val SUGGEST_POLL_MS = 5_000L
