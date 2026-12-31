package dev.nargarnd.xrbuddy.ui

import android.content.ComponentName
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.session.PicturePath
import dev.nargarnd.xrbuddy.session.RestRules
import dev.nargarnd.xrbuddy.session.SessionManager
import dev.nargarnd.xrbuddy.text.UiText
import dev.nargarnd.xrbuddy.ui.theme.Xr
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.glasses.GlassesController
import dev.nargarnd.xrbuddy.home.AppCatalog
import dev.nargarnd.xrbuddy.home.AppEntry
import dev.nargarnd.xrbuddy.ui.theme.ChevronRow
import dev.nargarnd.xrbuddy.ui.theme.Divider
import dev.nargarnd.xrbuddy.ui.theme.Segmented
import dev.nargarnd.xrbuddy.ui.theme.SubScreenHeader
import dev.nargarnd.xrbuddy.ui.theme.ToggleRow
import dev.nargarnd.xrbuddy.ui.theme.ValueRow
import dev.nargarnd.xrbuddy.ui.theme.ValueSlider
import dev.nargarnd.xrbuddy.ui.theme.XrCard
import dev.nargarnd.xrbuddy.util.text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.Alignment
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import dev.nargarnd.xrbuddy.ui.theme.QuietButton
import dev.nargarnd.xrbuddy.ui.theme.AvailableWhen
import dev.nargarnd.xrbuddy.tour.Tours
import dev.nargarnd.xrbuddy.tour.tourAnchor
import dev.nargarnd.xrbuddy.ui.theme.Pill
import dev.nargarnd.xrbuddy.ui.theme.XrType
import androidx.compose.ui.semantics.Role

/** Glasses display densities worth offering; 240 is the "Calm cockpit" design density. */
private val DENSITIES = listOf(200, 240, 280, 320)

/** Settings ("Calm cockpit" A): one row a subsection, A to Z, then Advanced ([SETTINGS_SECTIONS]). */
@Composable
internal fun SettingsScreen(onBack: () -> Unit, onOpen: (Screen) -> Unit) {
    SettingsPage(stringResource(R.string.main_settings), onBack) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Xr.Surface)) {
            val context = LocalContext.current
            // A null is the row of Android's per-app language setting: no page of this app, and none in a build with one language.
            val language = remember { AppLanguage.hasChoice(context) }
            val rows = remember(LocalConfiguration.current) {
                inOrder(
                    if (language) SETTINGS_SECTIONS + null else SETTINGS_SECTIONS, context.resources.configuration.locales[0],
                    last = { it?.screen == Screen.Advanced }, title = { context.getString(it?.title ?: R.string.settings_language_title) },
                )
            }
            rows.forEachIndexed { i, s ->
                if (s == null) LanguageRow() else Box(if (s.screen == Screen.SettingsTour) Modifier.tourAnchor("settings.tour") else Modifier) {
                    ChevronRow(stringResource(s.title), trailing = stringResource(s.inside), divider = i < rows.lastIndex) { onOpen(s.screen) }
                }
            }
        }
    }
}

/** Settings › Language: Android's per-app language setting ([AppLanguage]). */
@Composable
private fun LanguageRow() {
    val context = LocalContext.current
    // Read again when the language changes: the screen is made again then, or gets a new configuration.
    val chosen = remember(LocalConfiguration.current) { AppLanguage.chosen(context) }
    ChevronRow(stringResource(R.string.settings_language_title), trailing = chosen ?: stringResource(R.string.settings_language_phone)) { AppLanguage.openSettings(context) }
}

/** A Settings subsection: its header and a scrolling column of cards. */
@Composable
private fun SettingsPage(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SubScreenHeader(title, onBack)
        content()
    }
}

/** Settings › 3D: the depth of the 3D desktop and AI 3D video, and AI 3D on the NPU. */
@Composable
internal fun Settings3DScreen(onBack: () -> Unit) {
    val app = XrBuddyApp.from(LocalContext.current)
    SettingsPage(stringResource(R.string.settings_3d_title), onBack) {
        XrCard {
            DepthControls(app)
            Divider()
            NpuControls(app)
        }
    }
}

