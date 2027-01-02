package dev.nargarnd.xrbuddy.trackpad

import android.view.HapticFeedbackConstants
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.text.UiText
import dev.nargarnd.xrbuddy.ui.theme.LocalRemoteWide
import dev.nargarnd.xrbuddy.ui.theme.RemoteAction
import dev.nargarnd.xrbuddy.ui.theme.RemoteHints
import dev.nargarnd.xrbuddy.ui.theme.RemoteScaffold
import dev.nargarnd.xrbuddy.ui.theme.RemoteSurface
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Forward10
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
import dev.nargarnd.xrbuddy.ui.theme.RadioRow
import dev.nargarnd.xrbuddy.ui.theme.SectionLabel
import dev.nargarnd.xrbuddy.ui.theme.Segmented
import dev.nargarnd.xrbuddy.ui.theme.ValueSlider
import dev.nargarnd.xrbuddy.ui.theme.Xr
import dev.nargarnd.xrbuddy.ui.theme.XrCard
import dev.nargarnd.xrbuddy.ui.theme.XrType
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import dev.nargarnd.xrbuddy.util.text
import kotlinx.coroutines.delay

private enum class Panel { Volume, Tracks, Strength }

/** How long the film remote waits for the second Back that stops the film (#142). */
private const val BACK_AGAIN_MS = 3_000L

/**
 * While [open], a tap with one finger that no control takes closes the open panel (#142). A tap with
 * more fingers is the surface's Back or Play/Pause ([fingerTaps]), not also a close (#143).
 */
