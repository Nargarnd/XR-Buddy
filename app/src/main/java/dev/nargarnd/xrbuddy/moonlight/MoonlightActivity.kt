package dev.nargarnd.xrbuddy.moonlight

import android.content.Intent
import android.os.Bundle
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.NvApp
import com.limelight.preferences.AddComputerManually
import com.limelight.preferences.PreferenceConfiguration
import com.limelight.preferences.StreamSettings
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.XrBuddyApp
import androidx.compose.ui.platform.LocalContext
import dev.nargarnd.xrbuddy.glasses.Canvas
import dev.nargarnd.xrbuddy.ui.theme.PrimaryButton
import dev.nargarnd.xrbuddy.ui.theme.SectionLabel
import dev.nargarnd.xrbuddy.ui.theme.Xr
import dev.nargarnd.xrbuddy.ui.theme.hudFrame
import dev.nargarnd.xrbuddy.ui.theme.glassesViewWidth
import dev.nargarnd.xrbuddy.ui.theme.XrTheme
import dev.nargarnd.xrbuddy.ui.theme.XrType
import dev.nargarnd.xrbuddy.ui.theme.consumeTaps
import dev.nargarnd.xrbuddy.ui.theme.LocalHudLook
import dev.nargarnd.xrbuddy.session.SessionManager
import androidx.compose.ui.semantics.Role
import dev.nargarnd.xrbuddy.util.text

/**
 * Moonlight on the glasses, "Cockpit library" (design canvas, Moonlight A): the PC, what it runs
 * and the list of PCs on the left; the game grid (or pairing / offline card) on the right, laid out
 * like Glasses Home. Hosts, pairing and app lists come from Artemis' services ([MoonlightModel]);
 * a game starts in Artemis' own stream activity on this display. Its settings and "add by IP"
 * screens are still Artemis' own.
 *
 * It also runs in a window of XR Space ([EXTRA_WINDOW], #132), on that window's display: there is
 * no way back to Glasses Home then (the window closes from its handle bar), and a stream asks for
 * the window's own size and rate ([MoonlightModel.WindowStream]). [MoonlightScreens] closes it
 * with its window, and never lets it stay on the phone: the space then closes the window.
 */
class MoonlightActivity : ComponentActivity() {

    private var model: MoonlightModel? = null

    /**
     * The display of the window of XR Space this library was started for ([EXTRA_WINDOW]); -1 from
     * Glasses Home. It names the window, also after the library came to another display.
     */
    val windowDisplayId: Int get() = intent?.getStringExtra(EXTRA_WINDOW)?.toIntOrNull() ?: -1

    /** Started for a window of XR Space. */
    val forWindow: Boolean get() = windowDisplayId >= 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = XrBuddyApp.from(this)
        if (forWindow) {
            // Its window's display went before it came up (Android put it on the phone), or its task
            // outlived the app's process and came back elsewhere: it is no window's library there.
            if (MoonlightScreens.misplaced(windowDisplayId, display.displayId)) {
                val here = display.displayId
                app.log.log("Moonlight: a window's library on display $here, not its window's ($windowDisplayId); closed")
                finishAndRemoveTask()
                // Started on a display of the glasses (Glasses Home's row): the library opens there
                // new, as Glasses Home's. Never on the phone.
                if (here != Display.DEFAULT_DISPLAY) startActivity(
                    Intent(this, MoonlightActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    android.app.ActivityOptions.makeBasic().setLaunchDisplayId(here).toBundle(),
                )
                return
            }
            app.log.log("XR Space: Moonlight on display ${display.displayId}")
            // Back does nothing: the window closes from its handle bar.
            onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) { override fun handleOnBackPressed() = Unit })
        }
        enableEdgeToEdge()
        val model = MoonlightModel(applicationContext, lifecycleScope, app.log::log).also { model = it }
        setContent {
            XrTheme {
                val state by model.state.collectAsStateWithLifecycle()
                // On the HUD's display the library goes through the HUD shader too: its controls
                // take their HUD forms (#149), as Glasses Home's do.
                val session by app.session.state.collectAsStateWithLifecycle()
                val settings by app.session.settings.collectAsStateWithLifecycle()
                val hud = SessionManager.hudLook(settings, session, display?.displayId)
                CompositionLocalProvider(LocalHudLook provides hud) {
                    MoonlightScreen(
                        state = state,
                        model = model,
                        window = windowStream(),
                        canPlay = { model.canPlayIn(windowStream()) },
                        onBack = if (forWindow) null else ({ finish() }),
                        onPlay = { pc, game -> model.play(this, pc, game, windowStream()) },
                        onAddComputer = { startActivity(Intent(this, AddComputerManually::class.java)) },
                        onSettings = { startActivity(Intent(this, StreamSettings::class.java)) },
                    )
                }
            }
        }
    }

    /** What a stream from a window asks for: the size and rate of the window's display now; null outside XR Space. */
    private fun windowStream(): MoonlightModel.WindowStream? {
        if (!forWindow) return null
        val mode = display.mode
        return MoonlightModel.WindowStream(display.displayId, mode.physicalWidth, mode.physicalHeight, mode.refreshRate)
    }

    override fun onStart() {
        super.onStart()
        model?.start()
    }

    override fun onStop() {
        super.onStop()
        model?.stop()
    }

    companion object {
        /** The library runs in a window of XR Space: the id of that window's display. */
        const val EXTRA_WINDOW = "dev.nargarnd.xrbuddy.moonlight.WINDOW"
    }
}