/** Settings › Camera. */
@Composable
internal fun CameraSettingsScreen(onBack: () -> Unit) {
    val app = XrBuddyApp.from(LocalContext.current)
    val settings by app.session.settings.collectAsStateWithLifecycle()
    val caps by app.glasses.capabilities.collectAsStateWithLifecycle()
    SettingsPage(stringResource(R.string.settings_camera_title), onBack) {
        XrCard {
            // The Beast's camera lowers its frame rate to expose longer, even in a lit room (#53).
            AvailableWhen(if (caps.camera) null else stringResource(R.string.settings_camera_none)) {
                ToggleRow(stringResource(R.string.settings_camera_smooth), settings.cameraSmooth, caption = stringResource(R.string.settings_camera_smooth_caption)) { v ->
                    app.session.updateSettings { it.copy(cameraSmooth = v) }
                }
            }
        }
    }
}

/** Settings › Display: the glasses display, the phone's screen during a session, and the cursor. */
@Composable
internal fun DisplaySettingsScreen(onBack: () -> Unit, onOpen: (Screen) -> Unit) {
    val app = XrBuddyApp.from(LocalContext.current)
    val settings by app.session.settings.collectAsStateWithLifecycle()
    val caps by app.glasses.capabilities.collectAsStateWithLifecycle()
    SettingsPage(stringResource(R.string.settings_display_title), onBack) {
        XrCard {
            // A phone that showed these glasses at 60 Hz after 120 Hz was sent (#193).
            val no120 = remember(caps, settings) { app.session.refresh120Unavailable() }
            AvailableWhen(if (!caps.refresh120) stringResource(R.string.settings_display_no_120) else no120?.text()) {
                ToggleRow(stringResource(R.string.settings_display_120), settings.refresh120 && no120 == null, caption = stringResource(R.string.settings_display_120_caption)) { v -> app.session.setRefresh120(v) }
            }
            Divider()
            // Android 17 keeps its own value whatever is set; the switch then shows that value.
            val letterboxForced by app.session.letterboxForced.collectAsStateWithLifecycle()
            AvailableWhen(if (letterboxForced != null) stringResource(R.string.settings_display_letterbox_forced) else null) {
                ToggleRow(stringResource(R.string.settings_display_letterbox), letterboxForced ?: settings.display.ignoreOrientation, caption = stringResource(R.string.settings_display_letterbox_caption)) { v ->
                    app.session.updateSettings { it.copy(display = it.display.copy(ignoreOrientation = v)) }
                }
            }
            Divider()
            Column(Modifier.tourAnchor("settings_display.density")) {
                ValueRow(stringResource(R.string.settings_display_density), stringResource(R.string.common_dpi, settings.display.density), mono = true)
                Segmented(
                    DENSITIES.map { it to "$it" }, selected = settings.display.density,
                    modifier = Modifier.padding(bottom = 10.dp),
                ) { d -> app.session.updateSettings { it.copy(display = it.display.copy(density = d)) } }
            }
            Divider()
            ToggleRow(stringResource(R.string.settings_display_dim), settings.dimTrackpad, caption = stringResource(R.string.settings_display_dim_caption)) { v -> app.session.updateSettings { it.copy(dimTrackpad = v) } }
            Divider()
            ToggleRow(stringResource(R.string.settings_display_cursor), settings.drawCursor, caption = stringResource(R.string.settings_display_cursor_caption)) { v -> app.session.updateSettings { it.copy(drawCursor = v) } }
            Divider()
            ValueRow(
                stringResource(R.string.protection_title), stringResource(if (settings.protectScreen) R.string.protection_on else R.string.protection_off),
                onClick = { onOpen(Screen.SettingsProtection) },
            )
            Divider()
            AyaneoScreenFixRow(app)
        }
    }
}

