package dev.nargarnd.xrbuddy.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nargarnd.xrbuddy.glasses.Canvas
import dev.nargarnd.xrbuddy.glasses.GlassesController
import dev.nargarnd.xrbuddy.glasses.Viture
import dev.nargarnd.xrbuddy.ui.theme.Divider
import dev.nargarnd.xrbuddy.ui.theme.IconSquare
import dev.nargarnd.xrbuddy.ui.theme.Pill
import dev.nargarnd.xrbuddy.ui.theme.QuietButton
import dev.nargarnd.xrbuddy.ui.theme.SectionLabel
import dev.nargarnd.xrbuddy.ui.theme.Segmented
import dev.nargarnd.xrbuddy.ui.theme.ToggleRow
import dev.nargarnd.xrbuddy.ui.theme.ValueRow
import dev.nargarnd.xrbuddy.ui.theme.ValueSlider
import dev.nargarnd.xrbuddy.ui.theme.Xr
import dev.nargarnd.xrbuddy.glasses.GlassesState
import dev.nargarnd.xrbuddy.glasses.XrGlasses
import dev.nargarnd.xrbuddy.ui.theme.AvailableWhen
import kotlin.math.roundToInt
import dev.nargarnd.xrbuddy.ui.theme.XrType
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role

fun sizeName(size: Int) = when (size) {
    Viture.SIZE_SMALL -> "Small"; Viture.SIZE_MEDIUM -> "Medium"; Viture.SIZE_LARGE -> "Large"
    Viture.SIZE_EXTRA -> "Extra large"; Viture.SIZE_ULTRA -> "Ultra"; else -> "—"
}

/**
 * Why Anchor, Follow and Off are greyed, or null when the glasses have them. They are the head
 * tracking built into the glasses. Glasses whose sensor the app can read get XR Space instead, and
 * the reason says so (#200).
 */
fun headTrackingReason(name: String, builtIn: Boolean, appTracking: Boolean): String? = when {
    builtIn -> null
    appTracking -> "No built-in head tracking on $name. For windows that stay in place, open XR Space."
    else -> notAvailableOn(name)
}

/** The reason for a control the connected glasses don't have. */
fun notAvailableOn(name: String) = "Not available on $name"

fun dofName(dof: Int) = when (dof) { Viture.DOF_3 -> "Anchor"; Viture.DOF_SMOOTH_FOLLOW -> "Follow"; Viture.DOF_OFF -> "Off"; else -> "" }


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
                Pill(p.name, selected = matches(p, s), onLongClick = { menuFor = p.name }) { glasses.applyPreset(p) }
                DropdownMenu(expanded = menuFor == p.name, onDismissRequest = { menuFor = null }) {
                    DropdownMenuItem(text = { Text("Update with current settings") }, onClick = { presets.put(presets.fromCurrent(p.name, s)); menuFor = null })
                    DropdownMenuItem(text = { Text("Rename") }, onClick = { onRename(p); menuFor = null })
                    DropdownMenuItem(text = { Text("Delete") }, onClick = { presets.delete(p.name); menuFor = null })
                }
            }
        }
        if (showSave) Pill("+ Save current", dashed = true, onClick = onSave)
    }
}

/**
 * A preset reads as active when every value it sets matches the last known glasses values.
 * Known values survive the idle USB release, so the highlight does not vanish 15 s after a tap.
 */
private fun matches(p: GlassesPreset, s: GlassesState): Boolean {
    var compared = 0
    fun same(want: Int, have: Int): Boolean {
        if (want < 0) return true
        if (have < 0) return false
        compared++
        return want == have
    }
    return same(p.dof, s.dof) && same(p.brightness, s.brightness) && same(p.film, s.film) &&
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
    val link by app.glasses.state.collectAsStateWithLifecycle()
    val usb by app.glasses.usbPresent.collectAsStateWithLifecycle()
    val session by app.session.state.collectAsStateWithLifecycle()
    val otherHolds by app.session.sibling.holds.collectAsStateWithLifecycle()
    val otherKnown by app.session.sibling.known.collectAsStateWithLifecycle()
    val display by app.displays.display.collectAsStateWithLifecycle()
    return arrayOf(link, usb, session, otherHolds, otherKnown, display)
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
        Text("3D depth", color = Xr.Text, fontSize = XrType.Body)
        Segmented(SbsSession.Strength.entries.map { it.ordinal to it.label }, selected = settings.desktopStrength.ordinal) { i ->
            app.setDepthStrength(SbsSession.Strength.entries[i])
        }
        Text("For the 3D desktop and AI 3D video alike.", color = Xr.TextDim, fontSize = XrType.Caption)
    }
}

