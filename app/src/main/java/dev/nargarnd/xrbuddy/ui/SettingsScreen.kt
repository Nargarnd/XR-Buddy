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
import androidx.compose.ui.unit.sp
import dev.nargarnd.xrbuddy.session.PicturePath
import dev.nargarnd.xrbuddy.session.SessionManager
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import dev.nargarnd.xrbuddy.ui.theme.AvailableWhen
import dev.nargarnd.xrbuddy.tour.Tours
import dev.nargarnd.xrbuddy.tour.tourAnchor
import dev.nargarnd.xrbuddy.ui.theme.Pill

/** Glasses display densities worth offering; 240 is the "Calm cockpit" design density. */
private val DENSITIES = listOf(200, 240, 280, 320)

/** Settings ("Calm cockpit" A): one row a subsection, A to Z, then Advanced ([SETTINGS_SECTIONS]). */
@Composable
internal fun SettingsScreen(onBack: () -> Unit, onOpen: (Screen) -> Unit) {
    SettingsPage("Settings", onBack) {
        Column(Modifier.fillMaxWidth().tourAnchor("settings.list").clip(RoundedCornerShape(20.dp)).background(Xr.Surface)) {
            SETTINGS_SECTIONS.forEachIndexed { i, s ->
                Box(if (s.screen == Screen.SettingsTour) Modifier.tourAnchor("settings.tour") else Modifier) {
                    ChevronRow(s.title, trailing = s.inside, divider = i < SETTINGS_SECTIONS.lastIndex) { onOpen(s.screen) }
                }
            }
        }
    }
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
    SettingsPage("3D", onBack) {
        XrCard {
            Box(Modifier.tourAnchor("settings_3d.depth")) { DepthControls(app) }
            Divider()
            Box(Modifier.tourAnchor("settings_3d.npu")) { NpuControls(app) }
        }
    }
}

/** Settings › Camera. */
@Composable
internal fun CameraSettingsScreen(onBack: () -> Unit) {
    val app = XrBuddyApp.from(LocalContext.current)
    val settings by app.session.settings.collectAsStateWithLifecycle()
    val caps by app.glasses.capabilities.collectAsStateWithLifecycle()
    SettingsPage("Camera", onBack) {
        XrCard(Modifier.tourAnchor("settings_camera.smooth")) {
            // The Beast's camera lowers its frame rate to expose longer, even in a lit room (#53).
            AvailableWhen(if (caps.camera) null else "These glasses have no camera XR Buddy can show") {
                ToggleRow("Smoother camera", settings.cameraSmooth, caption = "30 frames a second in room light, not 17; the picture has a little more grain") { v ->
                    app.session.updateSettings { it.copy(cameraSmooth = v) }
                }
            }
        }
    }
}

/** Settings › Display: the glasses display, the phone's screen during a session, and the cursor. */
@Composable
internal fun DisplaySettingsScreen(onBack: () -> Unit) {
    val app = XrBuddyApp.from(LocalContext.current)
    val settings by app.session.settings.collectAsStateWithLifecycle()
    val caps by app.glasses.capabilities.collectAsStateWithLifecycle()
    SettingsPage("Display", onBack) {
        XrCard {
            AvailableWhen(if (caps.refresh120) null else "The refresh rate is set on these glasses themselves") {
                ToggleRow("120 Hz", settings.refresh120, caption = "Standard mode only; the glasses blink for a few seconds, the session resumes by itself") { v -> app.session.setRefresh120(v) }
            }
            Divider()
            // Android 17 keeps its own value whatever is set; the switch then shows that value.
            val letterboxForced by app.session.letterboxForced.collectAsStateWithLifecycle()
            AvailableWhen(if (letterboxForced != null) "Android sets this itself on this phone" else null) {
                ToggleRow("Letterbox portrait-only apps", letterboxForced ?: settings.display.ignoreOrientation, caption = "Applied on the next session start") { v ->
                    app.session.updateSettings { it.copy(display = it.display.copy(ignoreOrientation = v)) }
                }
            }
            Divider()
            Column(Modifier.tourAnchor("settings_display.density")) {
                ValueRow("Density", "${settings.display.density} dpi", mono = true)
                Segmented(
                    DENSITIES.map { it to "$it" }, selected = settings.display.density,
                    modifier = Modifier.padding(bottom = 10.dp),
                ) { d -> app.session.updateSettings { it.copy(display = it.display.copy(density = d)) } }
            }
            Divider()
            Box(Modifier.tourAnchor("settings_display.dim")) {
                ToggleRow("Dim the phone screen", settings.dimTrackpad, caption = "Saves battery; the glasses are the screen") { v -> app.session.updateSettings { it.copy(dimTrackpad = v) } }
            }
            Divider()
            ToggleRow("Draw cursor on the glasses", settings.drawCursor, caption = "Needs a session restart") { v -> app.session.updateSettings { it.copy(drawCursor = v) } }
        }
    }
}

