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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.C
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.glasses.Viture
import dev.nargarnd.xrbuddy.media.FilmTracks
import dev.nargarnd.xrbuddy.media.SbsSession
import dev.nargarnd.xrbuddy.session.SessionManager
import dev.nargarnd.xrbuddy.ui.SeekBar
import dev.nargarnd.xrbuddy.ui.clock
import dev.nargarnd.xrbuddy.ui.theme.Segmented
import dev.nargarnd.xrbuddy.ui.theme.StatusDot
import dev.nargarnd.xrbuddy.ui.theme.ValueSlider
import dev.nargarnd.xrbuddy.ui.theme.Xr

private enum class Panel { Volume, Tracks }

/**
 * The phone while a film plays in the SBS player (#36), in place of the trackpad: the media
 * controls, the AI 3D strength (AI 3D only), the glasses' own volume, the audio and subtitle tracks
 * (and a subtitle file), and Stop and exit. Back stops too. No cursor on the glasses meanwhile.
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
    BackHandler { sbs.stop() }

    val volumeReason = if (caps.volume) null else "XR Buddy can't set the volume of ${glasses.marketName.ifEmpty { "these glasses" }}: use their buttons"
    val pill = when (format) {
        SbsSession.Format.Immersive -> "AI 3D · ${strength.label}"
        SbsSession.Format.Auto -> "SBS (auto)"
        SbsSession.Format.Full -> "Full SBS"
        SbsSession.Format.Half -> "Half SBS"
        SbsSession.Format.TopBottom -> "Top-bottom"
        SbsSession.Format.Mono -> "2D"
    }

    Box(
        Modifier.fillMaxSize().background(Brush.radialGradient(listOf(Color(0xFF0F161E), Xr.BgDeep), center = Offset.Unspecified, radius = 1400f)),
    ) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 28.dp)) {
            // ---- status pill and lock, as on the trackpad
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.clip999().background(Xr.SurfaceHi.copy(alpha = 0.9f)).padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StatusDot(if (playing != null) Xr.Good else Xr.TextDim)
                    Text(pill, color = Xr.TextMuted, fontSize = 13.sp)
                }
                Spacer(Modifier.weight(1f))
                val canLock = session is SessionManager.State.Active
                Box(
                    Modifier.size(44.dp).clip(CircleShape).background(Xr.SurfaceHi.copy(alpha = 0.9f)).clickable(enabled = canLock) { app.session.lockRequested() },
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Filled.Lock, "Turn the phone screen off", Modifier.size(22.dp), tint = if (canLock) Xr.TextMuted else Xr.TextFaint) }
            }

            // ---- the film: title, timeline, transport, AI 3D strength; panels open over it
            Box(Modifier.fillMaxWidth().weight(1f)) {
                Column(Modifier.align(Alignment.Center).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(28.dp)) {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            playing?.title ?: sbs.lastTitle.value, color = Xr.Text, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                            maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, letterSpacing = (-0.01).em,
                        )
                        Text(
                            when (val s = state) {
                                is SbsSession.State.Playing -> if (s.paused) "Paused" else "Playing on the glasses"
                                is SbsSession.State.Preparing -> s.step.replaceFirstChar { it.uppercase() } + "…"
                                else -> ""
                            },
                            color = Xr.TextDim, fontSize = 13.sp, textAlign = TextAlign.Center,
                        )
                    }
                    Column {
                        SeekBar(playing?.positionMs ?: 0L, playing?.durationMs ?: 0L) { sbs.seekTo(it) }
                        Row(Modifier.fillMaxWidth()) {
                            Text(clock(playing?.positionMs ?: 0L), color = Xr.TextDim, fontSize = 12.sp, fontFamily = Xr.Mono)
                            Spacer(Modifier.weight(1f))
                            Text("−" + clock(((playing?.durationMs ?: 0L) - (playing?.positionMs ?: 0L)).coerceAtLeast(0)), color = Xr.TextDim, fontSize = 12.sp, fontFamily = Xr.Mono)
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                        RoundButton(Icons.Filled.Replay10, "Back 10 seconds", 64, enabled = playing != null) { sbs.seekBy(-10_000) }
                        RoundButton(
                            if (playing?.paused == false) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            if (playing?.paused == false) "Pause" else "Play", 88, primary = true, enabled = playing != null,
                        ) { sbs.togglePause() }
                        RoundButton(Icons.Filled.Forward10, "Forward 10 seconds", 64, enabled = playing != null) { sbs.seekBy(10_000) }
                    }
                    // Strength means something only when the film is turned into 3D.
                    if (format == SbsSession.Format.Immersive) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("AI 3D STRENGTH", Modifier.fillMaxWidth(), color = Xr.TextDim, fontSize = 12.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.08.em, textAlign = TextAlign.Center)
                            Segmented(SbsSession.Strength.entries.map { it.ordinal to it.label }, selected = strength.ordinal, modifier = Modifier.fillMaxWidth()) { i ->
                                app.setDepthStrength(SbsSession.Strength.entries[i])
                            }
                        }
                    }
                }

                when (panel) {
                    Panel.Volume -> PanelCard(Modifier.align(Alignment.BottomCenter)) {
                        ValueSlider(
                            "Glasses volume", glasses.volume.coerceAtLeast(0).toFloat(), 0f..Viture.BEAST_VOLUME_MAX.toFloat(), Viture.BEAST_VOLUME_MAX - 1,
                            valueText = { "${it.toInt()}/${Viture.BEAST_VOLUME_MAX}" },
                        ) { app.glasses.setVolume(it.toInt()) }
                    }
                    Panel.Tracks -> PanelCard(Modifier.align(Alignment.BottomCenter)) {
                        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                            if (tracks.audio.isNotEmpty()) {
                                PanelLabel("Audio")
                                tracks.audio.forEach { t -> ChoiceRow(t.label, t.selected) { sbs.selectTrack(C.TRACK_TYPE_AUDIO, t.key) } }
                                Box(Modifier.fillMaxWidth().padding(vertical = 6.dp).height(1.dp).background(Xr.Line))
                            }
                            PanelLabel("Subtitles")
                            ChoiceRow("Off", tracks.textOff) { sbs.selectTrack(C.TRACK_TYPE_TEXT, null) }
                            tracks.text.forEach { t -> ChoiceRow(t.label, t.selected) { sbs.selectTrack(C.TRACK_TYPE_TEXT, t.key) } }
                            Row(
                                Modifier.fillMaxWidth().padding(top = 4.dp).heightIn(min = 52.dp).clip(RoundedCornerShape(12.dp))
                                    .border(1.dp, Xr.Border, RoundedCornerShape(12.dp))
                                    .clickable { note = null; pickSubtitles.launch(arrayOf("*/*")) }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Icon(Icons.Filled.CreateNewFolder, null, Modifier.size(20.dp), tint = Xr.Accent)
                                Column {
                                    Text("Load subtitles from a file", color = Xr.Accent, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                                    Text(".srt, .vtt or .ass, from the phone", color = Xr.TextDim, fontSize = 12.sp)
                                }
                            }
                            note?.let { Text(it, color = Xr.Warn, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp, start = 4.dp)) }
                        }
                    }
                    null -> note?.let { Text(it, Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp), color = Xr.TextDim, fontSize = 13.sp, textAlign = TextAlign.Center) }
                }
            }

            // ---- volume, subtitles and audio, stop
            Row(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                SquareToggle(Icons.AutoMirrored.Filled.VolumeUp, "Glasses volume", on = panel == Panel.Volume, enabled = volumeReason == null) {
                    if (volumeReason != null) { panel = null; note = volumeReason } else { note = null; panel = if (panel == Panel.Volume) null else Panel.Volume }
                }
                SquareToggle(Icons.Filled.ClosedCaption, "Subtitles and audio", on = panel == Panel.Tracks, enabled = playing != null) {
                    note = null; panel = if (panel == Panel.Tracks) null else Panel.Tracks
                }
                Row(
                    Modifier.weight(1f).height(56.dp).clip(RoundedCornerShape(16.dp)).border(1.dp, Xr.Border, RoundedCornerShape(16.dp)).clickable { sbs.stop() },
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Stop, null, Modifier.size(20.dp), tint = Xr.Text)
                    Text("Stop and exit", color = Xr.Text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                }
            }
        }

        if (locked) {
            Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                Text("Locked. Hold Volume Down to unlock.", color = Color.DarkGray)
            }
        }
    }
}