private fun Modifier.tapToClose(open: Boolean, close: () -> Unit): Modifier =
    if (!open) this else pointerInput(Unit) {
        awaitEachGesture {
            // A control under the finger took the touch: not a tap on the empty area.
            val down = awaitFirstDown()
            var fingers = 1
            var moved = false
            while (true) {
                val e = awaitPointerEvent()
                fingers = maxOf(fingers, e.changes.count { it.pressed })
                e.changes.firstOrNull { it.id == down.id }?.let { if ((it.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true }
                if (e.changes.none { it.pressed }) break
            }
            if (fingers == 1 && !moved) close()
        }
    }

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
 * The phone while a film plays in the SBS player (#36), in place of the trackpad, in the layout all
 * session remotes share ([RemoteScaffold], #143): Stop film at the top; the film and its seek bar;
 * −10 s, +10 s, the glasses' volume and the AI 3D strength; Back, Play/Pause and the tracks (audio,
 * subtitles, a subtitle file). Back closes an open panel, else a second Back stops (#142). No
 * cursor on the glasses meanwhile.
 */
@Composable
internal fun FilmRemote(app: XrBuddyApp) {
    val sbs = app.sbs
    val state by sbs.state.collectAsStateWithLifecycle()
    val lastTitle by sbs.lastTitle.collectAsStateWithLifecycle()
    val format by sbs.format.collectAsStateWithLifecycle()
    val strength by sbs.strength.collectAsStateWithLifecycle()
    val tracks by sbs.tracks.collectAsStateWithLifecycle()
    val glasses by app.glasses.state.collectAsStateWithLifecycle()
    val caps by app.glasses.capabilities.collectAsStateWithLifecycle()
    val session by app.session.state.collectAsStateWithLifecycle()
    val locked by app.session.lock.locked.collectAsStateWithLifecycle()
    val playing = state as? SbsSession.State.Playing
    var panel by remember { mutableStateOf<Panel?>(null) }
    var note by remember { mutableStateOf<UiText?>(null) }
    val pickSubtitles = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) note = sbs.loadSubtitles(uri)
    }
    // Back closes an open panel first (#142). With no panel, the first Back only asks: a Back meant
    // for a panel, or a stray press on a phone held without a look, must not end the film. A second
    // Back within BACK_AGAIN_MS stops it (the position is kept for Resume).
    var backArmed by remember { mutableStateOf(false) }
    LaunchedEffect(backArmed) { if (backArmed) { delay(BACK_AGAIN_MS); backArmed = false } }
    fun backPress() {
        when {
            panel != null -> { app.log.log("Film remote: Back closes the ${panel?.name?.lowercase()} panel"); panel = null }
            backArmed -> { app.log.log("Film remote: Back again; stopping the film"); backArmed = false; sbs.stop() }
            else -> { app.log.log("Film remote: Back once; press again to stop the film"); backArmed = true }
        }
    }
    BackHandler { backPress() }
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

    val volumeReason = if (caps.volume) null else glasses.marketName.let {
        if (it.isEmpty()) stringResource(R.string.film_no_volume) else stringResource(R.string.film_no_volume_on, it)
    }
    // The format's usual name, as the video page shows it under the plain name (#146).
    val pill = if (format == SbsSession.Format.Immersive) "${stringResource(format.short)} · ${stringResource(strength.label)}" else stringResource(format.short)
    val ai3d = format == SbsSession.Format.Immersive
    val notYet = if (playing == null) stringResource(R.string.film_not_yet) else null
    val view = LocalView.current
    fun toggle(p: Panel) { note = null; backArmed = false; panel = if (panel == p) null else p }

    TourHost(tour, enabled = playing?.paused == true && !locked, modifier = Modifier.fillMaxSize()) {
        // The shared layout of the session remotes (#143): Stop at the top, the film's place in the
        // middle, four tools, then Back, Play/Pause and the tracks in the trackpad's places.
        RemoteScaffold(
            paneTitle = UiText(R.string.film_title),
            status = pill, statusOn = playing != null,
            exit = RemoteAction(Icons.Filled.Stop, stringResource(R.string.film_stop)) { sbs.stop() },
            lockEnabled = session is SessionManager.State.Active, lockDescription = stringResource(R.string.film_lock),
            lockModifier = Modifier.tourAnchor("film.lock"), onLock = { app.session.lockRequested(onTrackpad = true) },
            tools = listOf(
                RemoteAction(Icons.Filled.Replay10, stringResource(R.string.video_back_10), unavailable = notYet) { sbs.seekBy(-10_000) },
                RemoteAction(Icons.Filled.Forward10, stringResource(R.string.video_forward_10), unavailable = notYet) { sbs.seekBy(10_000) },
                RemoteAction(
                    Icons.AutoMirrored.Filled.VolumeUp, stringResource(R.string.glasses_volume), unavailable = volumeReason, selected = panel == Panel.Volume,
                    modifier = Modifier.tourAnchor("film.volume"),
                ) { toggle(Panel.Volume) },
                // Strength means something only when the film is turned into 3D: greyed, with why, else.
                RemoteAction(
                    Icons.Filled.ViewInAr, if (ai3d) stringResource(R.string.film_strength_tool, stringResource(strength.label)) else stringResource(R.string.film_strength_tool_off),
                    unavailable = if (ai3d) null else stringResource(R.string.film_strength_unavailable), selected = panel == Panel.Strength,
                ) { toggle(Panel.Strength) },
            ),
            back = RemoteAction(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back)) { backPress() },
            main = RemoteAction(
                if (playing?.paused == false) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (playing?.paused == false) stringResource(R.string.video_button_pause) else stringResource(R.string.video_button_play),
                unavailable = notYet, modifier = Modifier.tourAnchor("film.play"),
            ) { sbs.togglePause() },
            list = RemoteAction(
                Icons.Filled.ClosedCaption, stringResource(R.string.film_tracks), unavailable = notYet, selected = panel == Panel.Tracks,
                modifier = Modifier.tourAnchor("film.tracks"),
            ) { toggle(Panel.Tracks) },
            locked = locked,
            // A subtitle file's note shows in the tracks panel while it is open.
            message = if (backArmed) stringResource(R.string.film_back_again) else note?.takeIf { panel != Panel.Tracks }?.text(),
        ) {
            // Two fingers: Back; three: Play/Pause, as on the other remotes. One finger does nothing:
            // a stray touch on a phone held without a look must not pause or seek (#143).
            RemoteSurface(Modifier.fingerTaps(
                onTwo = { view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK); backPress() },
                // The film's state now: the gesture's handler outlives a redraw, so not the value read then.
                onThree = { if (sbs.state.value is SbsSession.State.Playing) { view.performHapticFeedback(HapticFeedbackConstants.CONFIRM); sbs.togglePause() } },
            )) {
                // The film at the top; a panel docks under it in the room that is left (it scrolls),
                // so it never covers the seek bar (#142). The wide layout's surface is low: the film takes
                // less of it there, so that a panel has room under it (#189).
                val wide = LocalRemoteWide.current
                Column(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = if (wide) 12.dp else 20.dp)) {
                    Column(Modifier.fillMaxWidth().tapToClose(panel != null) { panel = null }, verticalArrangement = Arrangement.spacedBy(if (wide) 12.dp else 18.dp)) {
                        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                playing?.title ?: lastTitle, color = Xr.Text, fontSize = XrType.TitleSmall, fontWeight = FontWeight.Bold,
                                maxLines = if (wide) 1 else 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, letterSpacing = (-0.01).em,
                            )
                            Text(
                                when (val s = state) {
                                    is SbsSession.State.Playing -> if (s.paused) stringResource(R.string.video_paused) else stringResource(R.string.film_playing)
                                    is SbsSession.State.Preparing -> s.step.text()
                                    else -> ""
                                },
                                color = Xr.TextDim, fontSize = XrType.Small, textAlign = TextAlign.Center,
                            )
                        }
                        Column {
                            SeekBar(playing?.positionMs ?: 0L, playing?.durationMs ?: 0L) { sbs.seekTo(it) }
                            Row(Modifier.fillMaxWidth()) {
                                Text(clock(playing?.positionMs ?: 0L), color = Xr.TextDim, fontSize = XrType.Caption, fontFamily = XrType.Readout)
                                Spacer(Modifier.weight(1f))
                                Text("−" + clock(((playing?.durationMs ?: 0L) - (playing?.positionMs ?: 0L)).coerceAtLeast(0)), color = Xr.TextDim, fontSize = XrType.Caption, fontFamily = XrType.Readout)
                            }
                        }
                    }
                    Box(Modifier.fillMaxWidth().weight(1f).tapToClose(panel != null) { panel = null }) {
                        when (panel) {
                            Panel.Volume -> XrCard(Modifier.align(Alignment.BottomCenter).padding(top = 12.dp).blockTaps(), raised = true, padding = 16.dp) {
                                // The model's own range (15 on the Beast, 8 on the older VITURE models).
                                val max = caps.volumeMax.coerceAtLeast(1)
                                ValueSlider(
                                    stringResource(R.string.film_volume), glasses.volume.coerceIn(0, max).toFloat(), 0f..max.toFloat(), max - 1,
                                    valueText = { "${it.toInt()}/$max" },
                                ) { app.glasses.setVolume(it.toInt()) }
                            }
                            Panel.Strength -> XrCard(Modifier.align(Alignment.BottomCenter).padding(top = 12.dp).blockTaps(), raised = true, padding = 16.dp) {
                                SectionLabel(stringResource(R.string.film_strength), Modifier.padding(start = 4.dp, bottom = 8.dp))
                                Segmented(SbsSession.Strength.entries.map { it.ordinal to stringResource(it.label) }, selected = strength.ordinal, modifier = Modifier.fillMaxWidth()) { i ->
                                    app.setDepthStrength(SbsSession.Strength.entries[i])
                                }
                            }
                            // As tall as its rows, up to the room under the film; then it scrolls.
                            Panel.Tracks -> XrCard(Modifier.align(Alignment.BottomCenter).padding(top = 12.dp).blockTaps(), raised = true, padding = 16.dp) {
                                Column(Modifier.verticalScroll(rememberScrollState())) {
                                    if (tracks.audio.isNotEmpty()) {
                                        SectionLabel(stringResource(R.string.film_audio), Modifier.padding(start = 4.dp, bottom = 6.dp))
                                        tracks.audio.forEach { t -> RadioRow(t.label.text(), t.selected) { sbs.selectTrack(C.TRACK_TYPE_AUDIO, t.key) } }
                                        Divider(Modifier.padding(vertical = 8.dp))
                                    }
                                    SectionLabel(stringResource(R.string.film_subtitles), Modifier.padding(start = 4.dp, bottom = 6.dp))
                                    RadioRow(stringResource(R.string.film_subtitles_off), tracks.textOff) { sbs.selectTrack(C.TRACK_TYPE_TEXT, null) }
                                    tracks.text.forEach { t -> RadioRow(t.label.text(), t.selected) { sbs.selectTrack(C.TRACK_TYPE_TEXT, t.key) } }
                                    Row(
                                        Modifier.fillMaxWidth().padding(top = 4.dp).heightIn(min = 52.dp).clip(RoundedCornerShape(12.dp))
                                            .border(1.dp, Xr.Border, RoundedCornerShape(12.dp))
                                            .clickable(role = Role.Button) { note = null; pickSubtitles.launch(arrayOf("*/*")) }
                                            .padding(horizontal = 12.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Icon(Icons.Filled.CreateNewFolder, null, Modifier.size(20.dp), tint = Xr.Accent)
                                        Column {
                                            Text(stringResource(R.string.film_subtitles_load), color = Xr.Accent, fontSize = XrType.Body, fontWeight = FontWeight.Medium)
                                            Text(stringResource(R.string.film_subtitles_types), color = Xr.TextDim, fontSize = XrType.Caption)
                                        }
                                    }
                                    note?.let { Text(it.text(), color = Xr.Warn, fontSize = XrType.Small, modifier = Modifier.padding(top = 8.dp, start = 4.dp)) }
                                }
                            }
                            null -> RemoteHints(listOf(stringResource(R.string.remote_hint_back), stringResource(R.string.film_hint_play)), label = stringResource(R.string.film_hints), modifier = Modifier.align(Alignment.BottomCenter))
                        }
                    }
                }
            }
        }
    }
}

/**
 * Taps with two and with three fingers on a remote's surface (#143): the same gestures as on the
 * trackpad. A tap is all fingers up within [FINGER_TAP_MS], none of them moved. The touches are not
 * consumed, so the seek bar under them still works.
 */
private fun Modifier.fingerTaps(onTwo: () -> Unit, onThree: () -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val first = awaitFirstDown(requireUnconsumed = false)
        val origin = mutableMapOf(first.id to first.position)
        var fingers = 1
        var moved = false
        while (true) {
            val e = awaitPointerEvent()
            for (c in e.changes) {
                if (c.pressed && c.id !in origin) origin[c.id] = c.position
                val o = origin[c.id]
                if (o != null && (c.position - o).getDistance() > viewConfiguration.touchSlop) moved = true
            }
            fingers = maxOf(fingers, e.changes.count { it.pressed })
            if (e.changes.none { it.pressed }) {
                val quick = e.changes.maxOf { it.uptimeMillis } - first.uptimeMillis <= FINGER_TAP_MS
                if (!moved && quick) when (fingers) { 2 -> onTwo(); 3 -> onThree() }
                break
            }
        }
    }
}

private const val FINGER_TAP_MS = 400L