/** Below this width the library is laid out for a narrow window (a window of XR Space at 220 dpi is 1164 dp wide, at 240 dpi 1067). */
private val COMPACT_BELOW = 1100.dp
/** The narrowest game tile in a narrow window: five a row at 240 dpi, four at 260 and 280 (on the glasses' own display a tile is 132 dp). */
private val COMPACT_TILE = 104.dp

@Composable
private fun MoonlightScreen(
    state: MoonlightModel.State,
    model: MoonlightModel,
    /** In a window of XR Space: what a stream asks for there. */
    window: MoonlightModel.WindowStream?,
    /** Back to Glasses Home; null where there is none to go back to (a window of XR Space). */
    onBack: (() -> Unit)?,
    /** False when a stream can't start here; the model says why. Asked before a running game is quit for another. */
    canPlay: () -> Boolean,
    onPlay: (MoonlightModel.Pc, NvApp) -> Unit,
    onAddComputer: () -> Unit,
    onSettings: () -> Unit,
) {
    val pc = state.pc
    // Starting another game first quits the running one; ask before that.
    var confirmSwitch by remember { mutableStateOf<NvApp?>(null) }

    BoxWithConstraints(Modifier.fillMaxSize().background(Xr.Bg)) {
        // On the Wide canvas: the Standard view's width, in the centre where the user looks (#148).
        // Not on the 3D SBS canvas, as wide but two eyes.
        val glasses by XrBuddyApp.from(LocalContext.current).glasses.state.collectAsStateWithLifecycle()
        val viewWidth = if (Canvas.of(glasses.displayMode) == Canvas.UltraWide) glassesViewWidth(maxWidth, maxHeight) else maxWidth
        // A window of XR Space at a large Text size is narrower than the glasses' own display: less
        // margin, a narrower left column, and as many game tiles a row as fit.
        val compact = viewWidth < COMPACT_BELOW
        Row(
            Modifier.align(Alignment.Center).width(viewWidth).fillMaxHeight()
                .padding(horizontal = if (compact) 36.dp else 64.dp, vertical = if (compact) 32.dp else 56.dp),
            horizontalArrangement = Arrangement.spacedBy(if (compact) 36.dp else 64.dp),
        ) {
            // ---- left column: PC, now playing, computers
            Column(
                // It scrolls when it is too low for its content (a low window, a second PC, a message);
                // when the content fits, the weight below still puts the computers at the bottom.
                Modifier.width(if (compact) 280.dp else 347.dp).fillMaxHeight().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                if (onBack != null) Row(
                    Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onBack).padding(end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, null, Modifier.size(18.dp), tint = Xr.TextDim)
                    Text(stringResource(R.string.on_glasses_home), color = Xr.TextDim, fontSize = XrType.Body, fontWeight = FontWeight.SemiBold)
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        pc?.name ?: stringResource(R.string.moonlight_name), color = Xr.Text, fontSize = if (compact) XrType.Display else XrType.PcName, fontWeight = FontWeight.ExtraBold,
                        letterSpacing = (-0.03).em, lineHeight = if (compact) 36.sp else 46.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    val (dot, status) = statusOf(pc, state.ready)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(Modifier.size(10.dp).clip(CircleShape).background(dot))
                        Text(stringResource(status), color = Xr.TextMuted, fontSize = XrType.BodyLarge)
                    }
                    StreamReadout(window)
                }
                val running = state.running
                if (pc != null && running != null) {
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Xr.Surface).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        SectionLabel(stringResource(R.string.moonlight_playing))
                        Text(running.appName, color = Xr.Text, fontSize = XrType.TitleSmall, fontWeight = FontWeight.ExtraBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        PrimaryButton(stringResource(R.string.moonlight_resume), icon = Icons.Filled.PlayArrow) { onPlay(pc, running) }
                        Box(
                            Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp)).background(Xr.SurfaceHi).clickable(role = Role.Button) { model.quit(pc) },
                            contentAlignment = Alignment.Center,
                        ) { Text(stringResource(R.string.moonlight_quit, running.appName), color = Xr.TextMuted, fontSize = XrType.Body, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 12.dp)) }
                    }
                }
                state.message?.let {
                    Text(it.text(), color = Xr.Warn, fontSize = XrType.Body, modifier = Modifier.clickable(role = Role.Button) { model.dismissMessage() })
                }
                Spacer(Modifier.weight(1f))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SectionLabel(stringResource(R.string.moonlight_computers))
                    state.pcs.forEach { p ->
                        NavRow(p.name, Icons.Filled.Computer, selected = p.uuid == state.selected, trailing = if (!p.paired && p.online) stringResource(R.string.moonlight_not_paired) else null) { model.select(p.uuid) }
                    }
                    NavRow(stringResource(R.string.moonlight_add), Icons.Filled.Add, onClick = onAddComputer)
                    NavRow(stringResource(R.string.moonlight_settings), Icons.Filled.Tune, onClick = onSettings)
                }
            }

            // ---- right: library, or what stands in its way
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                when {
                    state.pairing != null -> Centered { PairingCard(state.pairing, onCancel = model::cancelPairing) }
                    pc == null -> Centered {
                        InfoCard(
                            title = stringResource(if (state.ready) R.string.moonlight_looking else R.string.moonlight_starting),
                            body = stringResource(R.string.moonlight_looking_text),
                        )
                    }
                    pc.state == ComputerDetails.State.OFFLINE -> Centered {
                        InfoCard(title = stringResource(R.string.moonlight_offline_pc, pc.name), body = stringResource(R.string.moonlight_offline_text), action = stringResource(R.string.moonlight_wake, pc.name)) { model.wake(pc) }
                    }
                    pc.online && !pc.paired -> Centered {
                        InfoCard(title = stringResource(R.string.moonlight_pair_with, pc.name), body = stringResource(R.string.moonlight_pair_text), action = stringResource(R.string.moonlight_pair)) { model.pair(pc) }
                    }
                    !pc.online -> Centered { InfoCard(title = stringResource(R.string.moonlight_checking_pc, pc.name), body = stringResource(R.string.moonlight_checking_text)) }
                    else -> Library(state, pc, model, compact, onPlay = { game ->
                        val running = state.running
                        if (running != null && running.appId != game.appId) { if (canPlay()) confirmSwitch = game } else onPlay(pc, game)
                    })
                }
            }
        }

        val switchTo = confirmSwitch
        val running = state.running
        if (switchTo != null && pc != null && running != null) {
            Box(Modifier.fillMaxSize().background(Xr.Scrim).clickable(role = Role.Button, onClickLabel = stringResource(R.string.common_close)) { confirmSwitch = null }, contentAlignment = Alignment.Center) {
                Column(
                    Modifier.width(520.dp).clip(RoundedCornerShape(28.dp)).background(Xr.Surface).consumeTaps().padding(32.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    Text(stringResource(R.string.moonlight_switch, running.appName), color = Xr.Text, fontSize = XrType.Title, fontWeight = FontWeight.ExtraBold)
                    Text(stringResource(R.string.moonlight_switch_text, switchTo.appName, running.appName), color = Xr.TextMuted, fontSize = XrType.BodyLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(
                            Modifier.weight(1f).heightIn(min = 56.dp).clip(RoundedCornerShape(16.dp)).background(Xr.SurfaceHi).clickable(role = Role.Button) { confirmSwitch = null },
                            contentAlignment = Alignment.Center,
                        ) { Text(stringResource(R.string.common_cancel), color = Xr.Text, fontSize = XrType.BodyLarge, fontWeight = FontWeight.Bold) }
                        PrimaryButton(stringResource(R.string.moonlight_switch_yes), modifier = Modifier.weight(1f)) {
                            confirmSwitch = null
                            model.quit(pc) { onPlay(pc, switchTo) }
                        }
                    }
                }
            }
        }
    }
}