/** Settings › Display › Screen protection (#235): the burn-in protection of the glasses' OLED panels ([dev.nargarnd.xrbuddy.session.ScreenProtection]). */
@Composable
internal fun ProtectionSettingsScreen(onBack: () -> Unit) {
    val app = XrBuddyApp.from(LocalContext.current)
    val settings by app.session.settings.collectAsStateWithLifecycle()
    val caps by app.glasses.capabilities.collectAsStateWithLifecycle()
    val session by app.session.state.collectAsStateWithLifecycle()
    val glasses by app.glasses.state.collectAsStateWithLifecycle()
    fun set(change: (SessionManager.Settings) -> SessionManager.Settings) = app.session.updateSettings(change)
    val off = if (settings.protectScreen) null else stringResource(R.string.protection_unavailable_off)
    SettingsPage(stringResource(R.string.protection_title), onBack) {
        XrCard {
            ToggleRow(
                stringResource(R.string.protection_switch), settings.protectScreen,
                caption = stringResource(if (settings.protectScreen) R.string.protection_switch_caption else R.string.protection_switch_caption_off),
            ) { v -> set { it.copy(protectScreen = v) } }
        }
        XrCard {
            val reason = when {
                off != null -> off
                !caps.wearSensor -> stringResource(R.string.protection_unavailable_sensor)
                settings.linkPolicy == SessionManager.LinkPolicy.OnDemand -> stringResource(R.string.protection_unavailable_link)
                session is SessionManager.State.Active && glasses.phase != GlassesController.Phase.Connected -> stringResource(R.string.protection_unavailable_closed)
                else -> null
            }
            AvailableWhen(reason) {
                ProtectionTime(R.string.protection_black_after, R.string.protection_black_after_caption, RestRules.OFF_AFTER_S, settings.protectOffAfterS) { s ->
                    set { it.copy(protectOffAfterS = s) }
                }
            }
        }
        XrCard {
            AvailableWhen(off) {
                Column {
                    ProtectionTime(R.string.protection_dim_after, R.string.protection_dim_after_caption, RestRules.DIM_AFTER_S, settings.protectDimAfterS) { s ->
                        set { it.copy(protectDimAfterS = s, protectDarkAfterS = RestRules.darkFor(s, it.protectDarkAfterS)) }
                    }
                    Divider()
                    ProtectionTime(R.string.protection_dark_after, R.string.protection_dark_after_caption, RestRules.DARK_AFTER_S, settings.protectDarkAfterS) { s ->
                        set { it.copy(protectDarkAfterS = s, protectDimAfterS = RestRules.dimFor(s, it.protectDimAfterS)) }
                    }
                    Divider()
                    ToggleRow(stringResource(R.string.protection_clock), settings.protectClock, caption = stringResource(R.string.protection_clock_caption)) { v -> set { it.copy(protectClock = v) } }
                }
            }
            Divider()
            // XR Buddy can only move a picture that it draws itself.
            AvailableWhen(off ?: if (app.session.glassesHostApps()) stringResource(R.string.protection_unavailable_shift) else null, showReason = off == null) {
                ToggleRow(stringResource(R.string.protection_shift), settings.protectShift, caption = stringResource(R.string.protection_shift_caption)) { v -> set { it.copy(protectShift = v) } }
            }
        }
    }
}

/** A time of the screen protection: its label, the choices in seconds (0 is never), and what it does. */
@Composable
private fun ProtectionTime(label: Int, caption: Int, choices: List<Int>, selected: Int, onSelect: (Int) -> Unit) {
    Column(Modifier.padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(label), color = Xr.Text, fontSize = XrType.Body)
        Segmented(
            choices.map { s ->
                s to when {
                    s == 0 -> stringResource(R.string.protection_never)
                    s < 60 -> stringResource(R.string.protection_seconds, s)
                    else -> stringResource(R.string.protection_minutes, s / 60)
                }
            },
            selected = selected, onSelect = onSelect,
        )
        Text(stringResource(caption), color = Xr.TextDim, fontSize = XrType.Small)
    }
}

