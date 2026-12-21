package dev.nargarnd.xrbuddy.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.media.depth.NpuRuntime
import dev.nargarnd.xrbuddy.ui.theme.AvailableWhen
import dev.nargarnd.xrbuddy.ui.theme.QuietButton
import dev.nargarnd.xrbuddy.ui.theme.ToggleRow
import dev.nargarnd.xrbuddy.ui.theme.ValueRow
import dev.nargarnd.xrbuddy.ui.theme.Xr
import dev.nargarnd.xrbuddy.ui.theme.XrType

private const val TITLE = "Faster AI 3D on the NPU"

/**
 * Settings › 3D: the Snapdragon NPU for AI 3D. The user supplies Qualcomm's
 * runtime once: one tap downloads it, or they pick a file they already have; [NpuRuntime] does the rest.
 */
@Composable
fun NpuControls(app: XrBuddyApp) {
    val context = LocalContext.current
    val state by app.npu.state.collectAsStateWithLifecycle()
    var explain by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(OpenInDownloads()) { uri -> if (uri != null) app.npu.install(uri) }

    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        when (val s = state) {
            is NpuRuntime.State.Unavailable -> AvailableWhen(s.reason) {
                Column { ValueRow(TITLE, "Set up"); Caption("Off: AI 3D uses the GPU") }
            }
            NpuRuntime.State.NotSetUp -> {
                ValueRow(TITLE, "Set up", onClick = { explain = true })
                Caption("Off: AI 3D uses the GPU. Twice as fast, with less battery, once set up.")
            }
            is NpuRuntime.State.Failed -> {
                ValueRow(TITLE, "Set up", onClick = { explain = true })
                Caption(s.message, warn = true)
                // What failed, for a bug report: the device report keeps it too.
                Caption("Details: ${s.detail}")
            }
            is NpuRuntime.State.Downloading -> {
                ValueRow(TITLE, s.percent?.let { "Downloading… $it %" } ?: "Downloading…")
                Caption("This carries on if you leave this screen.")
            }
            NpuRuntime.State.Checking -> {
                ValueRow(TITLE, "Checking the file…")
                Caption("This carries on if you leave this screen.")
            }
            is NpuRuntime.State.Preparing -> {
                ValueRow(TITLE, "Preparing…")
                Caption(s.step)
            }
            is NpuRuntime.State.Ready -> {
                ToggleRow(TITLE, s.enabled, caption = if (s.enabled) "On: Qualcomm runtime ${s.version}" else "Off: AI 3D uses the GPU") { app.npu.setEnabled(it) }
                QuietButton("Remove the Qualcomm files") { app.npu.remove() }
            }
        }
    }

    if (explain) {
        val release = NpuRuntime.LATEST
        AlertDialog(
            onDismissRequest = { explain = false },
            title = { Text("Faster AI 3D needs one file from Qualcomm") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Your phone's NPU can run AI 3D about twice as fast, with less battery. The software that drives it " +
                            "belongs to Qualcomm, and its licence doesn't let XR Buddy include it in the app. You can get it " +
                            "free from Qualcomm, as one file:",
                    )
                    Text("${release.fileName} (${release.megabytes} MB), from Maven Central", fontWeight = FontWeight.Bold)
                    Text(
                        "XR Buddy keeps only the part your phone needs (about 240 MB on the phone, with AI 3D prepared for it) " +
                            "and deletes the download. By downloading it, you accept Qualcomm's terms.",
                    )
                    QuietButton("Read Qualcomm's terms", color = Xr.Accent) { openUrl(context, NpuRuntime.TERMS_URL) }
                }
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = { explain = false; app.npu.download() }) { Text("Download (${release.megabytes} MB)") }
                    TextButton(onClick = { explain = false; pick.launch(PICK_TYPES) }) { Text("I already have the file") }
                    TextButton(onClick = { explain = false }) { Text("Not now") }
                }
            },
        )
    }
}

@Composable
private fun Caption(text: String, warn: Boolean = false) {
    Text(text, Modifier.fillMaxWidth().padding(bottom = 6.dp), color = if (warn) Xr.Warn else Xr.TextDim, fontSize = XrType.Caption)
}

/** Maven Central serves the AAR as a Java archive; on the phone it may show as a plain binary or zip. */
private val PICK_TYPES = arrayOf("application/java-archive", "application/octet-stream", "application/zip")

/** The system file picker, opened in Downloads. */
private class OpenInDownloads : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(
            DocumentsContract.EXTRA_INITIAL_URI,
            Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADownload"),
        )
}

private fun openUrl(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}