private fun statusOf(pc: MoonlightModel.Pc?, ready: Boolean): Pair<Color, Int> = when {
    pc == null -> Xr.TextDim to if (ready) R.string.moonlight_state_none else R.string.moonlight_state_starting
    pc.state == ComputerDetails.State.OFFLINE -> Xr.Bad to R.string.moonlight_state_offline
    pc.state != ComputerDetails.State.ONLINE -> Xr.TextDim to R.string.moonlight_state_checking
    !pc.paired -> Xr.Warn to R.string.moonlight_state_unpaired
    pc.runningGameId != 0 -> Xr.Good to R.string.moonlight_state_playing
    else -> Xr.Good to R.string.moonlight_state_paired
}

/** What a stream will ask for: Moonlight's settings, with the [window]'s size and rate in a window of XR Space. */
@Composable
private fun StreamReadout(window: MoonlightModel.WindowStream?) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val text = remember(window) {
        runCatching {
            val p = PreferenceConfiguration.readPreferences(context)
            if (window != null) { p.width = window.width; p.height = window.height; p.fps = window.fps }
            val res = if (p.width > 0 && p.height > 0) "${p.width} × ${p.height}" else context.getString(R.string.moonlight_native)
            // The codec only when forced: "auto" doesn't fit on the line.
            val codec = when (p.videoFormat) {
                PreferenceConfiguration.FormatOption.FORCE_AV1 -> "AV1"
                PreferenceConfiguration.FormatOption.FORCE_HEVC -> "HEVC"
                PreferenceConfiguration.FormatOption.FORCE_H264 -> "H.264"
                else -> null
            }
            listOfNotNull(res, "${p.fps.toInt()} Hz", codec, "${p.bitrate / 1000} Mbps").joinToString(" · ")
        }.getOrNull()
    }
    if (text != null) Text(text, color = Xr.TextDim, fontSize = XrType.Body, fontFamily = XrType.Readout, modifier = Modifier.padding(top = 4.dp))
}

