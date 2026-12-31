package dev.nargarnd.xrbuddy.moonlight

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.ComponentDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.limelight.Game
import com.limelight.binding.input.GameInputDevice
import com.limelight.binding.input.KeyboardTranslator
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.session.SessionManager
import dev.nargarnd.xrbuddy.text.UiText
import dev.nargarnd.xrbuddy.util.text
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import dev.nargarnd.xrbuddy.session.SessionManager.DisplayMode
import dev.nargarnd.xrbuddy.ui.theme.SectionLabel
import dev.nargarnd.xrbuddy.ui.theme.Xr
import dev.nargarnd.xrbuddy.ui.theme.XrTheme
import androidx.compose.ui.draw.alpha
import dev.nargarnd.xrbuddy.ui.theme.XrType
import dev.nargarnd.xrbuddy.ui.theme.consumeTaps
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role

/**
 * The in-stream menu (design canvas, "Moonlight · In-stream menu"), replacing Artemis' list
 * dialogs through Game.menuFactory: a side panel over the dimmed stream with what the glasses
 * show, keys to send, server commands, the stats overlay, and disconnect / quit. A dialog window
 * rather than a view in the stream's own window: taking focus is what releases the stream's
 * pointer capture, so the trackpad cursor can click it.
 */
class StreamMenu(private val game: Game) : Game.GameMenuCallbacks {

    private var dialog: ComponentDialog? = null

