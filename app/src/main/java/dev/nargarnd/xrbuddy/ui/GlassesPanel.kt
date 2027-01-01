package dev.nargarnd.xrbuddy.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.session.SessionManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.media.SbsSession
import androidx.annotation.StringRes
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nargarnd.xrbuddy.glasses.Canvas
import dev.nargarnd.xrbuddy.glasses.GlassesBatch
import dev.nargarnd.xrbuddy.glasses.GlassesController
import dev.nargarnd.xrbuddy.glasses.OneSBrightness
import dev.nargarnd.xrbuddy.glasses.OneSDisplay
import dev.nargarnd.xrbuddy.glasses.OneSMode
import dev.nargarnd.xrbuddy.glasses.Viture
import dev.nargarnd.xrbuddy.text.UiText
import dev.nargarnd.xrbuddy.ui.theme.Divider
import dev.nargarnd.xrbuddy.ui.theme.IconSquare
import dev.nargarnd.xrbuddy.ui.theme.Pill
import dev.nargarnd.xrbuddy.ui.theme.PrimaryButton
import dev.nargarnd.xrbuddy.ui.theme.QuietButton
import dev.nargarnd.xrbuddy.ui.theme.SectionLabel
import dev.nargarnd.xrbuddy.ui.theme.Segmented
import dev.nargarnd.xrbuddy.ui.theme.ToggleRow
import dev.nargarnd.xrbuddy.ui.theme.ValueRow
import dev.nargarnd.xrbuddy.ui.theme.ValueSlider
import dev.nargarnd.xrbuddy.ui.theme.Xr
import dev.nargarnd.xrbuddy.glasses.GlassesState
import dev.nargarnd.xrbuddy.glasses.TintScale
import dev.nargarnd.xrbuddy.glasses.XrGlasses
import dev.nargarnd.xrbuddy.ui.theme.AvailableWhen
import dev.nargarnd.xrbuddy.util.text
import kotlin.math.roundToInt
import dev.nargarnd.xrbuddy.ui.theme.XrType
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role

@Composable
fun sizeName(size: Int): String = when (size) {
    Viture.SIZE_SMALL -> stringResource(R.string.glasses_size_small)
    Viture.SIZE_MEDIUM -> stringResource(R.string.glasses_size_medium)
    Viture.SIZE_LARGE -> stringResource(R.string.glasses_size_large)
    Viture.SIZE_EXTRA -> stringResource(R.string.glasses_size_extra)
    Viture.SIZE_ULTRA -> stringResource(R.string.glasses_size_ultra)
    else -> "—"
}

/**
 * Why Anchor, Follow and Off are greyed, or null when the glasses have them. They are the head
 * tracking built into the glasses. Glasses whose sensor the app can read get XR Space instead, and
 * the reason says so (#200). [name]: the glasses' model, empty when it is not known.
 */
fun headTrackingReason(name: String, builtIn: Boolean, appTracking: Boolean): UiText? = when {
    builtIn -> null
    !appTracking -> notAvailableOn(name)
    name.isEmpty() -> UiText(R.string.glasses_no_tracking)
    else -> UiText(R.string.glasses_no_tracking_on, name)
}

/** The reason for a control the connected glasses don't have. [name]: their model, empty when it is not known. */
fun notAvailableOn(name: String): UiText = if (name.isEmpty()) UiText(R.string.glasses_not_available) else UiText(R.string.glasses_not_available_on, name)

/** The name of a head tracking mode; empty for an unknown one. */
@Composable
fun dofName(dof: Int): String = when (dof) {
    Viture.DOF_3 -> stringResource(R.string.glasses_dof_anchor)
    Viture.DOF_SMOOTH_FOLLOW -> stringResource(R.string.glasses_dof_follow)
    Viture.DOF_OFF -> stringResource(R.string.glasses_dof_off)
    else -> ""
}