@Composable
private fun NavRow(text: String, icon: ImageVector, selected: Boolean = false, trailing: String? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(14.dp))
            // Selected: in the HUD look a frame, which the shader keeps where it loses the soft fill (#149).
            .background(if (selected) Xr.AccentSoft else Color.Transparent).then(if (selected) Modifier.hudFrame(RoundedCornerShape(14.dp)) else Modifier)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val tint = if (selected) Xr.Accent else Xr.TextMuted
        Icon(icon, null, Modifier.size(20.dp), tint = tint)
        Text(text, color = tint, fontSize = XrType.Body, fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (trailing != null) Text(trailing, color = Xr.Warn, fontSize = XrType.Small, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun InfoCard(title: String, body: String, action: String? = null, onAction: () -> Unit = {}) {
    Column(
        Modifier.width(560.dp).clip(RoundedCornerShape(28.dp)).background(Xr.Surface).padding(36.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Text(title, color = Xr.Text, fontSize = XrType.Title, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.02).em)
        Text(body, color = Xr.TextMuted, fontSize = XrType.BodyLarge, lineHeight = 26.sp)
        if (action != null) PrimaryButton(action, onClick = onAction)
    }
}

@Composable
private fun PairingCard(pairing: MoonlightModel.Pairing, onCancel: () -> Unit) {
    Column(
        Modifier.width(580.dp).clip(RoundedCornerShape(28.dp)).background(Xr.Surface).padding(36.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Filled.Lock, null, Modifier.size(26.dp), tint = Xr.Accent)
            Text(stringResource(R.string.moonlight_pair_with, pairing.pcName), color = Xr.Text, fontSize = XrType.Title, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.02).em)
        }
        Text(stringResource(R.string.moonlight_pair_pin), color = Xr.TextMuted, fontSize = XrType.BodyLarge, lineHeight = 26.sp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
            (pairing.pin ?: "----").forEach { c ->
                Box(Modifier.size(width = 84.dp, height = 104.dp).clip(RoundedCornerShape(18.dp)).background(Xr.SurfaceHi), contentAlignment = Alignment.Center) {
                    Text(c.toString(), color = Xr.Text, fontSize = XrType.Pin, fontFamily = XrType.Readout)
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(Xr.Warn))
            Text(stringResource(R.string.moonlight_pair_waiting), color = Xr.TextDim, fontSize = XrType.Body)
        }
        Box(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(16.dp)).background(Xr.SurfaceHi).clickable(role = Role.Button, onClick = onCancel),
            contentAlignment = Alignment.Center,
        ) { Text(stringResource(R.string.common_cancel), color = Xr.Text, fontSize = XrType.BodyLarge, fontWeight = FontWeight.Bold) }
    }
}

