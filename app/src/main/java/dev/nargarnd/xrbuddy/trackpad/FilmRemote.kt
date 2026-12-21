package dev.nargarnd.xrbuddy.trackpad

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalWindowInfo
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.C
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.media.SbsSession
import dev.nargarnd.xrbuddy.session.SessionManager
import dev.nargarnd.xrbuddy.tour.TourHost
import dev.nargarnd.xrbuddy.tour.Tours
import dev.nargarnd.xrbuddy.tour.rememberTourState
import dev.nargarnd.xrbuddy.tour.tourAnchor
import dev.nargarnd.xrbuddy.ui.SeekBar
import dev.nargarnd.xrbuddy.ui.clock
import dev.nargarnd.xrbuddy.ui.theme.Divider
import dev.nargarnd.xrbuddy.ui.theme.IconSquare
import dev.nargarnd.xrbuddy.ui.theme.RadioRow
import dev.nargarnd.xrbuddy.ui.theme.RoundIconButton
import dev.nargarnd.xrbuddy.ui.theme.SecondaryButton
import dev.nargarnd.xrbuddy.ui.theme.SectionLabel
import dev.nargarnd.xrbuddy.ui.theme.Segmented
import dev.nargarnd.xrbuddy.ui.theme.StatusDot
import dev.nargarnd.xrbuddy.ui.theme.ValueSlider
import dev.nargarnd.xrbuddy.ui.theme.Xr
import dev.nargarnd.xrbuddy.ui.theme.XrCard
import dev.nargarnd.xrbuddy.ui.theme.XrType
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.delay

private enum class Panel { Volume, Tracks }

/** How long the film remote waits for the second Back that stops the film (#142). */
private const val BACK_AGAIN_MS = 3_000L

/** While [open], a tap that no control takes closes the open panel (#142). */
private fun Modifier.tapToClose(open: Boolean, close: () -> Unit): Modifier =
    if (!open) this else pointerInput(Unit) { detectTapGestures { close() } }

/**
 * A panel keeps a tap on its own labels and padding from reaching [tapToClose] behind it. Unlike
 * the theme's `consumeTaps`, it does not merge the panel's content into one TalkBack item, so the
 * volume slider stays a control of its own.
 */
private fun Modifier.blockTaps(): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown().consume()
        waitForUpOrCancellation()?.consume()
    }
}

/**
 * The phone while a film plays in the SBS player (#36), in place of the trackpad: the media
 * controls, the AI 3D strength (AI 3D only), the glasses' own volume, the audio and subtitle tracks
 * (and a subtitle file), and Stop and exit. Back closes an open panel, else a second Back stops
 * (#142). No cursor on the glasses meanwhile.
 */
