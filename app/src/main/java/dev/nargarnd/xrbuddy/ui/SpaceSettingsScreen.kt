package dev.nargarnd.xrbuddy.ui

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.session.SessionManager
import dev.nargarnd.xrbuddy.space.SpaceSettings
import dev.nargarnd.xrbuddy.space.tracking.BiasCapture
import dev.nargarnd.xrbuddy.ui.theme.AvailableWhen
import dev.nargarnd.xrbuddy.ui.theme.ChevronRow
import dev.nargarnd.xrbuddy.ui.theme.Divider
import dev.nargarnd.xrbuddy.ui.theme.PrimaryButton
import dev.nargarnd.xrbuddy.ui.theme.ProgressRing
import dev.nargarnd.xrbuddy.ui.theme.SecondaryButton
import dev.nargarnd.xrbuddy.ui.theme.SectionLabel
import dev.nargarnd.xrbuddy.ui.theme.StatusDot
import dev.nargarnd.xrbuddy.ui.theme.SubScreenHeader
import dev.nargarnd.xrbuddy.ui.theme.ToggleRow
import dev.nargarnd.xrbuddy.ui.theme.ValueSlider
import dev.nargarnd.xrbuddy.ui.theme.Xr
import dev.nargarnd.xrbuddy.ui.theme.XrCard
import kotlinx.coroutines.delay

/** Settings › XR Space (mockup 5A): tracking, windows, and the advanced choices a row away. */
@Composable
internal fun SpaceSettingsScreen(onBack: () -> Unit, onOpen: (Screen) -> Unit) {
    val app = XrBuddyApp.from(LocalContext.current)
    val s by app.session.space.settings.collectAsStateWithLifecycle()
    val session by app.session.state.collectAsStateWithLifecycle()
    val open = (session as? SessionManager.State.Active)?.space != null
    // When the bias of the glasses in use was measured; read again each time the screen shows.
    val measured = remember { app.headTracking.storedBias()?.atMs }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SubScreenHeader("XR Space", onBack)
        SectionLabel("Tracking")
        // The chevron row has its own padding; the switch row gets the same 20 dp.
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Xr.Surface)) {
            ChevronRow("Calibrate sensor", trailing = measured?.let { ago(it) } ?: "Not yet") { onOpen(Screen.SpaceCalibrate) }
            Box(Modifier.padding(horizontal = 20.dp)) {
                AvailableWhen(if (open) null else "While XR Space is open") {
                    ToggleRow("Pause tracking", s.paused, caption = "The windows stay where they are on the glasses") { v ->
                        app.session.space.updateSettings { it.copy(paused = v) }
                    }
                }
            }
        }
        SectionLabel("Windows")
        XrCard {
            val r = SpaceSettings.DENSITY_RANGE
            ValueSlider(
                "Text size", s.densityDpi.toFloat(), r.first.toFloat()..r.last.toFloat(), (r.last - r.first) / SpaceSettings.DENSITY_STEP - 1,
                { "${it.toInt()} dpi" },
            ) { v -> app.session.space.updateSettings { it.copy(densityDpi = v.toInt()) } }
            Spacer(Modifier.height(4.dp))
            ToggleRow("Restore last space", s.restoreLastSpace, caption = "The space opens with the windows it had on these glasses") { v ->
                app.session.space.updateSettings { it.copy(restoreLastSpace = v) }
            }
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Xr.Surface)) {
            ChevronRow("Advanced", trailing = "Ring height, tilt, pointer speed", divider = false) { onOpen(Screen.SpaceAdvanced) }
        }
    }
}