    override fun showMenu(device: GameInputDevice?) {
        hideMenu()
        val d = ComponentDialog(game, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen)
        d.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(AndroidColor.TRANSPARENT))
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        }
        d.setContentView(
            ComposeView(inAppLanguage()).apply {
                setContent { XrTheme { Sized { Panel(onClose = ::hideMenu) } } }
            },
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        d.setOnDismissListener { if (dialog === d) dialog = null }
        dialog = d
        d.show()
    }

    /**
     * The stream's context in XR Buddy's language. Artemis gives its stream activity the phone's language, or
     * the one of its own setting (`UiHelper.setLocale`), whatever language the user chose for XR Buddy.
     */
    private fun inAppLanguage(): Context {
        val app = XrBuddyApp.from(game).resources.configuration
        return game.createConfigurationContext(Configuration(game.resources.configuration).apply { setLocales(app.locales) })
    }

    override fun hideMenu() {
        dialog?.let { if (it.isShowing) it.dismiss() }
        dialog = null
    }

    override fun isMenuOpen() = dialog?.isShowing == true

    /** Closes the menu, then runs [action] once the stream window has focus back (keys need it). */
    private fun thenInGame(action: () -> Unit) {
        hideMenu()
        val handler = Handler(Looper.getMainLooper())
        fun attempt(tries: Int) {
            if (game.isFinishing) return
            if (game.hasWindowFocus() || tries > 100) action() else handler.postDelayed({ attempt(tries + 1) }, 10)
        }
        attempt(0)
    }

    /**
     * A new display mode re-plugs or replaces the display the stream is on (the 3D desktop is a
     * virtual display; the canvas change restarts the glasses display), and the stream's task would
     * end up on the phone. So: close the stream (the game keeps running on the PC), switch, and
     * once the session is back reconnect with the same launch intent on its new work display.
     */
    private fun switchMode(app: XrBuddyApp, mode: DisplayMode) {
        val session = app.session
        if (mode == session.displayMode()) return
        val relaunch = Intent(game.intent).setClass(game, Game::class.java).apply { flags = 0 }
        app.log.log("Moonlight: ${mode.label} during a stream; reconnecting on the new display")
        hideMenu()
        game.finishAffinity()
        session.setDisplayMode(mode)
        MainScope().launch {
            // The switch takes the session down first (unless the mode needs no restart).
            withTimeoutOrNull(5_000) { session.state.first { it !is SessionManager.State.Active } }
            val active = withTimeoutOrNull(30_000) { session.state.first { it is SessionManager.State.Active } } as? SessionManager.State.Active
            if (active == null) { app.log.log("Moonlight: no session after the mode switch; not reconnecting"); return@launch }
            // Glasses Home is opened on the new display as the session starts; land on top of it.
            delay(1_500)
            val library = Intent(app, MoonlightActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            app.startActivities(arrayOf(library, relaunch), ActivityOptions.makeBasic().setLaunchDisplayId(active.workDisplayId).toBundle())
            app.log.log("Moonlight: reconnecting on display ${active.workDisplayId}")
        }
    }

    private class Keys(val label: UiText, vararg val codes: Short)

    private val keys = listOf(
        Keys(UiText.plain("Esc"), KeyboardTranslator.VK_ESCAPE.toShort()),
        Keys(UiText.plain("Win"), KeyboardTranslator.VK_LWIN.toShort()),
        Keys(UiText.plain("Alt+Tab"), KeyboardTranslator.VK_LMENU.toShort(), KeyboardTranslator.VK_TAB.toShort()),
        Keys(UiText.plain("Alt+Enter"), KeyboardTranslator.VK_LMENU.toShort(), KeyboardTranslator.VK_RETURN.toShort()),
        Keys(UiText.plain("Win+G"), KeyboardTranslator.VK_LWIN.toShort(), KeyboardTranslator.VK_G.toShort()),
        Keys(UiText(R.string.stream_task_manager), KeyboardTranslator.VK_LCONTROL.toShort(), KeyboardTranslator.VK_LSHIFT.toShort(), KeyboardTranslator.VK_ESCAPE.toShort()),
    )

    /**
     * In a window of XR Space the menu is laid out as on a screen [DESIGN_WIDTH_DP] wide, whatever
     * the window's Text size is (Settings › XR Space): the stream's picture fills the window at any
     * Text size, so a menu in the window's own dp would grow against it. This is the width of the
     * glasses' own display at its default density, and of a window at the default Text size: the
     * menu takes the same share of the picture as in a full-screen stream.
     */
    @Composable
    private fun Sized(content: @Composable () -> Unit) {
        val widthPx = game.display?.mode?.physicalWidth
        if (!MoonlightScreens.inWindow(game) || widthPx == null) { content(); return }
        val fontScale = LocalDensity.current.fontScale
        CompositionLocalProvider(LocalDensity provides Density(widthPx / DESIGN_WIDTH_DP, fontScale), content = content)
    }

    @Composable
    private fun Panel(onClose: () -> Unit) {
        val app = XrBuddyApp.from(game)
        val settings by app.session.settings.collectAsStateWithLifecycle()
        val mode = app.session.displayMode(settings)
        var showCommands by remember { mutableStateOf(false) }
        var confirmQuit by remember { mutableStateOf(false) }
        var modeWhy by remember { mutableStateOf<UiText?>(null) }
        val appName = game.intent.getStringExtra(Game.EXTRA_APP_NAME) ?: stringResource(R.string.stream_name)
        val stats = game.lastPerfText?.lineSequence()?.firstOrNull { it.isNotBlank() }

        BoxWithConstraints(Modifier.fillMaxSize().background(Xr.ScrimLight).clickable(role = Role.Button, onClickLabel = stringResource(R.string.common_close), onClick = onClose)) {
            // On a screen too low for the whole panel (the glasses' own display at a large density),
            // its upper part scrolls, and Disconnect and Quit stay in view.
            val low = maxHeight < LOW_BELOW
            val gap = if (low) 14.dp else 20.dp
            Column(
                Modifier.align(Alignment.CenterEnd).padding(if (low) 12.dp else 24.dp).width(400.dp).fillMaxHeight()
                    .clip(RoundedCornerShape(28.dp)).background(Xr.Surface).consumeTaps().padding(if (low) 18.dp else 26.dp),
                verticalArrangement = Arrangement.spacedBy(gap),
            ) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(gap)) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(appName, color = Xr.Text, fontSize = XrType.Title, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.02).em, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(stats ?: stringResource(R.string.stream_stats_off), color = Xr.TextDim, fontSize = XrType.Small, fontFamily = if (stats != null) XrType.Readout else null, maxLines = 2)
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        SectionLabel(stringResource(R.string.main_glasses_show))
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Xr.Bg).padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            // No HUD here, on purpose (#144): its one-colour line drawing is not clear
                            // enough for a game, so a stream is never offered in it.
                            listOf(DisplayMode.Standard, DisplayMode.Wide, DisplayMode.Desktop3D, DisplayMode.Game3D).forEach { m ->
                                val on = m == mode
                                // Greyed when these glasses can't show it; tapping says why.
                                val reason = app.session.unavailableReason(m)
                                Box(
                                    Modifier.weight(1f).heightIn(min = 44.dp).alpha(if (reason != null && !on) 0.38f else 1f).clip(RoundedCornerShape(11.dp))
                                        .background(if (on) Xr.Accent else Color.Transparent)
                                        .selectable(selected = on, role = Role.RadioButton) { if (reason != null) modeWhy = reason else switchMode(app, m) },
                                    contentAlignment = Alignment.Center,
                                ) { Text(m.short, color = if (on) Xr.OnAccent else Xr.TextMuted, fontSize = XrType.Body, fontWeight = if (on) FontWeight.ExtraBold else FontWeight.SemiBold) }
                            }
                        }
                        modeWhy?.let { Text(it.text(), color = Xr.TextDim, fontSize = XrType.Small) }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        SectionLabel(stringResource(R.string.stream_keys))
                        keys.chunked(3).forEach { row ->
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                row.forEach { k ->
                                    Box(
                                        Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).background(Xr.SurfaceHi)
                                            .clickable(role = Role.Button) { thenInGame { XrBuddyApp.from(game).log.log("Moonlight: send ${k.label}"); game.sendKeys(k.codes) } },
                                        contentAlignment = Alignment.Center,
                                    ) { Text(k.label.text(), color = Xr.Text, fontSize = XrType.Body) }
                                }
                            }
                        }
                    }

                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Xr.Bg)) {
                        MenuRow(stringResource(R.string.stream_keyboard)) { onClose(); app.session.openTrackpad() }
                        val commands = game.serverCmds.orEmpty()
                        if (commands.isNotEmpty()) {
                            MenuRow(stringResource(R.string.stream_commands), trailing = if (showCommands) stringResource(R.string.stream_commands_hide) else "${commands.size}") { showCommands = !showCommands }
                            if (showCommands) commands.forEachIndexed { i, c ->
                                MenuRow("  $c", trailing = stringResource(R.string.common_run)) { thenInGame { game.sendExecServerCmd(i) } }
                            }
                        }
                        MenuRow(stringResource(R.string.stream_stats), trailing = stringResource(if (stats != null) R.string.stream_on else R.string.stream_off), divider = false) { game.toggleHUD(); onClose() }
                    }
                }
                if (confirmQuit) {
                    Text(stringResource(R.string.stream_quit_ask, appName), color = Xr.TextMuted, fontSize = XrType.Body)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(
                        Modifier.weight(1f).heightIn(min = 56.dp).clip(RoundedCornerShape(16.dp)).background(Xr.SurfaceHi)
                            .clickable(role = Role.Button) { if (confirmQuit) confirmQuit = false else { hideMenu(); game.disconnect() } },
                        contentAlignment = Alignment.Center,
                    ) { Text(stringResource(if (confirmQuit) R.string.stream_keep else R.string.stream_disconnect), color = Xr.Text, fontSize = XrType.Body, fontWeight = FontWeight.Bold) }
                    Box(
                        Modifier.weight(1f).heightIn(min = 56.dp).clip(RoundedCornerShape(16.dp)).background(if (confirmQuit) Xr.Bad else Xr.Bad.copy(alpha = 0.16f))
                            .clickable(role = Role.Button) { if (confirmQuit) { hideMenu(); game.quitNow() } else confirmQuit = true },
                        contentAlignment = Alignment.Center,
                    ) { Text(if (confirmQuit) stringResource(R.string.stream_quit) else stringResource(R.string.moonlight_quit, appName), color = if (confirmQuit) Xr.OnAccent else Xr.Bad, fontSize = XrType.Body, fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 10.dp)) }
                }
            }
        }
    }

    private companion object {
        /** Below this height the panel has less margin. A window of XR Space is 720 dp tall for the menu ([Sized]). */
        val LOW_BELOW = 700.dp
        /** The width the menu is laid out for in a window of XR Space ([Sized]). */
        const val DESIGN_WIDTH_DP = 1280f
    }

    @Composable
    private fun MenuRow(text: String, trailing: String? = null, divider: Boolean = true, onClick: () -> Unit) {
        Column {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text, color = Xr.Text, fontSize = XrType.Body, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(trailing?.let { "$it ›" } ?: "›", color = Xr.TextDim, fontSize = XrType.Body)
            }
            if (divider) Box(Modifier.fillMaxWidth().height(1.dp).background(Xr.Line))
        }
    }
}