/** The name a preset shows: a built-in one's in the user's language, any other as the user wrote it. */
fun GlassesPreset.title(context: Context): String = PresetStore.BUILT_IN[name]?.takeIf { !own }?.let { context.getString(it) } ?: name

@Composable
fun GlassesPreset.title(): String = title(LocalContext.current)

/** Preset chips: tap applies, long-press opens Update / Rename / Delete. Shared by the main card and the sheet. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun PresetChips(glasses: XrGlasses, presets: PresetStore, showSave: Boolean = false, onSave: () -> Unit = {}, onRename: (GlassesPreset) -> Unit = {}) {
    val s by glasses.state.collectAsStateWithLifecycle()
    val presetList by presets.presets.collectAsStateWithLifecycle()
    var menuFor by remember { mutableStateOf<String?>(null) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        presetList.forEach { p ->
            Box {
                Pill(p.title(), selected = matches(p, s), onLongClick = { menuFor = p.id }) { glasses.applyPreset(p) }
                DropdownMenu(expanded = menuFor == p.id, onDismissRequest = { menuFor = null }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.glasses_preset_update_long)) }, onClick = { presets.put(presets.fromCurrent(p.name, s, p.own)); menuFor = null })
                    DropdownMenuItem(text = { Text(stringResource(R.string.common_rename)) }, onClick = { onRename(p); menuFor = null })
                    DropdownMenuItem(text = { Text(stringResource(R.string.common_delete)) }, onClick = { presets.delete(p); menuFor = null })
                }
            }
        }
        if (showSave) Pill(stringResource(R.string.glasses_preset_save_current), dashed = true, onClick = onSave)
    }
}

/**
 * A preset reads as active when every value it sets matches the last known glasses values.
 * Known values survive the idle USB release, so the highlight does not vanish 15 s after a tap.
 */
internal fun matches(p: GlassesPreset, s: GlassesState): Boolean {
    var compared = 0
    fun same(want: Int, have: Int): Boolean {
        if (want < 0) return true
        if (have < 0) return false
        compared++
        return want == have
    }
    val brightnessMatches = s.oneSBrightness?.let {
        same(OneSBrightness.target(p.brightness, p.brightness1s) ?: -1, it.level)
    } ?: same(p.brightness, s.brightness)
    return same(p.dof, s.dof) && brightnessMatches && same(p.film, s.film) &&
        same(p.size, s.displaySize) && same(p.volume, s.volume) &&
        (p.distance < 1 || (s.displayDistance >= 1 && p.distance == s.displayDistance).also { if (it) compared++ }) &&
        same(p.sideMode, s.sideMode) && compared > 0
}

/**
 * Every input of [XrGlasses.controlUnavailable], as `remember` keys: a reason built from it is read
 * again when the link, the USB device, the glasses display, the session or the other build's hold changes.
 */
@Composable
fun glassesControlInputs(app: XrBuddyApp): Array<Any?> {
    val driver by app.glasses.active.collectAsStateWithLifecycle()
    val link by app.glasses.state.collectAsStateWithLifecycle()
    val usb by app.glasses.usbPresent.collectAsStateWithLifecycle()
    val session by app.session.state.collectAsStateWithLifecycle()
    val otherHolds by app.session.sibling.holds.collectAsStateWithLifecycle()
    val otherKnown by app.session.sibling.known.collectAsStateWithLifecycle()
    val display by app.displays.display.collectAsStateWithLifecycle()
    return arrayOf(driver, link, usb, session, otherHolds, otherKnown, display)
}

/**
 * The glasses controls as a bottom sheet (main screen "All controls", trackpad eye button).
 * Content scrolls: with the distance slider present the panel is taller than the phone screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlassesSheet(app: XrBuddyApp, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = Xr.Surface) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp).padding(bottom = 24.dp).navigationBarsPadding(),
        ) {
            val inputs = glassesControlInputs(app)
            val noControl = remember(*inputs) { app.glasses.controlUnavailable }
            GlassesPanel(app.glasses, app.presets, noControl, onConnect = { app.session.connectGlasses() })
        }
    }
}

/**
 * Settings › 3D: one 3D depth for the 3D desktop and AI 3D video. The modes themselves are picked
 * with the trackpad's Mode button.
 */