private fun Modifier.clip999() = this.then(Modifier.clip(RoundedCornerShape(999.dp)))

@Composable
private fun RoundButton(icon: ImageVector, description: String, sizeDp: Int, primary: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.size(sizeDp.dp).clip(CircleShape).background(if (primary && enabled) Xr.Accent else Xr.SurfaceHi).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, description, Modifier.size(if (primary) 40.dp else 28.dp), tint = when { !enabled -> Xr.TextFaint; primary -> Xr.OnAccent; else -> Xr.Text })
    }
}

/** A 56 dp square that opens a panel: accent while it is open, faint when greyed out (tapping says why). */
@Composable
private fun SquareToggle(icon: ImageVector, description: String, on: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(56.dp).clip(RoundedCornerShape(16.dp)).background(if (on) Xr.Accent else Xr.SurfaceHi).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, description, Modifier.size(24.dp), tint = when { on -> Xr.OnAccent; enabled -> Xr.Text; else -> Xr.TextFaint })
    }
}

@Composable
private fun PanelCard(modifier: Modifier, content: @Composable () -> Unit) {
    Box(
        modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Xr.SurfaceHi).border(1.dp, Xr.Border, RoundedCornerShape(20.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) { content() }
}

@Composable
private fun PanelLabel(text: String) {
    Text(text.uppercase(), color = Xr.TextDim, fontSize = 12.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.08.em, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp))
}

@Composable
private fun ChoiceRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp))
            .background(if (selected) Xr.AccentSoft else Color.Transparent).clickable(onClick = onClick).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(18.dp).border(2.dp, if (selected) Xr.Accent else Xr.TextFaint, CircleShape), contentAlignment = Alignment.Center) {
            if (selected) Box(Modifier.size(8.dp).background(Xr.Accent, CircleShape))
        }
        Text(label, color = Xr.Text, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
