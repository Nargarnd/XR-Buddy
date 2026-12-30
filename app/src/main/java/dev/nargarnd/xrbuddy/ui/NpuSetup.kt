package dev.nargarnd.xrbuddy.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.media.depth.NpuRuntime
import dev.nargarnd.xrbuddy.ui.theme.AvailableWhen
import dev.nargarnd.xrbuddy.ui.theme.QuietButton
import dev.nargarnd.xrbuddy.ui.theme.ToggleRow
import dev.nargarnd.xrbuddy.ui.theme.ValueRow
import dev.nargarnd.xrbuddy.ui.theme.Xr
import dev.nargarnd.xrbuddy.ui.theme.XrType
import dev.nargarnd.xrbuddy.util.text

/**
 * Settings › 3D: the Snapdragon NPU for AI 3D. The user supplies Qualcomm's
 * runtime once: one tap downloads it, or they pick a file they already have; [NpuRuntime] does the rest.
 */
@Composable
fun NpuControls(app: XrBuddyApp) {
    val context = LocalContext.current
    val state by app.npu.state.collectAsStateWithLifecycle()
    var explain by remember { mutableStateOf(false) }
    val title = stringResource(R.string.npu_title)
    val pick = rememberLauncherForActivityResult(OpenInDownloads()) { uri -> if (uri != null) app.npu.install(uri) }

    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        when (val s = state) {
            is NpuRuntime.State.Unavailable -> AvailableWhen(s.reason.text()) {
                Column { ValueRow(title, stringResource(R.string.npu_set_up)); Caption(stringResource(R.string.npu_off)) }
            }
            NpuRuntime.State.NotSetUp -> {
                ValueRow(title, stringResource(R.string.npu_set_up), onClick = { explain = true })
                Caption(stringResource(R.string.npu_not_set_up))
            }
            is NpuRuntime.State.Failed -> {
                ValueRow(title, stringResource(R.string.npu_set_up), onClick = { explain = true })
                Caption(s.message.text(), warn = true)
                // What failed, for a bug report: the device report keeps it too.
                Caption(stringResource(R.string.npu_details, s.detail))
            }
            is NpuRuntime.State.Downloading -> {
                ValueRow(title, s.percent?.let { stringResource(R.string.npu_downloading_percent, it) } ?: stringResource(R.string.npu_downloading))
                Caption(stringResource(R.string.npu_carries_on))
            }
            NpuRuntime.State.Checking -> {
                ValueRow(title, stringResource(R.string.npu_checking))
                Caption(stringResource(R.string.npu_carries_on))
            }
            is NpuRuntime.State.Preparing -> {
                ValueRow(title, stringResource(R.string.npu_preparing))
                Caption(s.step.text())
            }
            is NpuRuntime.State.Ready -> {
                ToggleRow(title, s.enabled, caption = if (s.enabled) stringResource(R.string.npu_on, s.version) else stringResource(R.string.npu_off)) { app.npu.setEnabled(it) }
                QuietButton(stringResource(R.string.npu_remove)) { app.npu.remove() }
            }
        }
    }

    if (explain) {
        val release = NpuRuntime.LATEST
        AlertDialog(
            onDismissRequest = { explain = false },
            title = { Text(stringResource(R.string.npu_dialog)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        stringResource(R.string.npu_dialog_why),
                    )
                    Text(stringResource(R.string.npu_dialog_file, release.fileName, release.megabytes), fontWeight = FontWeight.Bold)
                    Text(
                        stringResource(R.string.npu_dialog_keeps),
                    )
                    QuietButton(stringResource(R.string.npu_dialog_terms), color = Xr.Accent) { openUrl(context, NpuRuntime.TERMS_URL) }
                }
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = { explain = false; app.npu.download() }) { Text(stringResource(R.string.npu_dialog_download, release.megabytes)) }
                    TextButton(onClick = { explain = false; pick.launch(PICK_TYPES) }) { Text(stringResource(R.string.npu_dialog_have)) }
                    TextButton(onClick = { explain = false }) { Text(stringResource(R.string.npu_dialog_later)) }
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
