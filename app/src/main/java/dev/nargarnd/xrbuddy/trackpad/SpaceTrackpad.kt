package dev.nargarnd.xrbuddy.trackpad

import android.view.KeyEvent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.Icon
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.space.windows.SpaceWindows
import dev.nargarnd.xrbuddy.tour.tourAnchor
import dev.nargarnd.xrbuddy.ui.theme.AppChip
import dev.nargarnd.xrbuddy.ui.theme.QuietButton
import dev.nargarnd.xrbuddy.ui.theme.RoundIconButton
import dev.nargarnd.xrbuddy.ui.theme.SecondaryButton
import dev.nargarnd.xrbuddy.ui.theme.StatusDot
import dev.nargarnd.xrbuddy.ui.theme.Xr
import kotlinx.coroutines.delay
import dev.nargarnd.xrbuddy.ui.theme.XrType

/**
 * The trackpad while XR Space is open (mockup 3A): a header with the tracking state, one chip per
 * window (tap: focus it; double tap: bring it to where the head looks), the trackpad surface with
 * the same gestures, Back, Recenter and Settings (Settings › XR Space above the trackpad, #133),
 * then Keyboard, Lock phone and Exit space. No Mode button: Exit space leaves the space first.
 * Windows open from the dock on the glasses, not from here.
 */
@Composable
internal fun SpaceTrackpad(app: XrBuddyApp, pointer: PointerSink?, onType: () -> Unit, onCalibrate: () -> Unit, onSettings: () -> Unit) {
    val settings by app.session.settings.collectAsStateWithLifecycle()
    val space by app.session.space.settings.collectAsStateWithLifecycle()
    val chips by app.session.space.windows.chips.collectAsStateWithLifecycle()
    val tracking = app.session.space.isOpen && !space.paused
    // The suggestion to calibrate (the plan, 2.2): looked at now and then, it changes slowly.
    var suggest by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { while (true) { suggest = app.headTracking.calibrationSuggested(); delay(SUGGEST_POLL_MS) } }

    Column(Modifier.fillMaxSize().padding(start = 18.dp, end = 18.dp, top = 22.dp, bottom = 26.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("XR Space", color = Xr.Text, fontSize = XrType.TitleSmall, fontWeight = FontWeight.ExtraBold, modifier = Modifier.weight(1f))
                StatusDot(if (tracking) Xr.Good else Xr.TextFaint)
                Text(if (space.paused) "Paused" else if (tracking) "Tracking" else "Not tracking", color = Xr.TextDim, fontFamily = Xr.Mono, fontSize = XrType.Small)
            }
            if (suggest) QuietButton("Windows drifting? Calibrate", Modifier.padding(top = 2.dp), color = Xr.Accent, onClick = onCalibrate)
        }
        ExternalInputBar(app, Modifier.align(Alignment.CenterHorizontally))
        Box(Modifier.tourAnchor("space.windows")) { WindowStrip(app, chips) }
        Box(
            Modifier.fillMaxWidth().weight(1f).tourAnchor("space.surface").clip(RoundedCornerShape(26.dp)).background(Xr.Surface).border(1.dp, Xr.Line, RoundedCornerShape(26.dp)),
            contentAlignment = Alignment.Center,
        ) {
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
            // The hint; the gestures fall through to the view under it.
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(horizontal = 24.dp)) {
                Icon(Icons.Filled.TouchApp, null, Modifier.size(40.dp), tint = Xr.Border)
                Text(
                    "tap to click · hold a window's bar to move it\ntwo fingers scroll\nwhile moving, two fingers resize",
                    color = Xr.TextFaint, fontSize = XrType.Body, textAlign = TextAlign.Center, lineHeight = 21.sp,
                )
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            RoundIconButton(Icons.AutoMirrored.Filled.ArrowBack, "Back", 76.dp, enabled = pointer != null) { pointer?.key(KeyEvent.KEYCODE_BACK) }
            Box(Modifier.tourAnchor("space.recenter")) { RoundIconButton(Icons.Filled.CenterFocusStrong, "Recenter", 92.dp, primary = true) { app.session.space.recenter() } }
            Box(Modifier.tourAnchor("space.settings")) { RoundIconButton(Icons.Filled.Settings, "XR Space settings", 76.dp, onClick = onSettings) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton("Keyboard", modifier = Modifier.weight(1f), onClick = onType)
            SecondaryButton("Lock phone", modifier = Modifier.weight(1f).tourAnchor("space.lock")) { app.session.lockRequested(onTrackpad = true) }
            SecondaryButton("Exit space", modifier = Modifier.weight(1f).tourAnchor("space.exit")) { app.session.exitSpace() }
        }
    }
}

/** One chip per window; it scrolls sideways above [STRIP_FIT] windows. */
@Composable
private fun WindowStrip(app: XrBuddyApp, chips: List<SpaceWindows.Chip>) {
    if (chips.isEmpty()) {
        Box(Modifier.fillMaxWidth().height(54.dp).clip(RoundedCornerShape(14.dp)).background(Xr.Surface), contentAlignment = Alignment.Center) {
            Text("No windows yet · + in the dock opens one", color = Xr.TextFaint, fontSize = XrType.Small)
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
        onClick = { app.session.space.windows.focus(chip.id) },
    )
}

/** Up to this many chips share the width; more scroll. */
private const val STRIP_FIT = 4
private val CHIP_W = 120.dp
private const val SUGGEST_POLL_MS = 5_000L
