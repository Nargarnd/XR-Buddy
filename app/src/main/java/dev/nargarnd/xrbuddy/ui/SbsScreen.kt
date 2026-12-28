package dev.nargarnd.xrbuddy.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.tour.tourAnchor
import dev.nargarnd.xrbuddy.media.HdrTransfer
import dev.nargarnd.xrbuddy.media.SbsSession
import dev.nargarnd.xrbuddy.media.StereoFrame
import dev.nargarnd.xrbuddy.media.EyeLayout
import dev.nargarnd.xrbuddy.session.SessionManager
import dev.nargarnd.xrbuddy.ui.theme.Divider
import dev.nargarnd.xrbuddy.ui.theme.IconSquare
import dev.nargarnd.xrbuddy.ui.theme.Pill
import dev.nargarnd.xrbuddy.ui.theme.PrimaryButton
import dev.nargarnd.xrbuddy.ui.theme.QuietButton
import dev.nargarnd.xrbuddy.ui.theme.SectionLabel
import dev.nargarnd.xrbuddy.ui.theme.Segmented
import dev.nargarnd.xrbuddy.ui.theme.SegmentedGrid
import dev.nargarnd.xrbuddy.ui.theme.SubScreenHeader
import dev.nargarnd.xrbuddy.ui.theme.ToggleRow
import dev.nargarnd.xrbuddy.ui.theme.Xr
import dev.nargarnd.xrbuddy.ui.theme.XrCard
import dev.nargarnd.xrbuddy.ui.theme.XrType
import androidx.compose.ui.semantics.Role

