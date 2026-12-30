package dev.nargarnd.xrbuddy.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.tour.tourAnchor
import dev.nargarnd.xrbuddy.session.KeyAccessibilityService
import dev.nargarnd.xrbuddy.setup.SetupModel
import dev.nargarnd.xrbuddy.shell.ShellClient
import dev.nargarnd.xrbuddy.ui.theme.Divider
import dev.nargarnd.xrbuddy.ui.theme.Pill
import dev.nargarnd.xrbuddy.ui.theme.SectionLabel
import dev.nargarnd.xrbuddy.ui.theme.StatusDot
import dev.nargarnd.xrbuddy.ui.theme.SubScreenHeader
import dev.nargarnd.xrbuddy.ui.theme.Xr
import dev.nargarnd.xrbuddy.ui.theme.XrCard
import dev.nargarnd.xrbuddy.ui.theme.XrType
import dev.nargarnd.xrbuddy.util.text

@Composable
internal fun SetupScreen(onBack: () -> Unit, onWizard: () -> Unit) {
    val context = LocalContext.current
    val app = XrBuddyApp.from(context)
    val shellState by app.shell.state.collectAsStateWithLifecycle()
    val display by app.displays.display.collectAsStateWithLifecycle()
    val setup = rememberSetupStatus()
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val phoneLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { app.session.calls.start() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SubScreenHeader(stringResource(R.string.common_setup), onBack)
        XrCard {
            Text(stringResource(R.string.setup_page_text), color = Xr.TextMuted, fontSize = XrType.Body)
            Spacer(Modifier.height(12.dp))
            Pill(stringResource(R.string.setup_page_run), selected = true, onClick = onWizard)
        }

        Column(Modifier.fillMaxWidth().tourAnchor("setup.items").clip(RoundedCornerShape(20.dp)).background(Xr.Surface)) {
            SetupItem(
                stringResource(R.string.setup_page_shizuku), setup.shizuku,
                // While it binds, it is neither ready nor in need of a fix.
                state = if (shellState == ShellClient.State.Binding) stringResource(R.string.setup_page_checking) else null,
                detail = when (val s = shellState) {
                    ShellClient.State.Unavailable -> stringResource(R.string.setup_page_shizuku_off)
                    ShellClient.State.NeedsPermission -> stringResource(R.string.setup_page_shizuku_permission)
                    ShellClient.State.Binding -> stringResource(R.string.setup_page_shizuku_binding)
                    is ShellClient.State.Ready -> stringResource(R.string.setup_page_shizuku_ready, s.uid)
                    is ShellClient.State.Failed -> stringResource(R.string.setup_page_shizuku_failed, s.reason)
                },
                action = stringResource(when (shellState) { ShellClient.State.NeedsPermission -> R.string.common_grant; else -> R.string.setup_page_refresh }),
            ) { if (shellState == ShellClient.State.NeedsPermission) app.shell.requestPermission() else app.shell.refresh() }
            SetupItem(stringResource(R.string.setup_item_overlay), setup.overlay, detail = stringResource(R.string.setup_page_overlay), action = stringResource(R.string.common_allow)) {
                context.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
            }
            SetupItem(stringResource(R.string.setup_item_notifications), setup.notifications, detail = stringResource(R.string.setup_page_notifications), action = stringResource(R.string.common_grant)) {
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            val keysListed = KeyAccessibilityService.isListed(context)
            val keysConnected by KeyAccessibilityService.connected.collectAsStateWithLifecycle()
            SetupItem(
                stringResource(R.string.setup_item_keys), setup.keys && keysConnected,
                detail = when {
                    setup.keys && keysConnected -> stringResource(R.string.setup_page_keys)
                    keysListed -> stringResource(R.string.setup_page_keys_stopped, SetupModel.keysWhere().text())
                    KeyAccessibilityService.wasEnabledOnce(context) -> stringResource(R.string.setup_page_keys_dropped, SetupModel.keysWhere().text())
                    else -> stringResource(R.string.setup_page_keys_off, SetupModel.keysWhere().text())
                },
                action = stringResource(R.string.common_open_settings),
            ) {
                SetupModel.manualIntent(context, SetupModel.Item.Keys)?.let { context.startActivity(it) }
            }
            SetupItem(stringResource(R.string.setup_page_calls), setup.phone, detail = stringResource(R.string.setup_page_calls_text), action = stringResource(R.string.common_grant), divider = false) {
                phoneLauncher.launch(arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.ANSWER_PHONE_CALLS))
            }
        }

        XrCard {
            SectionLabel(stringResource(R.string.setup_page_display))
            Spacer(Modifier.height(8.dp))
            Text(
                display?.let { stringResource(R.string.setup_page_display_text, it.displayId, it.productName.ifEmpty { it.name }, it.width, it.height) } ?: stringResource(R.string.setup_page_no_display),
                color = Xr.TextMuted, fontSize = XrType.Body,
            )
        }

        XrCard {
            SectionLabel(stringResource(R.string.common_shizuku))
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill(stringResource(R.string.setup_page_refresh)) { app.shell.refresh() }
                Pill(stringResource(R.string.setup_open_shizuku)) {
                    val i = context.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                    if (i != null) context.startActivity(i) else app.log.log("Shizuku app not installed")
                }
            }
        }

        Text(
            stringResource(R.string.setup_page_always),
            color = Xr.TextDim, fontSize = XrType.Small, modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

@Composable
private fun SetupItem(title: String, ok: Boolean, detail: String, action: String, divider: Boolean = true, state: String? = null, onAction: () -> Unit) {
    val spoken = state ?: stringResource(if (ok) R.string.setup_page_ready else R.string.setup_needs_fix)
    Column {
        Row(
            // The state in words for TalkBack, not only the dot's colour (#175); the fix button stays its own item.
            Modifier.fillMaxWidth().heightIn(min = 64.dp)
                .semantics(mergeDescendants = true) { stateDescription = spoken }
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusDot(if (ok) Xr.Good else Xr.Bad)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = Xr.Text, fontSize = XrType.Body, fontWeight = FontWeight.SemiBold)
                Text(detail, color = Xr.TextDim, fontSize = XrType.Small)
            }
            if (!ok) { Spacer(Modifier.width(10.dp)); Pill(action, selected = true, onClick = onAction) }
        }
        if (divider) Divider(Modifier.padding(horizontal = 20.dp))
    }
}