/**
 * Settings › Display, experimental (#187): an AYANEO console keeps its own screen on while a display
 * is connected ([dev.nargarnd.xrbuddy.session.AyaneoScreenFix]). The user applies it by hand, after a
 * warning, and Revert puts the console's own value back. It needs Shizuku, not the glasses. The row
 * shows the console's setting as read now, which its own settings can change too.
 */
@Composable
private fun AyaneoScreenFixRow(app: XrBuddyApp) {
    val fix = app.ayaneoFix
    val status by fix.status.collectAsStateWithLifecycle()
    val shell by app.shell.state.collectAsStateWithLifecycle()
    var confirm by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<UiText?>(null) }
    val scope = rememberCoroutineScope()
    val service = (shell as? dev.nargarnd.xrbuddy.shell.ShellClient.State.Ready)?.service
    val ayaneo = dev.nargarnd.xrbuddy.session.PhoneProfile.isAyaneo
    fun run(action: ((String) -> String) -> UiText?) {
        val s = service ?: return
        working = true
        scope.launch { problem = withContext(Dispatchers.IO) { action(s::exec) }; working = false }
    }
    // The console's setting now: it may have changed in AYANEO's settings since the last look.
    LaunchedEffect(service, ayaneo) { if (ayaneo && service != null) withContext(Dispatchers.IO) { fix.refresh(service::exec) } }
    val reason = when {
        !ayaneo -> stringResource(R.string.settings_ayaneo_only)
        service == null -> stringResource(R.string.settings_needs_shizuku)
        else -> null
    }
    val s = status
    val label = stringResource(R.string.settings_ayaneo)
    AvailableWhen(reason) {
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                Text(label, color = Xr.Text, fontSize = XrType.Body)
                Text(
                    problem?.text() ?: when {
                        s?.applied == true -> stringResource(R.string.settings_ayaneo_applied)
                        s?.on == true -> stringResource(R.string.settings_ayaneo_already)
                        else -> stringResource(R.string.settings_ayaneo_off)
                    },
                    // TalkBack reads the result of Apply, Revert and Reset.
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = if (problem != null) Xr.Warn else Xr.TextDim, fontSize = XrType.Small,
                )
            }
            // Each button says what it acts on: TalkBack reads it apart from the label.
            @Composable
            fun Action(name: Int, onClick: () -> Unit) {
                val action = stringResource(name)
                QuietButton(action, Modifier.semantics { contentDescription = "$action: $label" }, color = Xr.Accent, onClick = onClick)
            }
            when {
                working -> Text(stringResource(R.string.common_working), Modifier.padding(horizontal = 12.dp), color = Xr.TextDim, fontSize = XrType.Small)
                s?.applied == true -> Action(R.string.settings_ayaneo_revert) { run(fix::revert) }
                s?.on == true -> Action(R.string.settings_ayaneo_reset) { run(fix::reset) }
                else -> Action(R.string.settings_ayaneo_apply) { confirm = true }
            }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.settings_ayaneo_dialog)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.settings_ayaneo_dialog_1))
                    Text(stringResource(R.string.settings_ayaneo_dialog_2))
                    Text(stringResource(R.string.settings_ayaneo_dialog_3))
                }
            },
            confirmButton = { TextButton(onClick = { confirm = false; run(fix::apply) }) { Text(stringResource(R.string.settings_ayaneo_apply)) } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }
}

/** Settings › HUD: the HUD's look. */
@Composable
internal fun HudSettingsScreen(onBack: () -> Unit) {
    val app = XrBuddyApp.from(LocalContext.current)
    SettingsPage(stringResource(R.string.settings_hud_title), onBack) {
        XrCard { HudControls(app) }
    }
}

