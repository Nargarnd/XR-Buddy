package dev.nargarnd.xrbuddy.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.tour.tourAnchor
import dev.nargarnd.xrbuddy.glasses.Viture
import dev.nargarnd.xrbuddy.session.UsbInventory
import dev.nargarnd.xrbuddy.shell.IShellService
import dev.nargarnd.xrbuddy.ui.theme.Pill
import dev.nargarnd.xrbuddy.ui.theme.QuietButton
import dev.nargarnd.xrbuddy.ui.theme.SectionLabel
import dev.nargarnd.xrbuddy.ui.theme.SubScreenHeader
import dev.nargarnd.xrbuddy.ui.theme.ValueRow
import dev.nargarnd.xrbuddy.ui.theme.Xr
import dev.nargarnd.xrbuddy.ui.theme.XrCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import dev.nargarnd.xrbuddy.ui.theme.XrType

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DiagnosticsScreen(onBack: () -> Unit, onOpen: (Screen) -> Unit) {
    val context = LocalContext.current
    val app = XrBuddyApp.from(context)
    val scope = rememberCoroutineScope()
    val display by app.displays.display.collectAsStateWithLifecycle()
    val logLines by app.log.lines.collectAsStateWithLifecycle()
    var command by remember { mutableStateOf("dumpsys display | grep -E 'Display Id|Display State'") }

    fun shellDo(label: String, block: suspend (IShellService) -> String) {
        scope.launch {
            val s = app.shell.service
            if (s == null) { app.log.log("$label: shell service not bound"); return@launch }
            val out = withContext(Dispatchers.IO) { runCatching { block(s) }.getOrElse { "failed: $it" } }
            app.log.log("$label: $out")
        }
    }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { SubScreenHeader("Diagnostics & logs", onBack) }
        item {
            // Which phone-maker profile the app runs with (session/PhoneProfile).
            XrCard {
                SectionLabel("This phone")
                Spacer(Modifier.height(6.dp))
                Text(dev.nargarnd.xrbuddy.session.PhoneProfile.describe(), color = Xr.TextMuted, fontSize = XrType.Small)
                Spacer(Modifier.height(10.dp))
                // For adding support for hardware nobody here has: phone, displays, USB, glasses layer, depth speed.
                Pill("Copy device report", modifier = Modifier.tourAnchor("diagnostics.report")) {
                    val report = dev.nargarnd.xrbuddy.session.DeviceReport.build(app)
                    val clip = context.getSystemService(android.content.ClipboardManager::class.java)
                    clip.setPrimaryClip(android.content.ClipData.newPlainText("XR Buddy device report", report))
                    app.log.log(report)
                }
                // The last time an error closed the app (#194), also after its notice was dismissed.
                val crash by dev.nargarnd.xrbuddy.util.CrashRecord.last.collectAsStateWithLifecycle()
                crash?.let { r ->
                    Spacer(Modifier.height(10.dp))
                    Text("Closed last time by: ${r.headline}", color = Xr.TextMuted, fontSize = XrType.Small, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    Spacer(Modifier.height(8.dp))
                    Pill("Copy last crash") {
                        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("XR Buddy crash", r.text))
                    }
                }
            }
        }
        item {
            // For the owner of glasses nobody here has: one check from the phone, and its result in the report (#118).
            XrCard {
                SectionLabel("Head tracking")
                Spacer(Modifier.height(6.dp))
                Text("Checks how XR Buddy reads the motion sensor of your glasses: lying still, then three head moves. The result goes into the device report.", color = Xr.TextMuted, fontSize = XrType.Small)
                Spacer(Modifier.height(10.dp))
                Pill("Check head tracking", selected = true) { onOpen(Screen.HeadCheck) }
            }
        }
        item {
            XrCard {
                SectionLabel("Tools")
                Spacer(Modifier.height(10.dp))
                val d = display?.displayId ?: -1
                val w = display?.width ?: 1920
                val h = display?.height ?: 1200
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("Probe hidden APIs") { shellDo("probe") { it.probe() } }
                    if (d >= 0) {
                        Pill("Click glasses centre") { shellDo("click centre of $d") { it.injectClick(d, w / 2f, h / 2f, 0).toString() } }
                        Pill("Back on glasses") { shellDo("BACK on $d") { it.injectKey(d, KeyEvent.KEYCODE_BACK).toString() } }
                        Pill("Scroll on glasses") { shellDo("scroll on $d") { it.injectMouse(d, MotionEvent.ACTION_SCROLL, w / 2f, h / 2f, 0, -3f, 0f, 0L).toString() } }
                    }
                    Pill("Panel off 5 s") {
                        shellDo("panel off 5 s") { s -> val off = s.setInternalDisplayPower(false); delay(5_000); val on = s.setInternalDisplayPower(true); "off=$off on=$on" }
                    }
                    Pill("Backlight off 5 s") {
                        shellDo("brightness -1 for 5 s") { s -> val a = s.setInternalDisplayBrightness(-1f); delay(5_000); val b = s.setInternalDisplayBrightness(0.5f); "a=$a b=$b" }
                    }
                    Pill("Connect glasses SDK") { app.session.connectGlasses() }
                }
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(value = command, onValueChange = { command = it }, singleLine = true, modifier = Modifier.weight(1f), label = { Text("shell command") })
                    Spacer(Modifier.width(8.dp))
                    Pill("Run", selected = true) { shellDo("$ $command") { it.exec(command) } }
                }
            }
        }
        item { GlassesChecksCard(app) }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("Log", Modifier.weight(1f).padding(start = 4.dp))
                QuietButton("Copy") {
                    val clip = ClipData.newPlainText("XR Buddy log", logLines.joinToString("\n"))
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                }
                QuietButton("Clear") { app.log.clear() }
            }
        }
        items(logLines.asReversed()) { line ->
            Text(line, color = Xr.TextMuted, fontFamily = Xr.Mono, fontSize = XrType.Caption, lineHeight = 16.sp)
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

/**
 * Firmware verification tools (see docs/SDK-VERIFICATION.md). Every result goes to the log.
 * The same checks can be driven over adb through [dev.nargarnd.xrbuddy.session.DiagReceiver].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GlassesChecksCard(app: XrBuddyApp) {
    val glasses by app.glasses.state.collectAsStateWithLifecycle()
    val probed by app.session.probedModes.collectAsStateWithLifecycle()
    var modeMenu by remember { mutableStateOf(false) }
    XrCard {
        SectionLabel("Glasses SDK checks")
        Spacer(Modifier.height(6.dp))
        Text(
            "Hold the USB link (Settings › Advanced) and set the SDK log to Debug first. Accepted display modes re-plug the display; the session restarts and the mode reverts after 10 s.",
            color = Xr.TextDim, fontSize = XrType.Caption,
        )
        Spacer(Modifier.height(10.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Glasses info") { app.viture?.logInfo() }
            Pill("IMU pose 5 s") { app.viture?.imuTest(Viture.IMU_MODE_POSE) }
            Pill("IMU raw 5 s") { app.viture?.imuTest(Viture.IMU_MODE_RAW) }
            Pill("IMU in bypass") { app.viture?.imuTestInBypass() }
            Pill("Duty 42") { app.viture?.setDutyCycle(Viture.DUTY_CYCLE_M) }
            Pill("Duty 98") { app.viture?.setDutyCycle(Viture.DUTY_CYCLE_H) }
            Pill("List USB devices") { app.log.log(UsbInventory.describe(app)) }
        }
        Spacer(Modifier.height(10.dp))
        Box {
            ValueRow(
                "Try display mode",
                Viture.nativeDisplayModeName(glasses.displayMode) + if (app.viture?.probing == true) " · probing" else "",
                onClick = { modeMenu = true },
            )
            DropdownMenu(expanded = modeMenu, onDismissRequest = { modeMenu = false }) {
                Viture.NATIVE_DISPLAY_MODES.forEach { code ->
                    val mark = when (probed[code]) { true -> " ✓"; false -> " ✗"; null -> "" }
                    DropdownMenuItem(
                        text = { Text(Viture.nativeDisplayModeName(code) + mark) },
                        onClick = { modeMenu = false; app.viture?.tryDisplayMode(code) },
                    )
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Keep current") { app.viture?.keepProbedMode() }
            Pill("Back to standard") { app.glasses.applyStandardMode() }
        }
    }
}