/** Settings › HUD: the HUD's look. */
@Composable
internal fun HudSettingsScreen(onBack: () -> Unit) {
    val app = XrBuddyApp.from(LocalContext.current)
    SettingsPage("HUD", onBack) {
        XrCard(Modifier.tourAnchor("settings_hud.controls")) { HudControls(app) }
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
    SettingsPage("Session", onBack) {
        XrCard(Modifier.tourAnchor("settings_session.card")) {
            ToggleRow("Start when the glasses connect", settings.autoStart) { v -> app.session.updateSettings { it.copy(autoStart = v) } }
            Divider()
            ToggleRow("Open the trackpad on start", settings.openTrackpadOnStart) { v -> app.session.updateSettings { it.copy(openTrackpadOnStart = v) } }
            Divider()
            AvailableWhen(if (caps.dof) null else "Needs glasses XR Buddy can control (VITURE)") {
                ToggleRow("Native 3DoF on start", settings.applyGlassesMode, caption = "Native mode, 1920 × 1200, Anchor, recentered") { v -> app.session.updateSettings { it.copy(applyGlassesMode = v) } }
            }
            Divider()
            val launchLabel = remember(settings.launchOnConnect) {
                settings.launchOnConnect?.let { flat ->
                    ComponentName.unflattenFromString(flat)?.let { c -> runCatching { context.packageManager.getActivityInfo(c, 0).loadLabel(context.packageManager).toString() }.getOrNull() }
                }
            }
            ValueRow("Open on connect", launchLabel ?: "Nothing", onClick = { pickApp = true })
        }
    }

    if (pickApp) {
        val apps by produceState<List<AppEntry>>(emptyList()) { value = withContext(Dispatchers.IO) { AppCatalog.load(context) } }
        AlertDialog(
            onDismissRequest = { pickApp = false },
            title = { Text("Open on connect") },
            text = {
                LazyColumn(Modifier.height(400.dp)) {
                    item {
                        Text("Nothing", Modifier.fillMaxWidth().padding(vertical = 12.dp).clickable {
                            app.session.updateSettings { it.copy(launchOnConnect = null) }; pickApp = false
                        })
                    }
                    items(apps) { a ->
                        Text(a.label, Modifier.fillMaxWidth().padding(vertical = 12.dp).clickable {
                            app.session.updateSettings { it.copy(launchOnConnect = a.component.flattenToString()) }; pickApp = false
                        })
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pickApp = false }) { Text("Close") } },
        )
    }
}

/** Settings › Sound. */
@Composable
internal fun SoundSettingsScreen(onBack: () -> Unit) {
    val app = XrBuddyApp.from(LocalContext.current)
    val settings by app.session.settings.collectAsStateWithLifecycle()
    SettingsPage("Sound", onBack) {
        XrCard(Modifier.tourAnchor("settings_sound.link")) {
            // The Beast's USB audio crackles on some phones, its DisplayPort audio doesn't.
            val displayAudio by app.session.audio.displayAudio.collectAsStateWithLifecycle()
            val glassesDisplay by app.displays.display.collectAsStateWithLifecycle()
            AvailableWhen(if (displayAudio != null || glassesDisplay == null) null else "No sound over the display link with this phone and glasses") {
                ToggleRow("Sound through the display link", settings.displayAudio, caption = "Media plays on the glasses' DisplayPort audio during a session, not their USB audio") { v ->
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
    SettingsPage("Trackpad", onBack) {
        XrCard(Modifier.tourAnchor("settings_trackpad.speeds")) {
            ValueSlider("Pointer speed", settings.pointerSpeed, 0.5f..2f, 14, { "%.1f×".format(it) }) { v -> app.session.updateSettings { it.copy(pointerSpeed = v) } }
            Spacer(Modifier.height(8.dp))
            ValueSlider("Scroll speed", settings.scrollSpeed, 0.5f..2f, 14, { "%.1f×".format(it) }) { v -> app.session.updateSettings { it.copy(scrollSpeed = v) } }
            Spacer(Modifier.height(8.dp))
            // An external mouse moves the same pointer, at a speed of its own; its wheel uses the scroll speed.
            ValueSlider("Mouse speed", settings.mouseSpeed, 0.5f..2f, 14, { "%.1f×".format(it) }) { v -> app.session.updateSettings { it.copy(mouseSpeed = v) } }
        }
    }
}

/** Settings › Advanced: link policy, SDK log level and experiments. */
@Composable
internal fun AdvancedSettingsScreen(onBack: () -> Unit) {
    val app = XrBuddyApp.from(LocalContext.current)
    val settings by app.session.settings.collectAsStateWithLifecycle()
    SettingsPage("Advanced", onBack) {
        XrCard(Modifier.tourAnchor("advanced.card")) {
            // The USB link and SDK log are VITURE's.
            val vitureOnly = if (app.viture != null) null else "VITURE glasses only"
            AvailableWhen(vitureOnly) { Column {
            ValueRow(
                "Glasses USB link",
                when (settings.linkPolicy) {
                    SessionManager.LinkPolicy.OnDemand -> "On demand"
                    SessionManager.LinkPolicy.DuringSession -> "Held in session"
                    SessionManager.LinkPolicy.Always -> "Always held"
                },
            )
            Segmented(
                SessionManager.LinkPolicy.entries.map { it.ordinal to when (it) { SessionManager.LinkPolicy.OnDemand -> "On demand"; SessionManager.LinkPolicy.DuringSession -> "In session"; SessionManager.LinkPolicy.Always -> "Always" } },
                selected = settings.linkPolicy.ordinal,
            ) { i -> app.session.updateSettings { it.copy(linkPolicy = SessionManager.LinkPolicy.entries[i]) } }
            Text(
                "Button changes and the wear sensor only reach the app while the link is held.",
                color = Xr.TextDim, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp, bottom = 10.dp),
            )
            Divider()
            ValueRow("Glasses SDK log", listOf("Off", "Errors", "Info", "Debug").getOrElse(settings.sdkLogLevel) { "?" })
            Segmented(
                listOf(0 to "Off", 1 to "Errors", 2 to "Info", 3 to "Debug"),
                selected = settings.sdkLogLevel,
                modifier = Modifier.padding(bottom = 10.dp),
            ) { v -> app.session.updateSettings { it.copy(sdkLogLevel = v) } }
            } }
            Divider()
            ValueRow("Glasses picture", pictureLabel(settings.picturePath))
            // Up to Android 16 apps run on the glasses display itself; the work display there was only
            // tried through diag `workdisplay:on`, never tested as a setting.
            AvailableWhen(if (android.os.Build.VERSION.SDK_INT >= 37) null else "Android 17 and later") {
                Column {
                    Segmented(
                        PicturePath.entries.map { it.ordinal to pictureLabel(it) },
                        selected = settings.picturePath.ordinal,
                    ) { i -> app.session.setPicturePath(PicturePath.entries[i]) }
                    Text(
                        pictureCaption(settings.picturePath),
                        color = Xr.TextDim, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp, bottom = 10.dp),
                    )
                }
            }
            Divider()
            AvailableWhen(if (dev.nargarnd.xrbuddy.session.PhoneProfile.hasXiaomiRecents) null else "Xiaomi phones only") { ToggleRow("Xiaomi Recents on the glasses", settings.useXiaomiRecents, caption = "Experimental; replaces the running-apps overlay") { v -> app.session.updateSettings { it.copy(useXiaomiRecents = v) } } }
        }
    }
}

/** The label of a [PicturePath] in Settings. */
private fun pictureLabel(path: PicturePath) = when (path) {
    PicturePath.Auto -> "Auto"
    PicturePath.Composed -> "Work display"
    PicturePath.Mirror -> "Mirror"
}

/** What a [PicturePath] does, under the choice. */
private fun pictureCaption(path: PicturePath) = when (path) {
    PicturePath.Auto -> "Apps on the glasses display where the phone allows it, else on the work display shown as a mirror."
    PicturePath.Composed -> "Apps on a work display drawn onto the glasses: one frame more latency (about 9 ms at 120 Hz). Use it if the mirror shows something wrong."
    PicturePath.Mirror -> "Apps always on the work display, shown as a mirror of its windows: one frame less latency for every app. Falls back to the work display where the phone refuses."
}

/** Settings › App tour (#122): stop the tours that are left, or show all of them again. */
@Composable
internal fun TourSettingsScreen(onBack: () -> Unit) {
    val app = XrBuddyApp.from(LocalContext.current)
    val tours by app.tours.state.collectAsStateWithLifecycle()
    val steps = remember { Tours.all.flatMap { it.ids } }
    SettingsPage("App tour", onBack) {
        XrCard {
            Text(
                "The first time a screen opens, short popups point at its controls. A tap shows the next one; Skip tour stops the tour of that screen.",
                color = Xr.TextMuted, fontSize = 14.sp,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                if (tours.skipAll) "The tours are off." else "${steps.count { it in tours.seen }} of ${steps.size} popups seen.",
                color = Xr.TextDim, fontSize = 13.sp,
            )
        }
        XrCard {
            Text("Skip all remaining tours", color = Xr.Text, fontSize = 15.sp)
            Text("No tour shows again, also for controls that an update adds.", color = Xr.TextDim, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp, bottom = 10.dp))
            Pill(if (tours.skipAll) "Skipped" else "Skip all", selected = !tours.skipAll) { if (!tours.skipAll) app.tours.skipAll() }
            Divider(Modifier.padding(vertical = 14.dp))
            Text("Reset all tours", color = Xr.Text, fontSize = 15.sp)
            Text(
                "Each tour shows again from its first step, the next time its screen opens. The explanation of the unlock also shows again before the next lock.",
                color = Xr.TextDim, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp, bottom = 10.dp),
            )
            Pill("Reset all", selected = true) { app.tours.resetAll() }
        }
    }
}