/** Settings › Session: what a session does when it starts. */
@Composable
internal fun SessionSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = XrBuddyApp.from(context)
    val settings by app.session.settings.collectAsStateWithLifecycle()
    val caps by app.glasses.capabilities.collectAsStateWithLifecycle()
    var pickApp by remember { mutableStateOf(false) }
    SettingsPage(stringResource(R.string.settings_session_title), onBack) {
        XrCard {
            ToggleRow(stringResource(R.string.settings_session_autostart), settings.autoStart) { v -> app.session.updateSettings { it.copy(autoStart = v) } }
            Divider()
            ToggleRow(stringResource(R.string.settings_session_open_trackpad), settings.openTrackpadOnStart) { v -> app.session.updateSettings { it.copy(openTrackpadOnStart = v) } }
            Divider()
            AvailableWhen(if (caps.dof) null else stringResource(R.string.settings_session_head_tracking_unavailable)) {
                ToggleRow(stringResource(R.string.settings_session_head_tracking), settings.applyGlassesMode, caption = stringResource(R.string.settings_session_head_tracking_caption)) { v -> app.session.updateSettings { it.copy(applyGlassesMode = v) } }
            }
            Divider()
            val launchLabel = remember(settings.launchOnConnect) {
                settings.launchOnConnect?.let { flat ->
                    ComponentName.unflattenFromString(flat)?.let { c -> runCatching { context.packageManager.getActivityInfo(c, 0).loadLabel(context.packageManager).toString() }.getOrNull() }
                }
            }
            ValueRow(stringResource(R.string.settings_session_open_app), launchLabel ?: stringResource(R.string.settings_session_open_app_none), onClick = { pickApp = true })
        }
    }

    if (pickApp) {
        val apps by produceState<List<AppEntry>>(emptyList()) { value = withContext(Dispatchers.IO) { AppCatalog.load(context) } }
        AlertDialog(
            onDismissRequest = { pickApp = false },
            title = { Text(stringResource(R.string.settings_session_open_app)) },
            text = {
                LazyColumn(Modifier.height(400.dp)) {
                    item {
                        Text(stringResource(R.string.settings_session_open_app_none), Modifier.fillMaxWidth().padding(vertical = 12.dp).clickable(role = Role.Button) {
                            app.session.updateSettings { it.copy(launchOnConnect = null) }; pickApp = false
                        })
                    }
                    items(apps) { a ->
                        Text(a.label, Modifier.fillMaxWidth().padding(vertical = 12.dp).clickable(role = Role.Button) {
                            app.session.updateSettings { it.copy(launchOnConnect = a.component.flattenToString()) }; pickApp = false
                        })
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pickApp = false }) { Text(stringResource(R.string.settings_session_open_app_close)) } },
        )
    }
}

/** Settings › Sound. */
@Composable
internal fun SoundSettingsScreen(onBack: () -> Unit) {
    val app = XrBuddyApp.from(LocalContext.current)
    val settings by app.session.settings.collectAsStateWithLifecycle()
    SettingsPage(stringResource(R.string.settings_sound_title), onBack) {
        XrCard(Modifier.tourAnchor("settings_sound.link")) {
            // The Beast's USB audio crackles on some phones, its DisplayPort audio doesn't.
            val displayAudio by app.session.audio.displayAudio.collectAsStateWithLifecycle()
            val glassesDisplay by app.displays.display.collectAsStateWithLifecycle()
            AvailableWhen(if (displayAudio != null || glassesDisplay == null) null else stringResource(R.string.settings_sound_none)) {
                ToggleRow(stringResource(R.string.settings_sound_link), settings.displayAudio, caption = stringResource(R.string.settings_sound_link_caption)) { v ->
                    app.session.updateSettings { it.copy(displayAudio = v) }
                }
            }
        }
    }
}