/** Settings › HUD: the HUD's colour, fill, glow and strokes. */
@Composable
fun HudControls(app: XrBuddyApp) {
    val settings by app.session.settings.collectAsStateWithLifecycle()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("HUD colour", color = Xr.Text, fontSize = XrType.Body)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            SessionManager.HUD_COLORS.forEach { (name, argb) ->
                val selected = settings.hudColor == argb
                Box(
                    Modifier.size(36.dp).clip(CircleShape)
                        .background(Color(argb))
                        .then(if (selected) Modifier.border(BorderStroke(3.dp, Xr.Text), CircleShape) else Modifier)
                        .selectable(selected = selected, role = Role.RadioButton) { app.session.setHudStyle(color = argb) }
                        .semantics { contentDescription = name },
                )
            }
        }
        ValueSlider("Fill", settings.hudFill, 0f..0.3f, 5, { v -> "${(v * 100).toInt()} %" }) { app.session.setHudStyle(fill = it) }
        ValueSlider("Glow", settings.hudGlow, 0f..1f, 9, { v -> "${(v * 100).toInt()} %" }) { app.session.setHudStyle(glow = it) }
        ValueSlider("Thick strokes", settings.hudStroke, 0f..1f, 19, { v -> "${(v * 100).roundToInt()} %" }) { app.session.setHudStyle(stroke = it) }
        Text("How solid headlines and big digits are: 0 % leaves them as outlines.", color = Xr.TextDim, fontSize = XrType.Caption)
    }
}

/**
 * Full glasses controls: the bottom sheet opened from "All controls" and from the trackpad. What the
 * glasses show (Standard / Wide / 3D / HUD) is the trackpad's Mode button.
 */