@Composable
fun DepthControls(app: XrBuddyApp) {
    val settings by app.session.settings.collectAsStateWithLifecycle()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.glasses_depth), color = Xr.Text, fontSize = XrType.Body)
        Segmented(SbsSession.Strength.entries.map { it.ordinal to stringResource(it.label) }, selected = settings.desktopStrength.ordinal) { i ->
            app.setDepthStrength(SbsSession.Strength.entries[i])
        }
        Text(stringResource(R.string.glasses_depth_caption), color = Xr.TextDim, fontSize = XrType.Caption)
    }
}

/** What TalkBack reads for each of [SessionManager.HUD_COLORS]. */
private val HUD_COLOUR_NAMES = mapOf(
    "Mint" to R.string.glasses_hud_mint, "Cyan" to R.string.glasses_hud_cyan, "Amber" to R.string.glasses_hud_amber,
    "Magenta" to R.string.glasses_hud_magenta, "White" to R.string.glasses_hud_white,
)

/** Settings › HUD: the HUD's colour, fill, glow and strokes. */
@Composable
fun HudControls(app: XrBuddyApp) {
    val settings by app.session.settings.collectAsStateWithLifecycle()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.glasses_hud_colour), color = Xr.Text, fontSize = XrType.Body)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            SessionManager.HUD_COLORS.forEach { (key, argb) ->
                val colour = HUD_COLOUR_NAMES[key]?.let { stringResource(it) } ?: key
                val selected = settings.hudColor == argb
                Box(
                    Modifier.size(36.dp).clip(CircleShape)
                        .background(Color(argb))
                        .then(if (selected) Modifier.border(BorderStroke(3.dp, Xr.Text), CircleShape) else Modifier)
                        .selectable(selected = selected, role = Role.RadioButton) { app.session.setHudStyle(color = argb) }
                        .semantics { contentDescription = colour },
                )
            }
        }
        ValueSlider(stringResource(R.string.glasses_hud_fill), settings.hudFill, 0f..0.3f, 5, { v -> "${(v * 100).toInt()} %" }) { app.session.setHudStyle(fill = it) }
        ValueSlider(stringResource(R.string.glasses_hud_glow), settings.hudGlow, 0f..1f, 9, { v -> "${(v * 100).toInt()} %" }) { app.session.setHudStyle(glow = it) }
        ValueSlider(stringResource(R.string.glasses_hud_strokes), settings.hudStroke, 0f..1f, 19, { v -> "${(v * 100).roundToInt()} %" }) { app.session.setHudStyle(stroke = it) }
        Text(stringResource(R.string.glasses_hud_strokes_caption), color = Xr.TextDim, fontSize = XrType.Caption)
    }
}

/** Both the home card and the full panel use the same brightness range and command. */
@Composable
internal fun BrightnessSlider(glasses: XrGlasses, state: GlassesState) {
    val native = state.oneSBrightness
    if (native != null) {
        LifecycleResumeEffect(glasses, state.device) {
            val stop = glasses.observeBrightness()
            onPauseOrDispose { stop() }
        }
    }
    val max = native?.maxIndex ?: Viture.BEAST_BRIGHTNESS_MAX
    val level = native?.level ?: state.brightness
    val context = LocalContext.current
    key(state.device, native != null, max) {
        ValueSlider(
            stringResource(R.string.common_brightness), level.toFloat(), 0f..max.toFloat(), max - 1,
            { v ->
                val index = v.roundToInt()
                when {
                    native == null && level < 0 -> "—"
                    native?.confirmed == false && index == level ->
                        context.getString(R.string.glasses_brightness_unconfirmed, index, max)
                    else -> "$index / $max"
                }
            },
            unreadText = if (native != null && level < 0) stringResource(R.string.glasses_brightness_range, max) else null,
        ) { value ->
            val index = value.roundToInt()
            val current = glasses.state.value
            // Ignore a gesture started on a different device or before the range changed.
            if (current.device == state.device && current.oneSBrightness?.maxIndex == native?.maxIndex) {
                if (native == null) glasses.setBrightness(index)
                else glasses.applyBatch(GlassesBatch(brightness1s = index))
            }
        }
    }
}

