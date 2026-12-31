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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.text.UiText
import dev.nargarnd.xrbuddy.tour.tourAnchor
import dev.nargarnd.xrbuddy.session.SessionManager
import dev.nargarnd.xrbuddy.space.SpaceSettings
import dev.nargarnd.xrbuddy.space.tracking.BiasCapture
import dev.nargarnd.xrbuddy.ui.theme.AvailableWhen
import dev.nargarnd.xrbuddy.ui.theme.ChevronRow
import dev.nargarnd.xrbuddy.ui.theme.Divider
import dev.nargarnd.xrbuddy.ui.theme.PrimaryButton
import dev.nargarnd.xrbuddy.ui.theme.ProgressRing
import dev.nargarnd.xrbuddy.ui.theme.StepCard
import androidx.lifecycle.compose.LifecycleStartEffect
import dev.nargarnd.xrbuddy.ui.theme.SecondaryButton
import dev.nargarnd.xrbuddy.ui.theme.SectionLabel
import dev.nargarnd.xrbuddy.ui.theme.StatusDot
import dev.nargarnd.xrbuddy.ui.theme.SubScreenHeader
import dev.nargarnd.xrbuddy.ui.theme.ToggleRow
import dev.nargarnd.xrbuddy.ui.theme.ValueSlider
import dev.nargarnd.xrbuddy.ui.theme.Xr
import dev.nargarnd.xrbuddy.ui.theme.XrCard
import dev.nargarnd.xrbuddy.util.text
import kotlinx.coroutines.delay
import dev.nargarnd.xrbuddy.ui.theme.XrType

/**
 * Settings › XR Space (mockup 5A): tracking, windows, and the advanced choices. The mockup opens
 * Advanced from a row; here it is a section of this screen (#120).
 */