@Composable
private fun Library(state: MoonlightModel.State, pc: MoonlightModel.Pc, model: MoonlightModel, compact: Boolean, onPlay: (NvApp) -> Unit) {
    var query by remember { mutableStateOf("") }
    val games = state.apps.filter { query.isBlank() || it.appName.contains(query.trim(), ignoreCase = true) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        SectionLabel(if (state.appsLoaded) pluralStringResource(R.plurals.moonlight_library_apps, state.apps.size, state.apps.size) else stringResource(R.string.moonlight_library))
        Spacer(Modifier.width(16.dp))
        Spacer(Modifier.weight(1f))
        SearchField(query, { query = it }, Modifier.width(if (compact) 220.dp else 360.dp))
    }
    if (!state.appsLoaded) {
        Text(stringResource(R.string.moonlight_loading), color = Xr.TextDim, fontSize = XrType.BodyLarge)
        return
    }
    LazyVerticalGrid(
        columns = if (compact) GridCells.Adaptive(COMPACT_TILE) else GridCells.Fixed(5),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(games, key = { it.appId }) { game ->
            GameTile(pc, game, running = game.appId == pc.runningGameId, model = model) { onPlay(game) }
        }
    }
}

@Composable
private fun GameTile(pc: MoonlightModel.Pc, game: NvApp, running: Boolean, model: MoonlightModel, onClick: () -> Unit) {
    val art by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, pc.uuid, game.appId) { value = model.boxArt(pc, game) }
    Column(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(18.dp)).background(if (running) Xr.SurfaceHi else Xr.Surface)
                .border(if (running) 2.dp else 1.dp, if (running) Xr.Accent else Xr.Line, RoundedCornerShape(18.dp)),
            contentAlignment = Alignment.Center,
        ) {
            val bmp = art
            if (bmp != null) {
                Image(bmp, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                Text(initials(game.appName), color = if (running) Xr.Accent else Xr.TextDim, fontSize = XrType.Headline, fontWeight = FontWeight.ExtraBold)
            }
            if (running) {
                Text(
                    stringResource(R.string.moonlight_running), color = Xr.OnAccent, fontSize = XrType.Caption, fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier.align(Alignment.TopStart).padding(10.dp).clip(RoundedCornerShape(999.dp)).background(Xr.Good).padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
        Text(game.appName, color = Xr.Text, fontSize = XrType.Body, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 19.sp)
    }
}

private fun initials(name: String) = name.split(' ', ':', '-').filter { it.isNotBlank() }.take(2).joinToString("") { it.first().uppercase() }

@Composable
private fun SearchField(value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.height(46.dp).clip(RoundedCornerShape(14.dp)).background(Xr.SurfaceHi).hudFrame(RoundedCornerShape(14.dp)).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(Icons.Filled.Search, null, Modifier.size(20.dp), tint = Xr.TextDim)
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text(stringResource(R.string.moonlight_search), color = Xr.TextDim, fontSize = XrType.BodyLarge)
            BasicTextField(
                value = value, onValueChange = onChange, singleLine = true,
                textStyle = TextStyle(color = Xr.Text, fontSize = XrType.BodyLarge),
                cursorBrush = SolidColor(Xr.Accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (value.isNotEmpty()) {
            Box(Modifier.size(32.dp).clip(CircleShape).clickable(role = Role.Button) { onChange("") }, contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Close, stringResource(R.string.moonlight_search_clear), Modifier.size(16.dp), tint = Xr.TextDim)
            }
        }
    }
}