/** Phone-side remote for SBS video on the glasses: a compact player card and the picture settings. */
@Composable
internal fun SbsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = XrBuddyApp.from(context)
    val sbs = app.sbs
    val state by sbs.state.collectAsStateWithLifecycle()
    val failure by sbs.failure.collectAsStateWithLifecycle()
    val lastUri by sbs.lastUri.collectAsStateWithLifecycle()
    val lastTitle by sbs.lastTitle.collectAsStateWithLifecycle()
    val recent by sbs.recent.collectAsStateWithLifecycle()
    val format by sbs.format.collectAsStateWithLifecycle()
    val autoRevert by sbs.autoRevert.collectAsStateWithLifecycle()
    val zoom by sbs.zoom.collectAsStateWithLifecycle()
    val strength by sbs.strength.collectAsStateWithLifecycle()
    val session by app.session.state.collectAsStateWithLifecycle()
    val sessionActive = session is SessionManager.State.Active
    val startingSession by sbs.startingSession.collectAsStateWithLifecycle()
    val display by app.displays.display.collectAsStateWithLifecycle()
    // The release doesn't take the glasses from a debug build that holds them (as on the main screen).
    val siblingHolds by app.session.sibling.holds.collectAsStateWithLifecycle()
    val siblingName = remember { app.session.sibling.name }
    val heldBy = if (siblingHolds && !app.session.sibling.takesOver) siblingName else null
    var sheet by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { sbs.choose(it) } }
    val browse = { picker.launch(arrayOf("video/*")) }
    // With nothing to pick from, the change-video button goes straight to the file picker.
    val change = { if (recent.isEmpty()) browse() else sheet = true }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // The tile's name on the main screen too (#146).
        SubScreenHeader("Play a video", onBack)

        XrCard(Modifier.tourAnchor("sbs.video"), raised = true, radius = 24.dp, padding = 18.dp) {
            val playing = state as? SbsSession.State.Playing
            val current = recent.firstOrNull { it.uri == lastUri }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Thumbnail(lastUri, sbs, width = 96.dp)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        playing?.title ?: lastTitle.ifEmpty { "No video chosen" },
                        color = Xr.Text, fontSize = XrType.BodyLarge, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        when (val s = state) {
                            is SbsSession.State.Playing -> listOfNotNull(
                                if (s.paused) "Paused" else "Playing",
                                s.frame?.let(::layoutName),
                                s.frame?.hdr?.takeIf { it != HdrTransfer.None }?.let { "${it.label} → SDR" },
                            ).joinToString(" · ")
                            is SbsSession.State.Preparing -> s.step.replaceFirstChar { it.uppercase() } + "…"
                            SbsSession.State.Restoring -> "Restoring the display mode…"
                            SbsSession.State.Idle -> when {
                                lastUri == null -> "Pick a file to play on the glasses"
                                // The reason is under it, in red (#90): not "Ready".
                                failure != null -> "Did not play"
                                current?.resumeAtMs?.let { it > 0 } == true -> "Resumes at ${clock(current.resumeAtMs)}"
                                current?.durationMs?.let { it > 0 } == true -> clock(current.durationMs)
                                else -> "Ready"
                            }
                        },
                        color = Xr.TextDim, fontSize = XrType.Small, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp),
                    )
                }
                Spacer(Modifier.width(10.dp))
                IconSquare(Icons.Filled.SwapHoriz, "Change video", size = 44.dp, tint = Xr.Accent, background = Xr.AccentSoft) { change() }
            }

            when (val s = state) {
                SbsSession.State.Idle -> {
                    // Why the last try did not play (#90): without it the user tries again and again.
                    failure?.let { Text(it, color = Xr.Bad, fontSize = XrType.Body, modifier = Modifier.padding(top = 12.dp)) }
                    Spacer(Modifier.height(14.dp))
                    when {
                        lastUri == null -> PrimaryButton("Choose a video", Icons.Filled.FolderOpen) { change() }
                        sessionActive -> PrimaryButton("Play on the glasses", Icons.Filled.PlayArrow) { sbs.start() }
                        // No session (#146): one tap starts it and then the film.
                        startingSession || session is SessionManager.State.Starting -> PrimaryButton("Starting the session…", enabled = false) {}
                        // The session is stopping: as on the main screen.
                        session == SessionManager.State.Restoring -> PrimaryButton("Working…", enabled = false) {}
                        display == null -> PrimaryButton("Plug in the glasses", enabled = false) {}
                        heldBy != null -> {
                            PrimaryButton("Start session and play", Icons.Filled.PlayArrow, enabled = false) {}
                            Text("The glasses are in use by $heldBy. Stop its session there to start here.", color = Xr.TextDim, fontSize = XrType.Small, modifier = Modifier.padding(top = 8.dp))
                        }
                        else -> {
                            PrimaryButton("Start session and play", Icons.Filled.PlayArrow) { sbs.startWithSession() }
                            Text("The glasses blink for a few seconds while they switch.", color = Xr.TextDim, fontSize = XrType.Small, modifier = Modifier.padding(top = 8.dp))
                        }
                    }
                }
                is SbsSession.State.Preparing -> {
                    Spacer(Modifier.height(8.dp))
                    QuietButton("Cancel", Modifier.fillMaxWidth()) { sbs.stop() }
                }
                is SbsSession.State.Playing -> {
                    Spacer(Modifier.height(6.dp))
                    SeekBar(s.positionMs, s.durationMs) { sbs.seekTo(it) }
                    Row(Modifier.fillMaxWidth()) {
                        Text(clock(s.positionMs), color = Xr.TextDim, fontSize = XrType.Caption, fontFamily = XrType.Readout)
                        Spacer(Modifier.weight(1f))
                        Text("−" + clock((s.durationMs - s.positionMs).coerceAtLeast(0)), color = Xr.TextDim, fontSize = XrType.Caption, fontFamily = XrType.Readout)
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Pill("−10 s", modifier = Modifier.weight(1f)) { sbs.seekBy(-10_000) }
                        Pill(if (s.paused) "Play" else "Pause", selected = true, modifier = Modifier.weight(1f)) { sbs.togglePause() }
                        Pill("+10 s", modifier = Modifier.weight(1f)) { sbs.seekBy(10_000) }
                        Pill("Stop", modifier = Modifier.weight(1f)) { sbs.stop() }
                    }
                    Text("The phone shows the film remote while it plays; tap on the glasses pauses too.", color = Xr.TextDim, fontSize = XrType.Caption, modifier = Modifier.padding(top = 10.dp))
                }
                SbsSession.State.Restoring -> Unit
            }
        }

        XrCard(Modifier.tourAnchor("sbs.format")) {
            SectionLabel("Format")
            Spacer(Modifier.height(10.dp))
            // Plain names, with the usual name as a hint under each (#146).
            SegmentedGrid(
                SbsSession.Format.entries.map { it.ordinal to it.label }, selected = format.ordinal, columns = 2,
                hints = SbsSession.Format.entries.associate { it.ordinal to it.short },
            ) { i -> sbs.setFormat(SbsSession.Format.entries[i]) }
            val playing = state as? SbsSession.State.Playing
            Text(
                when (format) {
                    SbsSession.Format.Auto -> "Side by side, told apart by shape: 32:9 and wider plays as full SBS, anything else as half SBS. Pick Top and bottom or Normal 2D yourself." +
                        (playing?.takeIf { it.videoWidth > 0 }?.let { " This one: ${it.videoWidth} × ${it.videoHeight} → ${if (it.videoWidth.toFloat() / it.videoHeight >= 3f) "full" else "half"} SBS." } ?: "")
                    SbsSession.Format.Full -> "Full SBS: two full-width views side by side (3840 × 1080 or similar). Shown as is."
                    SbsSession.Format.Half -> "Half SBS: both views squeezed into a normal frame. Each half is stretched back to its true width."
                    SbsSession.Format.TopBottom -> "Top-bottom: the top view goes to the left eye. Squeezed (half) and full files are told apart by shape."
                    SbsSession.Format.Mono -> "A normal 2D film: the same picture in both eyes, like a big flat screen."
                    SbsSession.Format.Immersive -> "A normal 2D film turned into 3D: a depth model estimates how far everything is and each eye gets its own view."
                },
                color = Xr.TextDim, fontSize = XrType.Caption, modifier = Modifier.padding(top = 8.dp, bottom = 6.dp),
            )
            // Glasses the app can't put in 3D themselves: say how, rather than show a squashed pair.
            val caps by app.glasses.capabilities.collectAsStateWithLifecycle()
            val glassesDisplay by app.displays.display.collectAsStateWithLifecycle()
            // The link's state too: without it the app can't switch the glasses to 3D either.
            val link = glassesControlInputs(app)
            // The session's: a Start tries 3D again on a phone that did not show it (#199).
            val sessionNow by app.session.state.collectAsStateWithLifecycle()
            val sbsReason = remember(caps, glassesDisplay, sessionNow, *link) { app.session.canvasUnavailable(dev.nargarnd.xrbuddy.glasses.Canvas.Sbs3D) }
            if (format != SbsSession.Format.Mono && sbsReason != null) {
                Text("To see it in 3D: ${sbsReason.replaceFirstChar { it.lowercase() }}.", color = Xr.Warn, fontSize = XrType.Small, modifier = Modifier.padding(bottom = 6.dp))
            }
            // AI 3D on a phone that can only run the depth model slowly: say so (it still plays).
            // On a phone where it gives no usable depth at all (#196), the film plays flat.
            val depthFallback by dev.nargarnd.xrbuddy.media.depth.DepthPerf.fallback.collectAsStateWithLifecycle()
            val depthOff = remember(depthFallback) { dev.nargarnd.xrbuddy.media.depth.DepthPerf.broken(dev.nargarnd.xrbuddy.media.depth.DepthEngine.Profile.Video) }
            val depthSlow = remember(format, depthFallback) { dev.nargarnd.xrbuddy.media.depth.DepthPerf.tooSlow(dev.nargarnd.xrbuddy.media.depth.DepthEngine.Profile.Video) }
            if (format == SbsSession.Format.Immersive && depthOff != null) {
                Text("$depthOff: AI 3D shows the film flat.", color = Xr.Warn, fontSize = XrType.Small, modifier = Modifier.padding(bottom = 6.dp))
            } else if (format == SbsSession.Format.Immersive && depthSlow != null) {
                Text("$depthSlow: the 3D will lag behind the picture.", color = Xr.Warn, fontSize = XrType.Small, modifier = Modifier.padding(bottom = 6.dp))
            }
            if (format == SbsSession.Format.Immersive) {
                Segmented(SbsSession.Strength.entries.map { it.ordinal to it.label }, selected = strength.ordinal) { i -> app.setDepthStrength(SbsSession.Strength.entries[i]) }
                Spacer(Modifier.height(8.dp))
            }
            Divider()
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Zoom", color = Xr.Text, fontSize = XrType.Body)
                    Text("Crops into the picture; 1.0× shows all of it", color = Xr.TextDim, fontSize = XrType.Caption)
                }
                Pill("−") { sbs.setZoom(zoom - 0.1f) }
                Text("%.1f×".format(zoom), color = Xr.Text, fontSize = XrType.Body, fontFamily = XrType.Readout, modifier = Modifier.padding(horizontal = 10.dp))
                Pill("+") { sbs.setZoom(zoom + 0.1f) }
            }
            Divider()
            ToggleRow("Back to Standard when it ends", autoRevert, caption = "Off keeps the glasses in 3D; the notification has a Back to Standard button") { sbs.setAutoRevert(it) }
        }

        Text(
            "Playing switches the glasses to 3D (the display blinks, the session restarts) and switches back when done. Meanwhile the phone is the film's remote, and the glasses show no cursor.",
            color = Xr.TextDim, fontSize = XrType.Small, modifier = Modifier.padding(horizontal = 4.dp),
        )
    }

    if (sheet) {
        ChangeVideoSheet(
            sbs = sbs, recent = recent, current = (state as? SbsSession.State.Playing)?.let { lastUri } ?: lastUri,
            playing = state is SbsSession.State.Playing || state is SbsSession.State.Preparing,
            onPick = { sbs.choose(it); sheet = false },
            onBrowse = { sheet = false; browse() },
            onDismiss = { sheet = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChangeVideoSheet(
    sbs: SbsSession,
    recent: List<SbsSession.Recent>,
    current: Uri?,
    playing: Boolean,
    onPick: (Uri) -> Unit,
    onBrowse: () -> Unit,
    onDismiss: () -> Unit,
) {
    LaunchedEffect(Unit) { sbs.refreshRecent() }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Xr.Surface) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).navigationBarsPadding().padding(bottom = 16.dp)) {
            Text(if (playing) "Change video" else "Choose a video", color = Xr.Text, fontSize = XrType.TitleSmall, fontWeight = FontWeight.ExtraBold)
            if (playing) Text("The new one replaces the film that plays; the glasses stay in 3D.", color = Xr.TextDim, fontSize = XrType.Small, modifier = Modifier.padding(top = 4.dp))
            Spacer(Modifier.height(12.dp))
            recent.forEach { r ->
                val isCurrent = r.uri == current
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(if (isCurrent) Xr.AccentSoft else Color.Transparent)
                        .clickable(role = Role.Button) { onPick(r.uri) }.padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Thumbnail(r.uri, sbs, width = 84.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(r.title, color = if (isCurrent) Xr.Accent else Xr.Text, fontSize = XrType.Body, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            listOfNotNull(
                                r.durationMs.takeIf { it > 0 }?.let(::clock),
                                when {
                                    isCurrent && playing -> "playing"
                                    r.watched -> "watched"
                                    r.resumeAtMs > 0 -> "resume at ${clock(r.resumeAtMs)}"
                                    else -> null
                                },
                            ).joinToString(" · "),
                            color = Xr.TextDim, fontSize = XrType.Caption,
                        )
                        if (r.durationMs > 0 && r.positionMs > 0) {
                            Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(Xr.Line)) {
                                Box(Modifier.fillMaxHeight().fillMaxWidth((r.positionMs.toFloat() / r.durationMs).coerceIn(0f, 1f)).background(Xr.Accent))
                            }
                        }
                    }
                    if (!isCurrent || !playing) {
                        Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) { sbs.forget(r.uri) }, contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.Close, "Remove from the list", Modifier.size(18.dp), tint = Xr.TextDim)
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Pill("Browse files…", dashed = true, modifier = Modifier.fillMaxWidth()) { onBrowse() }
        }
    }
}