/** Settings › Trackpad: the pointer's and the scroll's speed. */
@Composable
internal fun TrackpadSettingsScreen(onBack: () -> Unit) {
    val app = XrBuddyApp.from(LocalContext.current)
    val settings by app.session.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val times = { v: Float -> context.getString(R.string.common_times, v) }
    SettingsPage(stringResource(R.string.settings_trackpad_title), onBack) {
        XrCard {
            ValueSlider(stringResource(R.string.settings_trackpad_pointer), settings.pointerSpeed, 0.5f..2f, 14, times) { v -> app.session.updateSettings { it.copy(pointerSpeed = v) } }
            Spacer(Modifier.height(8.dp))
            ValueSlider(stringResource(R.string.settings_trackpad_scroll), settings.scrollSpeed, 0.5f..2f, 14, times) { v -> app.session.updateSettings { it.copy(scrollSpeed = v) } }
            Spacer(Modifier.height(8.dp))
            // An external mouse moves the same pointer, at a speed of its own; its wheel uses the scroll speed.
            ValueSlider(stringResource(R.string.settings_trackpad_mouse), settings.mouseSpeed, 0.5f..2f, 14, times) { v -> app.session.updateSettings { it.copy(mouseSpeed = v) } }
        }
    }
}

/** Settings › Advanced: link policy, SDK log level and experiments. */
@Composable
internal fun AdvancedSettingsScreen(onBack: () -> Unit) {
    val app = XrBuddyApp.from(LocalContext.current)
    val settings by app.session.settings.collectAsStateWithLifecycle()
    SettingsPage(stringResource(R.string.common_advanced), onBack) {
        XrCard(Modifier.tourAnchor("advanced.card")) {
            // The USB link and SDK log are VITURE's.
            val vitureOnly = if (app.viture != null) null else stringResource(R.string.settings_advanced_viture)
            AvailableWhen(vitureOnly) { Column {
            // The selector under a row says its value: the row does not say it again (#154).
            ValueRow(stringResource(R.string.settings_advanced_link), "")
            Segmented(
                SessionManager.LinkPolicy.entries.map { it.ordinal to stringResource(when (it) { SessionManager.LinkPolicy.OnDemand -> R.string.settings_advanced_link_demand; SessionManager.LinkPolicy.DuringSession -> R.string.settings_advanced_link_session; SessionManager.LinkPolicy.Always -> R.string.settings_advanced_link_always }) },
                selected = settings.linkPolicy.ordinal,
            ) { i -> app.session.updateSettings { it.copy(linkPolicy = SessionManager.LinkPolicy.entries[i]) } }
            Text(
                stringResource(R.string.settings_advanced_link_caption),
                color = Xr.TextDim, fontSize = XrType.Caption, modifier = Modifier.padding(top = 6.dp, bottom = 10.dp),
            )
            Divider()
            ValueRow(stringResource(R.string.settings_advanced_log), "")
            Segmented(
                listOf(0 to R.string.settings_advanced_log_off, 1 to R.string.settings_advanced_log_errors, 2 to R.string.settings_advanced_log_info, 3 to R.string.settings_advanced_log_debug).map { (level, name) -> level to stringResource(name) },
                selected = settings.sdkLogLevel,
                modifier = Modifier.padding(bottom = 10.dp),
            ) { v -> app.session.updateSettings { it.copy(sdkLogLevel = v) } }
            } }
            Divider()
            ValueRow(stringResource(R.string.settings_picture), "")
            // Up to Android 16 apps run on the glasses display itself; the work display there was only
            // tried through diag `workdisplay:on`, never tested as a setting. It is the way out on a
            // phone whose glasses display refused Glasses Home (#197): then the choice is open.
            val homeRefusal by app.session.homeRefusal.collectAsStateWithLifecycle()
            val refused = app.session.homeRefusedHere(homeRefusal)
            AvailableWhen(if (android.os.Build.VERSION.SDK_INT >= 37 || refused) null else stringResource(R.string.settings_picture_unavailable)) {
                Column {
                    Segmented(
                        PicturePath.entries.map { it.ordinal to stringResource(pictureLabel(it)) },
                        selected = settings.picturePath.ordinal,
                    ) { i -> app.session.setPicturePath(PicturePath.entries[i]) }
                    Text(
                        stringResource(pictureCaption(settings.picturePath)),
                        color = Xr.TextDim, fontSize = XrType.Caption, modifier = Modifier.padding(top = 6.dp, bottom = 10.dp),
                    )
                }
            }
            if (refused) {
                Text(
                    when (val on = homeRefusal?.landed ?: dev.nargarnd.xrbuddy.session.HomeRefusal.NOWHERE) {
                        dev.nargarnd.xrbuddy.session.HomeRefusal.NOWHERE -> stringResource(R.string.settings_picture_refused)
                        android.view.Display.DEFAULT_DISPLAY -> stringResource(R.string.settings_picture_refused_phone)
                        else -> stringResource(R.string.settings_picture_refused_on, on)
                    },
                    color = Xr.Warn, fontSize = XrType.Caption, modifier = Modifier.padding(bottom = 4.dp),
                )
                QuietButton(stringResource(R.string.settings_picture_again), modifier = Modifier.padding(bottom = 6.dp), color = Xr.Accent) { app.session.forgetHomeRefusal() }
            }
            Divider()
            AvailableWhen(if (dev.nargarnd.xrbuddy.session.PhoneProfile.hasXiaomiRecents) null else stringResource(R.string.settings_recents_unavailable)) { ToggleRow(stringResource(R.string.settings_recents), settings.useXiaomiRecents, caption = stringResource(R.string.settings_recents_caption)) { v -> app.session.updateSettings { it.copy(useXiaomiRecents = v) } } }
        }
    }
}