/** Device modes are independent of the VITURE DoF settings and presets. */
@Composable
private fun OneSSpatialControls(glasses: XrGlasses, state: GlassesState, connected: Boolean) {
    val spatial = state.oneSSpatial
    val busy = spatial.pending || state.oneSDisplay.pending
    val mode = spatial.mode
    val stabilized = spatial.stabilized
    val unread = stringResource(R.string.glasses_1s_unread)
    val disabled = when {
        !connected -> stringResource(R.string.glasses_link_none)
        spatial.tracking -> stringResource(R.string.glasses_1s_tracking)
        busy -> stringResource(R.string.glasses_1s_pending)
        mode == null -> unread
        else -> null
    }
    val needsRead = mode == null || (mode == OneSMode.Follow && stabilized == null) || spatial.failed
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(stringResource(R.string.glasses_1s_mode), Modifier.weight(1f))
            if (mode == OneSMode.SideView) {
                Text(stringResource(R.string.glasses_side), color = Xr.TextMuted, fontSize = XrType.Small)
            }
            if (connected && !busy && needsRead) {
                QuietButton(stringResource(R.string.glasses_1s_refresh), color = Xr.Accent) { glasses.refreshBrightness() }
            }
        }
        AvailableWhen(disabled, showReason = connected) {
            val modes = listOf(OneSMode.Anchor, OneSMode.Follow)
            Segmented(
                options = listOf(0 to stringResource(R.string.glasses_1s_anchor), 1 to stringResource(R.string.glasses_dof_follow)),
                selected = mode?.let(modes::indexOf) ?: -1, modifier = Modifier.fillMaxWidth(),
            ) { index ->
                val next = modes[index]
                if (disabled == null && mode != next) glasses.setOneSMode(next)
            }
        }
        val label = stringResource(R.string.glasses_1s_stabilizer)
        if (mode == OneSMode.Anchor || mode == OneSMode.SideView) {
            ValueRow(label, stringResource(R.string.glasses_1s_follow_only))
        } else if (mode == null || stabilized == null) {
            ValueRow(label, unread)
        } else {
            AvailableWhen(disabled, showReason = false) {
                ToggleRow(label, stabilized) { enabled ->
                    if (disabled == null && mode == OneSMode.Follow) glasses.setOneSStabilizer(enabled)
                }
            }
        }
        if (connected && !busy && spatial.failed) {
            Text(stringResource(R.string.glasses_1s_failed), color = Xr.Warn, fontSize = XrType.Caption)
        }
    }
}