@Composable
fun GlassesPanel(glasses: XrGlasses, presets: PresetStore, noControl: String? = null, onConnect: () -> Unit = {}) {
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
    val name = s.marketName.ifEmpty { "These glasses" }
    val displayOnly = !(caps.dof || caps.recenter || caps.brightness || caps.volume || caps.dimming || caps.displaySize || caps.displayDistance || caps.sideMode)
    fun missing(has: Boolean) = if (has) null else notAvailableOn(name)

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text("Glasses", Modifier.weight(1f), color = Xr.Text, fontSize = XrType.Title, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.02).em)
            Text(
                when (s.phase) {
                    GlassesController.Phase.Connected -> s.marketName.ifEmpty { "Glasses" } + if (s.firmware.isNotEmpty()) " · fw ${s.firmware}" else ""
                    GlassesController.Phase.WaitingPermission -> "Waiting for USB permission…"
                    GlassesController.Phase.Connecting -> "Connecting…"
                    GlassesController.Phase.Error -> "Link error"
                    // The link opens when a control is used: nothing is wrong (#153). With no glasses
                    // or no permission the reason shows under it, so this does not say "Ready".
                    GlassesController.Phase.Disconnected -> if (noControl == null) "Ready" else "Not connected"
                },
                color = if (s.phase == GlassesController.Phase.Error) Xr.Bad else Xr.TextDim, fontSize = XrType.Small,
            )
        }
        if (displayOnly) {
            Text("$name are display-only: XR Buddy can't change their settings. Use the buttons on the glasses.", color = Xr.TextMuted, fontSize = XrType.Small)
        }
        // Why the link can't open (no USB control, a permission not given): the modes and controls
        // that need it do nothing until then. Connect asks for the permission again.
        if (noControl != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(noControl, Modifier.weight(1f), color = Xr.Warn, fontSize = XrType.Small)
                QuietButton("Connect", color = Xr.Accent, onClick = onConnect)
            }
        } else if (!connected && s.phase == GlassesController.Phase.Error && s.lastError.isNotEmpty()) {
            Text(s.lastError, color = Xr.TextDim, fontSize = XrType.Small)
        }

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("Presets", Modifier.weight(1f))
                QuietButton("Edit", color = Xr.Accent) { editorOpen = true }
            }
            AvailableWhen(missing(caps.dof || caps.brightness), showReason = !displayOnly) {
                PresetChips(glasses, presets, showSave = true, onSave = { saveDialog = true }, onRename = { renameTarget = it })
            }
        }

        if (!caps.dof || s.supportsNativeDof || !connected) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionLabel("Head tracking")
                AvailableWhen(headTrackingReason(name, caps.dof, caps.hostImu), showReason = !displayOnly) { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Segmented(
                        listOf(Viture.DOF_3 to "Anchor", Viture.DOF_SMOOTH_FOLLOW to "Follow", Viture.DOF_OFF to "Off"),
                        selected = s.dof, modifier = Modifier.weight(1f),
                    ) { glasses.setDof(it) }
                    IconSquare(Icons.Filled.CenterFocusStrong, "Recenter") { glasses.recenter() }
                } }
                // Where the choice is greyed, its reason says enough.
                if (caps.dof) Text("Anchor: the screen stays where it is. Follow: it moves smoothly with your head. Off: it stays fixed in front of your eyes.", color = Xr.TextDim, fontSize = XrType.Caption)
                if (Canvas.of(s.displayMode) == Canvas.UltraWide) {
                    Text("Wide works with Anchor only. Switch to Standard for Follow or Off.", color = Xr.TextDim, fontSize = XrType.Caption)
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            AvailableWhen(missing(caps.brightness), showReason = !displayOnly) { ValueSlider("Brightness", s.brightness.toFloat(), 0f..Viture.BEAST_BRIGHTNESS_MAX.toFloat(), Viture.BEAST_BRIGHTNESS_MAX - 1,
                { v -> if (s.brightness < 0) "—" else "${v.toInt()} / ${Viture.BEAST_BRIGHTNESS_MAX}" }) { glasses.setBrightness(it.toInt()) } }
            AvailableWhen(missing(caps.volume), showReason = !displayOnly) { ValueSlider("Volume", s.volume.toFloat(), 0f..caps.volumeMax.coerceAtLeast(1).toFloat(), caps.volumeMax.coerceAtLeast(1) - 1,
                { v -> if (s.volume < 0) "—" else "${v.toInt()} / ${caps.volumeMax}" }) { glasses.setVolume(it.toInt()) } }
            AvailableWhen(missing(caps.dimming), showReason = !displayOnly) { ValueSlider("Lens tint", s.film.toFloat(), 0f..Viture.BEAST_FILM_STEPS.toFloat(), Viture.BEAST_FILM_STEPS - 1,
                { v -> if (s.film < 0) "—" else "${v.toInt()} / ${Viture.BEAST_FILM_STEPS}" }) { glasses.setFilmSteps(it.toInt()) } }
        }

        if (!caps.displaySize || s.supportsNativeDof || !connected) {
            Column {
                Divider()
                AvailableWhen(missing(caps.displaySize), showReason = !displayOnly) { Box {
                    ValueRow("Screen size", sizeName(s.displaySize), onClick = { sizeMenu = true })
                    DropdownMenu(expanded = sizeMenu, onDismissRequest = { sizeMenu = false }) {
                        listOf(Viture.SIZE_SMALL, Viture.SIZE_MEDIUM, Viture.SIZE_LARGE, Viture.SIZE_EXTRA, Viture.SIZE_ULTRA).forEach { size ->
                            DropdownMenuItem(text = { Text(sizeName(size)) }, onClick = { glasses.setDisplaySize(size); sizeMenu = false })
                        }
                    }
                } }
                if (s.displayDistance >= 1) {
                    // 1..9 most likely spans 1.0–5.0 m in 0.5 m steps (inference); the glasses refuse 10 (#183, docs/VITURE-PROTOCOL.md).
                    ValueSlider("Screen distance", s.displayDistance.toFloat(), 1f..Viture.BEAST_DISTANCE_MAX.toFloat(), Viture.BEAST_DISTANCE_MAX - 2, { v -> "${v.toInt()} · ~${"%.1f".format(1.0 + (v.toInt() - 1) * 0.5)} m" }) { glasses.setDisplayDistance(it.toInt()) }
                }
                AvailableWhen(missing(caps.sideMode), showReason = !displayOnly) {
                    ToggleRow("Side mode", s.sideMode == 1, caption = "Image to one side · needs Follow or Off (switches to Follow)") { glasses.setSideMode(it) }
                }
            }
        }
        if (connected && s.lastError.isNotEmpty()) Text("Last error: ${s.lastError}", color = Xr.Bad, fontSize = XrType.Caption)
        Spacer(Modifier.height(4.dp))
    }

    if (editorOpen) {
        AlertDialog(
            onDismissRequest = { editorOpen = false },
            title = { Text("Edit presets") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    presetList.forEach { p ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(p.name, Modifier.weight(1f))
                            TextButton(onClick = { presets.put(presets.fromCurrent(p.name, s)) }) { Text("Update") }
                            TextButton(onClick = { renameTarget = p }) { Text("Rename") }
                            TextButton(onClick = { presets.delete(p.name) }) { Text("Delete") }
                        }
                    }
                    TextButton(onClick = { presets.resetToDefaults() }) { Text("Restore default presets") }
                }
            },
            confirmButton = { TextButton(onClick = { editorOpen = false }) { Text("Done") } },
        )
    }
    if (saveDialog) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { saveDialog = false },
            title = { Text("Save current settings as preset") },
            text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, label = { Text("Name") }) },
            confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { presets.put(presets.fromCurrent(name.trim(), s)); saveDialog = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { saveDialog = false }) { Text("Cancel") } },
        )
    }
    renameTarget?.let { target ->
        var name by remember(target) { mutableStateOf(target.name) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename preset") },
            text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true) },
            confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { presets.rename(target.name, name.trim()); renameTarget = null }) { Text("Rename") } },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancel") } },
        )
    }
}
