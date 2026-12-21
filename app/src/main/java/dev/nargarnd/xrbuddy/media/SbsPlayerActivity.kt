package dev.nargarnd.xrbuddy.media

import android.os.Bundle
import android.view.Display
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.media3.common.text.Cue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.ui.theme.Xr
import dev.nargarnd.xrbuddy.ui.theme.XrTheme
import kotlinx.coroutines.delay
import dev.nargarnd.xrbuddy.ui.theme.XrType

/**
 * The screen half of the SBS player: a black fullscreen activity on the glasses display holding
 * the video surface. All state lives in [SbsSession]; the phone is the remote. Tap = play/pause,
 * Back = stop. Text is drawn once per half so each eye sees it.
 */
class SbsPlayerActivity : ComponentActivity() {

    private val app by lazy { XrBuddyApp.from(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (display.displayId == Display.DEFAULT_DISPLAY) {
            // Tasks migrate to the phone when the glasses display drops; never show the video there.
            app.log.log("SBS player landed on the phone display; closing")
            finishAndRemoveTask()
            return
        }
        current = this
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { app.sbs.stop() }
        })
        setContent { XrTheme { SbsPlayerScreen(app.sbs) } }
    }

    override fun onResume() {
        super.onResume()
        if (display.displayId == Display.DEFAULT_DISPLAY) { finishAndRemoveTask(); return }
        app.session.onPlayerShown(display.displayId)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (current === this) {
            current = null
            app.session.onPlayerShown(null)
            app.sbs.onPlayerActivityGone()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> { app.sbs.togglePause(); return true }
                KeyEvent.KEYCODE_MEDIA_PLAY -> { app.sbs.player?.play(); return true }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> { app.sbs.player?.pause(); return true }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> { app.sbs.seekBy(-10_000); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { app.sbs.seekBy(10_000); return true }
                KeyEvent.KEYCODE_MEDIA_STOP -> { app.sbs.stop(); return true }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    companion object {
        @Volatile var current: SbsPlayerActivity? = null
    }
}

@Composable
private fun SbsPlayerScreen(sbs: SbsSession) {
    val state by sbs.state.collectAsStateWithLifecycle()
    val playing = state as? SbsSession.State.Playing
    val depth by sbs.depth.collectAsStateWithLifecycle()
    var overlay by remember { mutableStateOf(true) }
    LaunchedEffect(overlay, playing?.paused) {
        if (overlay && playing?.paused != true) { delay(2_500); overlay = false }
    }

    Box(
        Modifier.fillMaxSize().background(Xr.Black)
            .pointerInput(Unit) { detectTapGestures { sbs.togglePause(); overlay = true } },
    ) {
        AndroidView(
            // The view letterboxes each eye itself; the surface covers the whole display.
            factory = { ctx -> StereoView(ctx).apply { onSurface = sbs::attachSurface } },
            update = { view -> view.frame = playing?.frame; view.depth = depth },
            onRelease = { view -> view.release()?.let(sbs::detachSurface) },
            modifier = Modifier.fillMaxSize(),
        )
        // Above the title and clock while they show (paused, or just after a tap), not under them.
        Subtitles(sbs, raised = overlay || playing == null || playing.paused)
        if (overlay || playing == null || playing.paused) {
            // One copy per eye.
            Row(Modifier.fillMaxSize()) {
                repeat(2) {
                    Box(Modifier.weight(1f).fillMaxSize().padding(bottom = 48.dp), contentAlignment = Alignment.BottomCenter) {
                        // On a dark pill, as the subtitles have a box: a bright scene must not hide them (#154).
                        Column(
                            Modifier.clip(RoundedCornerShape(16.dp)).background(Xr.Scrim).padding(horizontal = 20.dp, vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            when (val s = state) {
                                is SbsSession.State.Playing -> {
                                    Text(s.title, color = Xr.Text, fontSize = XrType.TitleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                    // No "tap to play": the glasses show no pointer during a film, the phone is the remote.
                                    Text(
                                        "${clock(s.positionMs)} / ${clock(s.durationMs)}" + if (s.paused) "  ·  paused" else "",
                                        color = Xr.TextMuted, fontSize = XrType.BodyLarge,
                                    )
                                }
                                is SbsSession.State.Preparing -> Text(s.step.replaceFirstChar { it.uppercase() } + "…", color = Xr.TextDim, fontSize = XrType.BodyLarge)
                                else -> Text("Loading…", color = Xr.TextDim, fontSize = XrType.BodyLarge)
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * The film's subtitles, drawn once per eye at the same place in each half, so they sit at the
 * glasses' screen depth whatever the format. Text cues go at the bottom of each half (at the top
 * when the file places them in its upper half); picture cues (PGS) keep their size.
 */
@Composable
private fun Subtitles(sbs: SbsSession, raised: Boolean) {
    val cues by sbs.cues.collectAsStateWithLifecycle()
    if (cues.isEmpty()) return
    val (top, bottom) = cues.partition { it.line != Cue.DIMEN_UNSET && it.lineType == Cue.LINE_TYPE_FRACTION && it.line < 0.5f }
    Row(Modifier.fillMaxSize()) {
        repeat(2) {
            BoxWithConstraints(Modifier.weight(1f).fillMaxSize().padding(start = 48.dp, end = 48.dp, top = 56.dp, bottom = if (raised) 156.dp else 56.dp)) {
                val eyeWidth = maxWidth
                if (top.isNotEmpty()) CueStack(top, eyeWidth, Modifier.align(Alignment.TopCenter))
                if (bottom.isNotEmpty()) CueStack(bottom, eyeWidth, Modifier.align(Alignment.BottomCenter))
            }
        }
    }
}

@Composable
private fun CueStack(cues: List<Cue>, eyeWidth: androidx.compose.ui.unit.Dp, modifier: Modifier) {
    val style = TextStyle(
        color = Xr.SubtitleText, fontSize = XrType.Headline, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center, lineHeight = 34.sp,
        shadow = Shadow(Xr.SubtitleShadow, Offset(0f, 2f), blurRadius = 6f),
    )
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        cues.forEach { cue ->
            val bitmap = cue.bitmap
            val text = cue.text
            if (bitmap != null) {
                val width = if (cue.size != Cue.DIMEN_UNSET) eyeWidth * cue.size else with(LocalDensity.current) { bitmap.width.toDp() }
                Image(bitmap.asImageBitmap(), null, Modifier.width(width))
            } else if (!text.isNullOrBlank()) {
                Text(text.toString(), style = style, modifier = Modifier.background(Xr.SubtitleBox).padding(horizontal = 8.dp, vertical = 2.dp))
            }
        }
    }
}

private fun clock(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