/** A 16:9 frame of [uri], or a film icon while it loads or when it can't be read. */
@Composable
private fun Thumbnail(uri: Uri?, sbs: SbsSession, width: Dp) {
    val bmp by produceState<Bitmap?>(null, uri) { value = uri?.let { sbs.thumbnail(it) } }
    Box(
        Modifier.width(width).aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)).background(Xr.Line),
        contentAlignment = Alignment.Center,
    ) {
        val b = bmp
        if (b != null) Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(Icons.Filled.Movie, null, Modifier.size(22.dp), tint = Xr.TextFaint)
    }
}

/** Position slider: follows playback, seeks once on release. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SeekBar(positionMs: Long, durationMs: Long, onSeek: (Long) -> Unit) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    val max = durationMs.coerceAtLeast(1).toFloat()
    Slider(
        value = dragging ?: positionMs.toFloat().coerceIn(0f, max),
        onValueChange = { dragging = it },
        onValueChangeFinished = { dragging?.let { onSeek(it.toLong()) }; dragging = null },
        valueRange = 0f..max,
        enabled = durationMs > 0,
        thumb = { Box(Modifier.size(16.dp).background(Xr.Accent, RoundedCornerShape(50))) },
        track = { st ->
            SliderDefaults.Track(
                sliderState = st, modifier = Modifier.height(4.dp), thumbTrackGapSize = 0.dp, drawStopIndicator = null,
                colors = SliderDefaults.colors(activeTrackColor = Xr.Accent, inactiveTrackColor = Xr.Border, disabledInactiveTrackColor = Xr.Line),
            )
        },
    )
}

private fun layoutName(f: StereoFrame): String = when (f.layout) {
    EyeLayout.SideBySide -> "side by side"
    EyeLayout.TopBottom -> "top-bottom"
    EyeLayout.Mono -> if (f.immersive > 0f) "AI 3D" else "2D"
}

internal fun clock(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