@Composable
internal fun FilmRemote(app: XrBuddyApp) {
    val sbs = app.sbs
    val state by sbs.state.collectAsStateWithLifecycle()
    val format by sbs.format.collectAsStateWithLifecycle()
    val strength by sbs.strength.collectAsStateWithLifecycle()
    val tracks by sbs.tracks.collectAsStateWithLifecycle()
    val glasses by app.glasses.state.collectAsStateWithLifecycle()
    val caps by app.glasses.capabilities.collectAsStateWithLifecycle()
    val session by app.session.state.collectAsStateWithLifecycle()
    val locked by app.session.lock.locked.collectAsStateWithLifecycle()
    val playing = state as? SbsSession.State.Playing
    var panel by remember { mutableStateOf<Panel?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    val pickSubtitles = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) note = sbs.loadSubtitles(uri)
    }
    // Back closes an open panel first (#142). With no panel, the first Back only asks: a Back meant
    // for a panel, or a stray press on a phone held without a look, must not end the film. A second
    // Back within BACK_AGAIN_MS stops it (the position is kept for Resume).
    var backArmed by remember { mutableStateOf(false) }
    LaunchedEffect(backArmed) { if (backArmed) { delay(BACK_AGAIN_MS); backArmed = false } }
    BackHandler {
        when {
            panel != null -> { app.log.log("Film remote: Back closes the ${panel?.name?.lowercase()} panel"); panel = null }
            backArmed -> { app.log.log("Film remote: Back again; stopping the film"); backArmed = false; sbs.stop() }
            else -> { app.log.log("Film remote: Back once; press again to stop the film"); backArmed = true }
        }
    }
    // The remote's tour (#122): the film pauses for it, so that the user looks at the phone, and
    // plays again when the tour ends (or is skipped). It does not pause while the phone is locked
    // or a dialog has the focus.
    val tour = rememberTourState(Tours.Film)
    val tours by app.tours.state.collectAsStateWithLifecycle()
    val tourDue = tour.pending(tours).isNotEmpty()
    val running = playing != null && !playing.paused
    val focused = LocalWindowInfo.current.isWindowFocused
    var pausedForTour by remember { mutableStateOf(false) }
    LaunchedEffect(running, tourDue, locked, focused) {
        if (running && tourDue && !locked && focused) {
            app.log.log("Film remote: paused for its tour")
            pausedForTour = true
            sbs.pause()
        }
    }
    LaunchedEffect(tourDue) {
        if (!tourDue && pausedForTour) {
            pausedForTour = false
            app.log.log("Film remote: the tour ended; playing")
            sbs.play()
        }
    }

    val volumeReason = if (caps.volume) null else "XR Buddy can't set the volume of ${glasses.marketName.ifEmpty { "these glasses" }}: use their buttons"
    val pill = when (format) {
        SbsSession.Format.Immersive -> "AI 3D · ${strength.label}"
        SbsSession.Format.Auto -> "SBS (auto)"
        SbsSession.Format.Full -> "Full SBS"
        SbsSession.Format.Half -> "Half SBS"
        SbsSession.Format.TopBottom -> "Top-bottom"
        SbsSession.Format.Mono -> "2D"
    }

    TourHost(tour, enabled = playing?.paused == true && !locked, modifier = Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize().background(Brush.radialGradient(listOf(Xr.Glow, Xr.BgDeep), center = Offset.Unspecified, radius = 1400f)),
        ) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 28.dp)) {
                // ---- status pill and lock, as on the trackpad
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier.clip(RoundedCornerShape(999.dp)).background(Xr.SurfaceHi.copy(alpha = 0.9f)).padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StatusDot(if (playing != null) Xr.Good else Xr.TextDim)
                        Text(pill, color = Xr.TextMuted, fontSize = XrType.Small)
                    }
                    Spacer(Modifier.weight(1f))
                    val canLock = session is SessionManager.State.Active
                    Box(
                        Modifier.tourAnchor("film.lock").size(44.dp).clip(CircleShape).background(Xr.SurfaceHi.copy(alpha = 0.9f)).clickable(role = Role.Button, enabled = canLock) { app.session.lockRequested(onTrackpad = true) },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Filled.Lock, "Turn the phone screen off", Modifier.size(22.dp), tint = if (canLock) Xr.TextMuted else Xr.TextFaint) }
                }

                // ---- the film: title, timeline, transport, AI 3D strength. Centred when no panel is
                // open; with a panel, at the top, and the panel docks above the bottom row in the room
                // that is left (it scrolls), so it never covers Play or the seek bar (#142).
                Column(Modifier.fillMaxWidth().weight(1f)) {
                    if (panel == null) Spacer(Modifier.weight(1f)) else Spacer(Modifier.height(20.dp))
                    Column(Modifier.fillMaxWidth().tapToClose(panel != null) { panel = null }, verticalArrangement = Arrangement.spacedBy(28.dp)) {
                        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                playing?.title ?: sbs.lastTitle.value, color = Xr.Text, fontSize = XrType.TitleSmall, fontWeight = FontWeight.Bold,
                                maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, letterSpacing = (-0.01).em,
                            )
                            Text(
                                when (val s = state) {
                                    is SbsSession.State.Playing -> if (s.paused) "Paused" else "Playing on the glasses"
                                    is SbsSession.State.Preparing -> s.step.replaceFirstChar { it.uppercase() } + "…"
                                    else -> ""
                                },
                                color = Xr.TextDim, fontSize = XrType.Small, textAlign = TextAlign.Center,
                            )
                        }
                        Column {
                            SeekBar(playing?.positionMs ?: 0L, playing?.durationMs ?: 0L) { sbs.seekTo(it) }
                            Row(Modifier.fillMaxWidth()) {
                                Text(clock(playing?.positionMs ?: 0L), color = Xr.TextDim, fontSize = XrType.Caption, fontFamily = Xr.Mono)
                                Spacer(Modifier.weight(1f))
                                Text("−" + clock(((playing?.durationMs ?: 0L) - (playing?.positionMs ?: 0L)).coerceAtLeast(0)), color = Xr.TextDim, fontSize = XrType.Caption, fontFamily = Xr.Mono)
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                            RoundIconButton(Icons.Filled.Replay10, "Back 10 seconds", 64.dp, enabled = playing != null) { sbs.seekBy(-10_000) }
                            Box(Modifier.tourAnchor("film.play")) {
                                RoundIconButton(
                                    if (playing?.paused == false) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                    if (playing?.paused == false) "Pause" else "Play", 88.dp, primary = true, enabled = playing != null,
                                ) { sbs.togglePause() }
                            }
                            RoundIconButton(Icons.Filled.Forward10, "Forward 10 seconds", 64.dp, enabled = playing != null) { sbs.seekBy(10_000) }
                        }
                        // Strength means something only when the film is turned into 3D.
                        if (format == SbsSession.Format.Immersive) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { SectionLabel("AI 3D strength") }
                                Segmented(SbsSession.Strength.entries.map { it.ordinal to it.label }, selected = strength.ordinal, modifier = Modifier.fillMaxWidth()) { i ->
                                    app.setDepthStrength(SbsSession.Strength.entries[i])
                                }
                            }
                        }
                    }
                    Box(Modifier.fillMaxWidth().weight(1f).tapToClose(panel != null) { panel = null }) {
                        when (panel) {
                            Panel.Volume -> XrCard(Modifier.align(Alignment.BottomCenter).padding(top = 16.dp).blockTaps(), raised = true, padding = 16.dp) {
                                // The model's own range (15 on the Beast, 8 on the older VITURE models).
                                val max = caps.volumeMax.coerceAtLeast(1)
                                ValueSlider(
                                    "Glasses volume", glasses.volume.coerceIn(0, max).toFloat(), 0f..max.toFloat(), max - 1,
                                    valueText = { "${it.toInt()}/$max" },
                                ) { app.glasses.setVolume(it.toInt()) }
                            }
                            // As tall as its rows, up to the room under the film's controls; then it scrolls.
                            Panel.Tracks -> XrCard(Modifier.align(Alignment.BottomCenter).padding(top = 16.dp).blockTaps(), raised = true, padding = 16.dp) {
                                Column(Modifier.verticalScroll(rememberScrollState())) {
                                    if (tracks.audio.isNotEmpty()) {
                                        SectionLabel("Audio", Modifier.padding(start = 4.dp, bottom = 6.dp))
                                        tracks.audio.forEach { t -> RadioRow(t.label, t.selected) { sbs.selectTrack(C.TRACK_TYPE_AUDIO, t.key) } }
                                        Divider(Modifier.padding(vertical = 8.dp))
                                    }
                                    SectionLabel("Subtitles", Modifier.padding(start = 4.dp, bottom = 6.dp))
                                    RadioRow("Off", tracks.textOff) { sbs.selectTrack(C.TRACK_TYPE_TEXT, null) }
                                    tracks.text.forEach { t -> RadioRow(t.label, t.selected) { sbs.selectTrack(C.TRACK_TYPE_TEXT, t.key) } }
                                    Row(
                                        Modifier.fillMaxWidth().padding(top = 4.dp).heightIn(min = 52.dp).clip(RoundedCornerShape(12.dp))
                                            .border(1.dp, Xr.Border, RoundedCornerShape(12.dp))
                                            .clickable(role = Role.Button) { note = null; pickSubtitles.launch(arrayOf("*/*")) }
                                            .padding(horizontal = 12.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Icon(Icons.Filled.CreateNewFolder, null, Modifier.size(20.dp), tint = Xr.Accent)
                                        Column {
                                            Text("Load subtitles from a file", color = Xr.Accent, fontSize = XrType.Body, fontWeight = FontWeight.Medium)
                                            Text(".srt, .vtt or .ass, from the phone", color = Xr.TextDim, fontSize = XrType.Caption)
                                        }
                                    }
                                    note?.let { Text(it, color = Xr.Warn, fontSize = XrType.Small, modifier = Modifier.padding(top = 8.dp, start = 4.dp)) }
                                }
                            }
                            // Always composed, also empty: TalkBack reads a live region when its text changes.
                            null -> Text(
                                if (backArmed) "Press Back again to stop the film" else note.orEmpty(),
                                Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                                color = if (backArmed) Xr.Text else Xr.TextDim, fontSize = XrType.Small, textAlign = TextAlign.Center,
                            )
                        }
                    }
                }

                // ---- volume, subtitles and audio, stop
                Row(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    // Accent while its panel is open; faint when greyed out (a tap then says why).
                    val volumeOn = panel == Panel.Volume
                    Box(Modifier.tourAnchor("film.volume")) { IconSquare(
                        Icons.AutoMirrored.Filled.VolumeUp, "Glasses volume", size = 56.dp, shape = RoundedCornerShape(16.dp),
                        tint = when { volumeOn -> Xr.OnAccent; volumeReason == null -> Xr.Text; else -> Xr.TextFaint },
                        background = if (volumeOn) Xr.Accent else Xr.SurfaceHi,
                    ) { if (volumeReason != null) { panel = null; note = volumeReason } else { note = null; backArmed = false; panel = if (volumeOn) null else Panel.Volume } } }
                    val tracksOn = panel == Panel.Tracks
                    Box(Modifier.tourAnchor("film.tracks")) { IconSquare(
                        Icons.Filled.ClosedCaption, "Subtitles and audio", size = 56.dp, shape = RoundedCornerShape(16.dp),
                        tint = when { tracksOn -> Xr.OnAccent; playing != null -> Xr.Text; else -> Xr.TextFaint },
                        background = if (tracksOn) Xr.Accent else Xr.SurfaceHi,
                    ) { if (playing != null) { note = null; backArmed = false; panel = if (tracksOn) null else Panel.Tracks } } }
                    SecondaryButton("Stop and exit", Icons.Filled.Stop, Modifier.weight(1f)) { sbs.stop() }
                }
            }

            if (locked) {
                Box(Modifier.fillMaxSize().background(Xr.Black), contentAlignment = Alignment.Center) {
                    Text("Locked. Hold Volume Down to unlock.", color = Xr.LockText)
                }
            }
        }
    }
}