@Composable
internal fun SpaceSettingsScreen(onBack: () -> Unit, onOpen: (Screen) -> Unit) {
    val context = LocalContext.current
    val app = XrBuddyApp.from(context)
    val s by app.session.space.settings.collectAsStateWithLifecycle()
    val session by app.session.state.collectAsStateWithLifecycle()
    val open = (session as? SessionManager.State.Active)?.space != null
    // When the bias of the glasses in use was measured; read again each time the screen shows.
    val measured = remember { app.headTracking.storedBias()?.atMs }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SubScreenHeader(stringResource(R.string.common_xr_space), onBack)
        // A model whose head tracking follows VITURE's library but that nobody checked yet (#116).
        val caps by app.glasses.capabilities.collectAsStateWithLifecycle()
        val glasses by app.glasses.state.collectAsStateWithLifecycle()
        if (caps.hostImu && !caps.hostImuVerified) XrCard {
            Text(
                if (glasses.marketName.isEmpty()) stringResource(R.string.space_settings_unverified) else stringResource(R.string.space_settings_unverified_on, glasses.marketName),
                color = Xr.Warn, fontSize = XrType.Body,
            )
            if (caps.ownTrackingByHand) {
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.space_settings_follow_first), color = Xr.TextMuted, fontSize = XrType.Body)
            }
        }
        SectionLabel(stringResource(R.string.space_settings_tracking))
        // The chevron row has its own padding; the switch row gets the same 20 dp.
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Xr.Surface)) {
            Box(Modifier.tourAnchor("space_settings.calibrate")) {
                ChevronRow(stringResource(R.string.space_settings_calibrate), trailing = measured?.let { ago(it) } ?: stringResource(R.string.space_settings_calibrate_never)) { onOpen(Screen.SpaceCalibrate) }
            }
            Box(Modifier.padding(horizontal = 20.dp)) {
                AvailableWhen(if (open) null else stringResource(R.string.space_settings_only_open)) {
                    ToggleRow(stringResource(R.string.space_settings_pause), s.paused, caption = stringResource(R.string.space_settings_pause_caption)) { v ->
                        app.session.space.updateSettings { it.copy(paused = v) }
                    }
                }
            }
        }
        SectionLabel(stringResource(R.string.space_settings_windows))
        XrCard {
            val r = SpaceSettings.DENSITY_RANGE
            ValueSlider(
                stringResource(R.string.space_settings_text_size), s.densityDpi.toFloat(), r.first.toFloat()..r.last.toFloat(), (r.last - r.first) / SpaceSettings.DENSITY_STEP - 1,
                { context.getString(R.string.common_dpi, it.toInt()) },
            ) { v -> app.session.space.updateSettings { it.copy(densityDpi = v.toInt()) } }
            Spacer(Modifier.height(4.dp))
            ToggleRow(stringResource(R.string.space_settings_restore), s.restoreLastSpace, caption = stringResource(R.string.space_settings_restore_caption)) { v ->
                app.session.space.updateSettings { it.copy(restoreLastSpace = v) }
            }
        }
        // Where the ring sits, glasses that sit tilted, the pointer's speed.
        SectionLabel(stringResource(R.string.common_advanced))
        XrCard {
            val p = SpaceSettings.MAX_PITCH_OFFSET_DEG
            // The ring goes up where the picture is drawn as if the head were lower: the opposite sign.
            ValueSlider(stringResource(R.string.space_settings_height), 0f - s.pitchOffsetDeg, -p..p, (2 * p).toInt() / 5 - 1, { context.getString(R.string.space_settings_degrees, it + 0f) }) { v ->
                app.session.space.updateSettings { it.copy(pitchOffsetDeg = 0f - v) }
            }
            Text(stringResource(R.string.space_settings_height_caption), color = Xr.TextDim, fontSize = XrType.Caption, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
            Divider()
            Spacer(Modifier.height(12.dp))
            val r = SpaceSettings.MAX_ROLL_OFFSET_DEG
            ValueSlider(stringResource(R.string.space_settings_tilt), s.rollOffsetDeg, -r..r, (2 * r).toInt() - 1, { context.getString(R.string.space_settings_degrees, it) }) { v ->
                app.session.space.updateSettings { it.copy(rollOffsetDeg = v) }
            }
            Text(stringResource(R.string.space_settings_tilt_caption), color = Xr.TextDim, fontSize = XrType.Caption, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
            Divider()
            Spacer(Modifier.height(12.dp))
            val sp = SpaceSettings.POINTER_SPEED_RANGE
            ValueSlider(stringResource(R.string.space_settings_pointer), s.pointerSpeed, sp, 14, { context.getString(R.string.common_times, it) }) { v ->
                app.session.space.updateSettings { it.copy(pointerSpeed = v) }
            }
            Text(stringResource(R.string.space_settings_pointer_caption), color = Xr.TextDim, fontSize = XrType.Caption, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

/**
 * Calibration (mockup 4B): three steps, once per pair of glasses, and optional. The glasses lie on
 * the table for the second, so it is a phone screen.
 */
@Composable
internal fun SpaceCalibrationScreen(onDone: () -> Unit) {
    val context = LocalContext.current
    val app = XrBuddyApp.from(context)
    val tracking = app.headTracking
    // The tracker runs while this screen is in front (not in the background: it turns the glasses'
    // own head tracking off): step 1 reads its sensor rate.
    var lease by remember { mutableStateOf<dev.nargarnd.xrbuddy.space.tracking.HeadTracking.Lease?>(null) }
    var why by remember { mutableStateOf<UiText?>(null) }
    var capture by remember { mutableStateOf<BiasCapture?>(null) }
    LifecycleStartEffect(Unit) {
        lease = tracking.lease()
        why = if (lease == null) tracking.unavailable ?: UiText(R.string.calibrate_not_started) else null
        onStopOrDispose {
            capture?.let { tracking.endCalibration(it) }
            capture = null
            lease?.release()
            lease = null
        }
    }
    var hz by remember { mutableIntStateOf(0) }
    LaunchedEffect(lease) {
        val l = lease ?: return@LaunchedEffect
        while (l.alive) {
            val a = tracking.samplesNow()
            delay(1_000)
            hz = (tracking.samplesNow() - a).toInt()
        }
        hz = 0
        why = tracking.unavailable ?: UiText(R.string.calibrate_stopped)
    }
    var progress by remember { mutableFloatStateOf(0f) }
    var moving by remember { mutableStateOf(false) }
    var measured by remember { mutableStateOf(false) }
    LaunchedEffect(capture) {
        val c = capture ?: return@LaunchedEffect
        // Ends when the capture does, or when the tracker it runs on went (an unplug).
        while (!c.done && lease?.alive == true) {
            progress = c.progress; moving = c.moving
            delay(100)
        }
        tracking.endCalibration(c)
        capture = null
        if (c.done) { progress = 1f; measured = true }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp, vertical = 26.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        SectionLabel(stringResource(R.string.calibrate_title))
        Text(stringResource(R.string.calibrate_heading), color = Xr.Text, fontSize = XrType.Headline, fontWeight = FontWeight.ExtraBold, lineHeight = 32.sp, letterSpacing = (-0.02).em)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val connected = lease?.alive == true && hz > 0
            StepCard(1, stringResource(R.string.calibrate_connected), if (connected) stringResource(R.string.calibrate_rate, hz) else why?.text() ?: stringResource(R.string.calibrate_waiting), done = connected, current = false)
            StepCard(2, stringResource(R.string.calibrate_measure), stringResource(R.string.calibrate_measure_text), done = measured, current = connected && !measured) {
                when {
                    capture != null -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(top = 12.dp)) {
                        ProgressRing(progress, "${(progress * 100).toInt()}%")
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            StatusDot(if (moving) Xr.Warn else Xr.Good, 10.dp)
                            val left = ((1f - progress) * CAPTURE_S).toInt() + 1
                            Text(if (moving) stringResource(R.string.calibrate_moving) else stringResource(R.string.calibrate_still, left), color = Xr.TextMuted, fontSize = XrType.Body)
                        }
                    }
                    !measured -> Box(Modifier.padding(top = 12.dp)) {
                        AvailableWhen(if (connected) null else why?.text() ?: stringResource(R.string.calibrate_waiting)) {
                            PrimaryButton(stringResource(R.string.calibrate_start)) {
                                capture = tracking.startCalibration()
                                if (capture == null) why = tracking.unavailable ?: UiText(R.string.calibrate_stopped)
                            }
                        }
                    }
                }
            }
            StepCard(3, stringResource(R.string.calibrate_forward), stringResource(R.string.calibrate_forward_text), done = false, current = measured) {
                if (measured) PrimaryButton(stringResource(R.string.common_done), modifier = Modifier.padding(top = 12.dp)) {
                    if (app.session.space.isOpen) app.session.space.recenter()
                    onDone()
                }
            }
        }
        Spacer(Modifier.weight(1f))
        Text(stringResource(R.string.calibrate_optional), color = Xr.TextDim, fontSize = XrType.Small, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        SecondaryButton(stringResource(if (measured) R.string.common_close else R.string.common_cancel), modifier = Modifier.fillMaxWidth(), onClick = onDone)
    }
}

/** When the bias was measured, as "Just now" or "3 days ago". */
@Composable
private fun ago(atMs: Long): String =
    if (System.currentTimeMillis() - atMs < DateUtils.MINUTE_IN_MILLIS) stringResource(R.string.space_settings_calibrate_now) else DateUtils.getRelativeTimeSpanString(atMs).toString()

/** How long the drift is measured (BiasCapture's own length). */
private const val CAPTURE_S = 5