/** The label of a [PicturePath] in Settings. */
private fun pictureLabel(path: PicturePath) = when (path) {
    PicturePath.Auto -> R.string.settings_picture_auto
    PicturePath.Composed -> R.string.settings_picture_work
    PicturePath.Mirror -> R.string.settings_picture_mirror
}

/** What a [PicturePath] does, under the choice. */
private fun pictureCaption(path: PicturePath) = when (path) {
    PicturePath.Auto -> R.string.settings_picture_auto_caption
    PicturePath.Composed -> R.string.settings_picture_work_caption
    PicturePath.Mirror -> R.string.settings_picture_mirror_caption
}

/** Settings › App tour (#122): stop the tours that are left, or show all of them again. */
@Composable
internal fun TourSettingsScreen(onBack: () -> Unit) {
    val app = XrBuddyApp.from(LocalContext.current)
    val tours by app.tours.state.collectAsStateWithLifecycle()
    val steps = remember { Tours.all.flatMap { it.ids } }
    SettingsPage(stringResource(R.string.settings_tour_title), onBack) {
        XrCard {
            Text(
                stringResource(R.string.settings_tour_about),
                color = Xr.TextMuted, fontSize = XrType.Body,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                if (tours.skipAll) stringResource(R.string.settings_tour_off) else stringResource(R.string.settings_tour_seen, steps.count { it in tours.seen }, steps.size),
                color = Xr.TextDim, fontSize = XrType.Small,
            )
        }
        XrCard {
            Text(stringResource(R.string.settings_tour_skip), color = Xr.Text, fontSize = XrType.Body)
            Text(stringResource(R.string.settings_tour_skip_caption), color = Xr.TextDim, fontSize = XrType.Caption, modifier = Modifier.padding(top = 2.dp, bottom = 10.dp))
            Pill(stringResource(if (tours.skipAll) R.string.settings_tour_skipped else R.string.settings_tour_skip_button), selected = !tours.skipAll) { if (!tours.skipAll) app.tours.skipAll() }
            Divider(Modifier.padding(vertical = 14.dp))
            Text(stringResource(R.string.settings_tour_reset), color = Xr.Text, fontSize = XrType.Body)
            Text(
                stringResource(R.string.settings_tour_reset_caption),
                color = Xr.TextDim, fontSize = XrType.Caption, modifier = Modifier.padding(top = 2.dp, bottom = 10.dp),
            )
            Pill(stringResource(R.string.settings_tour_reset_button), selected = true) { app.tours.resetAll() }
        }
    }
}