/** The 1S labels its five scale presets in inches at the current distance. */
@Composable
private fun OneSDisplayControls(glasses: XrGlasses, state: GlassesState, connected: Boolean) {
    val display = state.oneSDisplay
    val size = display.sizePercent
    val distance = display.distanceMetres
    val distances = OneSDisplay.Field.Distance.stops
    val mode = state.oneSSpatial.mode
    val context = LocalContext.current
    val unread = stringResource(R.string.glasses_1s_unread)

    fun canAdjust(current: GlassesState) = connected && current.phase == GlassesController.Phase.Connected &&
        current.device == state.device && current.oneSSpatial.mode == mode &&
        (mode == OneSMode.Anchor || mode == OneSMode.Follow) &&
        !current.oneSSpatial.tracking && !current.oneSSpatial.pending && !current.oneSDisplay.pending

    val ready = canAdjust(state)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(stringResource(R.string.glasses_1s_screen), Modifier.weight(1f))
            if (ready && (size == null || distance == null || display.feedback == OneSDisplay.Feedback.Rejected)) {
                QuietButton(stringResource(R.string.glasses_1s_refresh), color = Xr.Accent) { glasses.refreshBrightness() }
            }
        }
        // Cancel a drag if the glasses, mode or availability changes before release.
        key(state.device, mode, ready, distance) {
            ValueSlider(
                stringResource(R.string.glasses_distance), (distance ?: distances.first()).toFloat(),
                distances.first().toFloat()..distances.last().toFloat(), distances.size - 2,
                { context.getString(R.string.glasses_1s_distance_value, it.roundToInt()) },
                enabled = ready && distance != null, unreadText = if (distance == null) unread else null,
            ) { value ->
                val current = glasses.state.value
                if (distance != null && canAdjust(current) && current.oneSDisplay.distanceMetres == distance) {
                    glasses.setOneSScreenDistance(value.roundToInt())
                }
            }
        }
        val actual = display.inches?.let { stringResource(R.string.glasses_1s_inches, it) }
            ?: size?.let { stringResource(R.string.glasses_1s_size_value, it) } ?: unread
        ValueRow(stringResource(R.string.glasses_size), actual)
        if (distance != null && display.sizeOptions.isNotEmpty()) {
            val disabled = when {
                !connected -> stringResource(R.string.glasses_link_none)
                state.oneSSpatial.tracking -> stringResource(R.string.glasses_1s_tracking)
                mode == OneSMode.SideView -> stringResource(R.string.glasses_1s_screen_modes)
                size == null || mode == null -> unread
                !ready -> stringResource(R.string.glasses_1s_pending)
                else -> null
            }
            key(state.device, mode, distance, display.menu) {
                AvailableWhen(disabled, showReason = false) {
                    Segmented(
                        options = display.sizeOptions.map { (percent, inches) ->
                            percent to stringResource(R.string.glasses_1s_inches_short, inches)
                        },
                        selected = display.selectedPercent ?: -1, modifier = Modifier.fillMaxWidth(),
                    ) { percent ->
                        val current = glasses.state.value
                        if (disabled == null && canAdjust(current) && current.oneSDisplay.sizePercent != null &&
                            current.oneSDisplay.distanceMetres == distance && current.oneSDisplay.menu == display.menu) {
                            glasses.setOneSScreenSize(percent, distance)
                        }
                    }
                }
            }
        }
        PrimaryButton(stringResource(R.string.glasses_recenter), Icons.Filled.CenterFocusStrong, enabled = ready) {
            if (canAdjust(glasses.state.value)) glasses.recenterOneS()
        }
        val note = when {
            connected && mode == OneSMode.SideView -> R.string.glasses_1s_screen_modes
            !ready -> null // The mode section already explains why these controls are disabled.
            else -> when (display.feedback) {
                OneSDisplay.Feedback.Accepted -> R.string.glasses_1s_recenter_accepted
                OneSDisplay.Feedback.Rejected -> R.string.glasses_1s_failed
                OneSDisplay.Feedback.LongPress -> R.string.glasses_1s_long_press
                null -> null
            }
        }
        if (note != null) {
            Text(stringResource(note), color = if (note == R.string.glasses_1s_failed) Xr.Warn else Xr.TextDim, fontSize = XrType.Caption)
        }
    }
}

/**
 * Full glasses controls: the bottom sheet opened from "All controls" and from the trackpad. What the
 * glasses show (Standard / Wide / 3D / HUD) is the trackpad's Mode button.
 */
