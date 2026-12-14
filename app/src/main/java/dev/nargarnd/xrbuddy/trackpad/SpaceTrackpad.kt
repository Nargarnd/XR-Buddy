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
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.CenterFocusStrong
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
import dev.nargarnd.xrbuddy.ui.theme.RoundIconButton
import dev.nargarnd.xrbuddy.ui.theme.SecondaryButton
import dev.nargarnd.xrbuddy.ui.theme.StatusDot
import dev.nargarnd.xrbuddy.ui.theme.Xr
import kotlinx.coroutines.delay

/**
 * The trackpad while XR Space is open (mockup 3A): a header with the tracking state, one chip per
 * window (tap: focus it; double tap: bring it to where the head looks), the trackpad surface with
 * the same gestures, Back, Recenter and Apps, then Keyboard, Lock phone and Exit space. No Mode
 * button: Exit space leaves the space first.
 */
@Composable
internal fun SpaceTrackpad(app: XrBuddyApp, pointer: PointerSink?, onType: () -> Unit, onCalibrate: () -> Unit) {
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
                Text("XR Space", color = Xr.Text, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.weight(1f))
                StatusDot(if (tracking) Xr.Good else Xr.TextFaint)
                Text(if (space.paused) "Paused" else if (tracking) "Tracking" else "Not tracking", color = Xr.TextDim, fontFamily = Xr.Mono, fontSize = 13.sp)
            }
            if (suggest) Text(
                "Windows drifting? Calibrate", color = Xr.Accent, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 6.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = onCalibrate).padding(vertical = 4.dp),
            )
        }
        WindowStrip(app, chips)
        Box(
            Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(26.dp)).background(Xr.Surface).border(1.dp, Xr.Line, RoundedCornerShape(26.dp)),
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
                    color = Xr.TextFaint, fontSize = 14.sp, textAlign = TextAlign.Center, lineHeight = 20.sp,
                )
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            RoundIconButton(Icons.AutoMirrored.Filled.ArrowBack, "Back", 76.dp, enabled = pointer != null) { pointer?.key(KeyEvent.KEYCODE_BACK) }
            RoundIconButton(Icons.Filled.CenterFocusStrong, "Recenter", 92.dp, primary = true) { app.session.space.recenter() }
            RoundIconButton(Icons.Filled.Apps, "Apps", 76.dp) { app.session.spaceOpen(SpaceWindows.Content.Home) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton("Keyboard", modifier = Modifier.weight(1f), onClick = onType)
            SecondaryButton("Lock phone", modifier = Modifier.weight(1f)) { app.session.lockRequested() }
            SecondaryButton("Exit space", modifier = Modifier.weight(1f)) { app.session.exitSpace() }
        }
    }
}

/** One chip per window; it scrolls sideways above [STRIP_FIT] windows. */
@Composable
private fun WindowStrip(app: XrBuddyApp, chips: List<SpaceWindows.Chip>) {
    if (chips.isEmpty()) {
        Box(Modifier.fillMaxWidth().height(54.dp).clip(RoundedCornerShape(14.dp)).background(Xr.Surface), contentAlignment = Alignment.Center) {
            Text("No windows yet · Apps opens one", color = Xr.TextFaint, fontSize = 13.sp)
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RowScope.WindowChip(app: XrBuddyApp, chip: SpaceWindows.Chip, modifier: Modifier) {
    val context = LocalContext.current
    val icon: ImageBitmap? = remember(chip.packageName) {
        chip.packageName?.let { p -> runCatching { context.packageManager.getApplicationIcon(p).toBitmap(64, 64).asImageBitmap() }.getOrNull() }
    }
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier.height(54.dp).clip(shape).background(Xr.SurfaceHi).border(1.5.dp, if (chip.focused) Xr.Accent else Xr.Line, shape)
            .combinedClickable(
                onClickLabel = "Focus ${chip.label}",
                onDoubleClick = { app.session.space.windows.bringHere(chip.id) },
                onClick = { app.session.space.windows.focus(chip.id) },
            )
            .padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Image(icon, null, Modifier.size(20.dp).clip(RoundedCornerShape(6.dp)))
        else Icon(Icons.Filled.Apps, null, Modifier.size(20.dp), tint = Xr.TextMuted)
        Text(chip.label, color = Xr.Text, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Up to this many chips share the width; more scroll. */
private const val STRIP_FIT = 4
private val CHIP_W = 120.dp
private const val SUGGEST_POLL_MS = 5_000L