/** Settings › XR Space › Advanced: where the ring sits, glasses that sit tilted, the pointer's speed. */
@Composable
internal fun SpaceAdvancedScreen(onBack: () -> Unit) {
    val app = XrBuddyApp.from(LocalContext.current)
    val s by app.session.space.settings.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SubScreenHeader("Advanced", onBack)
        XrCard {
            val p = SpaceSettings.MAX_PITCH_OFFSET_DEG
            // The ring goes up where the picture is drawn as if the head were lower: the opposite sign.
            ValueSlider("Ring height", -s.pitchOffsetDeg, -p..p, (2 * p).toInt() / 5 - 1, { "%+.0f°".format(it) }) { v ->
                app.session.space.updateSettings { it.copy(pitchOffsetDeg = -v) }
            }
            Text("Higher for reading reclined, lower to look down at the windows.", color = Xr.TextDim, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
            Divider()
            Spacer(Modifier.height(12.dp))
            val r = SpaceSettings.MAX_ROLL_OFFSET_DEG
            ValueSlider("Tilt", s.rollOffsetDeg, -r..r, (2 * r).toInt() - 1, { "%+.0f°".format(it) }) { v ->
                app.session.space.updateSettings { it.copy(rollOffsetDeg = v) }
            }
            Text("For glasses that sit tilted on the head.", color = Xr.TextDim, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
            Divider()
            Spacer(Modifier.height(12.dp))
            val sp = SpaceSettings.POINTER_SPEED_RANGE
            ValueSlider("Pointer speed in the space", s.pointerSpeed, sp, 14, { "%.1f×".format(it) }) { v ->
                app.session.space.updateSettings { it.copy(pointerSpeed = v) }
            }
            Text("On top of the trackpad's own pointer speed.", color = Xr.TextDim, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

/**
 * Calibration (mockup 4B): three steps, once per pair of glasses, and optional. The glasses lie on
 * the table for the second, so it is a phone screen.
 */
@Composable
internal fun SpaceCalibrationScreen(onDone: () -> Unit) {
    val app = XrBuddyApp.from(LocalContext.current)
    val tracking = app.headTracking
    // The tracker runs while this screen shows: step 1 reads its sensor rate.
    var running by remember { mutableStateOf(false) }
    var why by remember { mutableStateOf<String?>(null) }
    DisposableEffect(Unit) {
        running = tracking.acquire()
        if (!running) why = tracking.unavailable ?: "Head tracking did not start"
        onDispose { if (running) tracking.release() }
    }
    var hz by remember { mutableIntStateOf(0) }
    LaunchedEffect(running) {
        while (running) {
            val a = tracking.samplesNow()
            delay(1_000)
            hz = (tracking.samplesNow() - a).toInt()
        }
    }
    var capture by remember { mutableStateOf<BiasCapture?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    var moving by remember { mutableStateOf(false) }
    var measured by remember { mutableStateOf(false) }
    LaunchedEffect(capture) {
        val c = capture ?: return@LaunchedEffect
        while (!c.done) {
            progress = c.progress; moving = c.moving
            delay(100)
        }
        progress = 1f
        tracking.endCalibration(c)
        capture = null
        measured = true
    }
    DisposableEffect(Unit) { onDispose { capture?.let { tracking.endCalibration(it) } } }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp, vertical = 26.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        SectionLabel("XR Space · Calibrate")
        Text("Three steps, once per pair of glasses", color = Xr.Text, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, lineHeight = 32.sp, letterSpacing = (-0.02).em)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val connected = running && hz > 0
            Step(1, "Glasses connected", if (connected) "Motion sensor answers at $hz Hz" else why ?: "Waiting for the motion sensor", done = connected, current = false)
            Step(2, "Measure resting drift", "Put the glasses flat on a table and don't touch them for 5 s.", done = measured, current = connected && !measured) {
                when {
                    capture != null -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(top = 12.dp)) {
                        ProgressRing(progress, "${(progress * 100).toInt()}%")
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            StatusDot(if (moving) Xr.Warn else Xr.Good, 10.dp)
                            val left = ((1f - progress) * CAPTURE_S).toInt() + 1
                            Text(if (moving) "Moving · starts again" else "Still · $left s left", color = Xr.TextMuted, fontSize = 14.sp)
                        }
                    }
                    connected && !measured -> PrimaryButton("Start measuring", modifier = Modifier.padding(top = 12.dp)) {
                        capture = tracking.startCalibration()
                    }
                }
            }
            Step(3, "Put them on and look ahead", "Sets \"forward\" for the space", done = false, current = measured) {
                if (measured) PrimaryButton("Done", modifier = Modifier.padding(top = 12.dp)) {
                    if (app.session.space.isOpen) app.session.space.recenter()
                    onDone()
                }
            }
        }
        Spacer(Modifier.weight(1f))
        Text("Optional · also in Settings › XR Space › Calibrate sensor", color = Xr.TextDim, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        SecondaryButton(if (measured) "Close" else "Cancel", modifier = Modifier.fillMaxWidth(), onClick = onDone)
    }
}

/** When the bias was measured, as "Just now" or "3 days ago". */
private fun ago(atMs: Long): String =
    if (System.currentTimeMillis() - atMs < DateUtils.MINUTE_IN_MILLIS) "Just now" else DateUtils.getRelativeTimeSpanString(atMs).toString()

/** How long the drift is measured (BiasCapture's own length). */
private const val CAPTURE_S = 5

/** One step of the calibration: a numbered (or ticked) circle, its title and text, and what it needs now. */
@Composable
private fun Step(n: Int, title: String, text: String, done: Boolean, current: Boolean, extra: @Composable () -> Unit = {}) {
    val shape = RoundedCornerShape(18.dp)
    Row(
        Modifier.fillMaxWidth().alpha(if (done || current) 1f else 0.7f).clip(shape)
            .background(if (current) Xr.SurfaceHi else Xr.Surface)
            .then(if (current) Modifier.border(1.5.dp, Xr.Accent, shape) else Modifier)
            .padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            Modifier.size(32.dp).clip(CircleShape).background(when { done -> Xr.Good; current -> Xr.Accent; else -> Xr.SurfaceHi }),
            contentAlignment = Alignment.Center,
        ) {
            if (done) Icon(Icons.Filled.Check, null, Modifier.size(18.dp), tint = Xr.OnAccent)
            else Text("$n", color = if (current) Xr.OnAccent else Xr.TextDim, fontWeight = FontWeight.ExtraBold)
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = Xr.Text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(text, color = Xr.TextDim, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(top = 3.dp))
            extra()
        }
    }
}