@Composable
fun GlassesPanel(glasses: XrGlasses, presets: PresetStore, noControl: UiText? = null, onConnect: () -> Unit = {}) {
    val s by glasses.state.collectAsStateWithLifecycle()
    val presetList by presets.presets.collectAsStateWithLifecycle()
    var saveDialog by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<GlassesPreset?>(null) }
    var editorOpen by remember { mutableStateOf(false) }
    var sizeMenu by remember { mutableStateOf(false) }
    val connected = s.phase == GlassesController.Phase.Connected
    // Controls these glasses don't have are greyed. Display-only glasses have none: one banner says
    // so and the controls are greyed without repeating it.
    val caps by glasses.capabilities.collectAsStateWithLifecycle()
    val name = s.marketName
    val displayOnly = !(caps.dof || caps.recenter || caps.brightness || caps.volume || caps.dimming || caps.displaySize || caps.displayDistance || caps.sideMode)
    val context = LocalContext.current
    // AvailableWhen puts its caption above the disabled row, just below the preceding control.
    fun missing(has: Boolean, @StringRes feature: Int) = if (has) null else
        context.getString(R.string.glasses_control_unavailable, context.getString(feature))

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.Bottom) {
            Text(stringResource(R.string.common_glasses), color = Xr.Text, fontSize = XrType.Title, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.02).em)
            Text(
                when (s.phase) {
                    GlassesController.Phase.Connected -> s.marketName.ifEmpty { stringResource(R.string.common_glasses) }.let {
                        if (s.firmware.isEmpty()) it else stringResource(R.string.glasses_firmware, it, s.firmware)
                    }
                    GlassesController.Phase.WaitingPermission -> stringResource(R.string.glasses_link_permission)
                    GlassesController.Phase.Connecting -> stringResource(R.string.glasses_link_connecting)
                    GlassesController.Phase.Error -> stringResource(R.string.glasses_link_error)
                    // The link opens when a control is used: nothing is wrong (#153). With no glasses
                    // or no permission the reason shows under it, so this does not say "Ready".
                    GlassesController.Phase.Disconnected -> stringResource(if (noControl == null) R.string.glasses_link_ready else R.string.glasses_link_none)
                },
                color = if (s.phase == GlassesController.Phase.Error) Xr.Bad else Xr.TextDim, fontSize = XrType.Small,
            )
        }
        if (displayOnly && caps.hostImu) {
            Text(stringResource(R.string.xreal_controls), color = Xr.TextMuted, fontSize = XrType.Small)
        } else if (caps.ownTrackingByHand) {
            Text(stringResource(R.string.xreal_usb_controls), color = Xr.TextMuted, fontSize = XrType.Small)
        } else if (displayOnly) {
            Text(if (name.isEmpty()) stringResource(R.string.glasses_display_only) else stringResource(R.string.glasses_display_only_of, name), color = Xr.TextMuted, fontSize = XrType.Small)
        }
        // Why the link can't open (no USB control, a permission not given): the modes and controls
        // that need it do nothing until then. Connect asks for the permission again.
        if (noControl != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(noControl.text(), Modifier.weight(1f), color = Xr.Warn, fontSize = XrType.Small)
                QuietButton(stringResource(R.string.glasses_connect), color = Xr.Accent, onClick = onConnect)
            }
        } else if (!connected && s.phase == GlassesController.Phase.Error) {
            s.lastError?.let { Text(it.text(), color = Xr.TextDim, fontSize = XrType.Small) }
        }

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel(stringResource(R.string.glasses_presets), Modifier.weight(1f))
                QuietButton(stringResource(R.string.glasses_presets_edit), color = Xr.Accent) { editorOpen = true }
            }
            AvailableWhen(missing(caps.dof || caps.brightness, R.string.glasses_presets), showReason = !displayOnly) {
                PresetChips(glasses, presets, showSave = true, onSave = { saveDialog = true }, onRename = { renameTarget = it })
            }
        }

        if (s.oneSBrightness != null) {
            OneSSpatialControls(glasses, s, connected && noControl == null)
            OneSDisplayControls(glasses, s, connected && noControl == null)
        } else if (!caps.dof || s.supportsNativeDof || !connected) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionLabel(stringResource(R.string.glasses_tracking))
                val reason = if (caps.ownTrackingByHand) stringResource(R.string.xreal_follow)
                    else headTrackingReason(name, caps.dof, caps.hostImu)?.text()
                AvailableWhen(reason, showReason = !displayOnly || caps.ownTrackingByHand) { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Segmented(
                        listOf(Viture.DOF_3, Viture.DOF_SMOOTH_FOLLOW, Viture.DOF_OFF).map { it to dofName(it) },
                        selected = s.dof, modifier = Modifier.weight(1f),
                    ) { glasses.setDof(it) }
                    IconSquare(Icons.Filled.CenterFocusStrong, stringResource(R.string.glasses_recenter)) { glasses.recenter() }
                } }
                // Where the choice is greyed, its reason says enough.
                if (caps.dof) Text(stringResource(R.string.glasses_tracking_caption), color = Xr.TextDim, fontSize = XrType.Caption)
                if (caps.dof && Canvas.of(s.displayMode) == Canvas.UltraWide) {
                    Text(stringResource(R.string.glasses_tracking_wide), color = Xr.TextDim, fontSize = XrType.Caption)
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            AvailableWhen(missing(caps.brightness, R.string.common_brightness), showReason = !displayOnly) {
                BrightnessSlider(glasses, s)
            }
            if (caps.brightness && s.oneSBrightness != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(if (s.oneSBrightness?.count == null) R.string.glasses_brightness_fallback
                            else R.string.glasses_brightness_buttons),
                        modifier = Modifier.weight(1f), color = Xr.TextDim, fontSize = XrType.Caption,
                    )
                    QuietButton(stringResource(R.string.glasses_brightness_refresh), color = Xr.Accent) { glasses.refreshBrightness() }
                }
            }
            AvailableWhen(missing(caps.dimming, R.string.glasses_tint), showReason = !displayOnly) {
                val scale = caps.tintScale
                val level = scale.indexOf(s.film)
                ValueSlider(
                    stringResource(R.string.glasses_tint), level.toFloat(), 0f..scale.maxIndex.toFloat(), scale.maxIndex - 1,
                    { v ->
                        val index = v.roundToInt()
                        when {
                            scale == TintScale.ThreeLevels -> {
                                val label = when (index) {
                                    0 -> R.string.glasses_tint_clear
                                    1 -> R.string.glasses_tint_medium
                                    else -> R.string.glasses_tint_dark
                                }
                                context.getString(R.string.glasses_tint_level, context.getString(label), index + 1, scale.maxIndex + 1)
                            }
                            level < 0 -> "—"
                            else -> "$index / ${scale.maxIndex}"
                        }
                    },
                    unreadText = if (level < 0 && scale == TintScale.ThreeLevels)
                        stringResource(R.string.glasses_tint_unread, scale.maxIndex + 1) else null,
                ) { glasses.setFilmSteps(scale.stepAt(it.roundToInt())) }
            }
            AvailableWhen(missing(caps.volume, R.string.glasses_volume), showReason = !displayOnly) { ValueSlider(stringResource(R.string.glasses_volume), s.volume.toFloat(), 0f..caps.volumeMax.coerceAtLeast(1).toFloat(), caps.volumeMax.coerceAtLeast(1) - 1,
                { v -> if (s.volume < 0) "—" else "${v.toInt()} / ${caps.volumeMax}" }) { glasses.setVolume(it.toInt()) } }
        }

        if (!caps.displaySize || s.supportsNativeDof || !connected) {
            Column {
                Divider()
                if (s.oneSBrightness == null) {
                    AvailableWhen(missing(caps.displaySize, R.string.glasses_size), showReason = !displayOnly) { Box {
                        ValueRow(stringResource(R.string.glasses_size), sizeName(s.displaySize), onClick = { sizeMenu = true })
                        DropdownMenu(expanded = sizeMenu, onDismissRequest = { sizeMenu = false }) {
                            listOf(Viture.SIZE_SMALL, Viture.SIZE_MEDIUM, Viture.SIZE_LARGE, Viture.SIZE_EXTRA, Viture.SIZE_ULTRA).forEach { size ->
                                DropdownMenuItem(text = { Text(sizeName(size)) }, onClick = { glasses.setDisplaySize(size); sizeMenu = false })
                            }
                        }
                    } }
                    if (s.displayDistance >= 1) {
                        // 1..9 most likely spans 1.0–5.0 m in 0.5 m steps (inference); the glasses refuse 10 (#183, docs/VITURE-PROTOCOL.md).
                        ValueSlider(stringResource(R.string.glasses_distance), s.displayDistance.toFloat(), 1f..Viture.BEAST_DISTANCE_MAX.toFloat(), Viture.BEAST_DISTANCE_MAX - 2, { v -> context.getString(R.string.glasses_distance_value, v.toInt(), 1.0 + (v.toInt() - 1) * 0.5) }) { glasses.setDisplayDistance(it.toInt()) }
                    }
                }
                AvailableWhen(missing(caps.sideMode, R.string.glasses_side), showReason = !displayOnly) {
                    ToggleRow(stringResource(R.string.glasses_side), s.sideMode == 1, caption = stringResource(R.string.glasses_side_caption)) { glasses.setSideMode(it) }
                }
            }
        }
        if (connected) s.lastError?.let { Text(stringResource(R.string.glasses_last_error, it.text()), color = Xr.Bad, fontSize = XrType.Caption) }
        Spacer(Modifier.height(4.dp))
    }

    if (editorOpen) {
        AlertDialog(
            onDismissRequest = { editorOpen = false },
            title = { Text(stringResource(R.string.glasses_presets_edit_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    presetList.forEach { p ->
                        // The buttons go under the name where the two do not fit on one line.
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                            Text(p.title())
                            FlowRow {
                                TextButton(onClick = { presets.put(presets.fromCurrent(p.name, s, p.own)) }) { Text(stringResource(R.string.glasses_preset_update)) }
                                TextButton(onClick = { renameTarget = p }) { Text(stringResource(R.string.common_rename)) }
                                TextButton(onClick = { presets.delete(p) }) { Text(stringResource(R.string.common_delete)) }
                            }
                        }
                    }
                    TextButton(onClick = { presets.resetToDefaults() }) { Text(stringResource(R.string.glasses_presets_restore)) }
                }
            },
            confirmButton = { TextButton(onClick = { editorOpen = false }) { Text(stringResource(R.string.common_done)) } },
        )
    }
    if (saveDialog) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { saveDialog = false },
            title = { Text(stringResource(R.string.glasses_preset_save_title)) },
            text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, label = { Text(stringResource(R.string.glasses_preset_name)) }) },
            confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = {
                // The name of a preset that is there replaces it, as it reads on its chip.
                val there = PresetStore.shownAs(presetList, name.trim()) { it.title(context) }
                presets.put(presets.fromCurrent(there?.name ?: name.trim(), s, own = there?.own ?: true)); saveDialog = false
            }) { Text(stringResource(R.string.glasses_preset_save)) } },
            dismissButton = { TextButton(onClick = { saveDialog = false }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }
    renameTarget?.let { target ->
        // Starts with the name on the chip; a built-in preset that keeps it stays the built-in one.
        val title = target.title()
        var name by remember(target) { mutableStateOf(title) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text(stringResource(R.string.glasses_preset_rename_title)) },
            text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true) },
            confirmButton = { TextButton(enabled = name.isNotBlank() && (name.trim() == title || PresetStore.shownAs(presetList, name.trim()) { it.title(context) } == null), onClick = { if (name.trim() != title) presets.rename(target, name.trim()); renameTarget = null }) { Text(stringResource(R.string.common_rename)) } },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }
}
