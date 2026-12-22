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
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
        SubScreenHeader("Setup & permissions", onBack)
        XrCard {
            Text("New phone, or something stopped working? The guided setup walks through Shizuku and grants every permission in one tap.", color = Xr.TextMuted, fontSize = XrType.Body)
            Spacer(Modifier.height(12.dp))
            Pill("Run guided setup", selected = true, onClick = onWizard)
        }

        Column(Modifier.fillMaxWidth().tourAnchor("setup.items").clip(RoundedCornerShape(20.dp)).background(Xr.Surface)) {
            SetupItem(
                "Shizuku service", setup.shizuku,
                // While it binds, it is neither ready nor in need of a fix.
                state = if (shellState == ShellClient.State.Binding) "Checking" else null,
                detail = when (val s = shellState) {
                    ShellClient.State.Unavailable -> "Not running. Start it from the Shizuku app (Wireless debugging)."
                    ShellClient.State.NeedsPermission -> "Running; XR Buddy needs permission."
                    ShellClient.State.Binding -> "Binding…"
                    is ShellClient.State.Ready -> "Ready · uid ${s.uid}"
                    is ShellClient.State.Failed -> "Failed: ${s.reason}"
                },
                action = when (shellState) { ShellClient.State.NeedsPermission -> "Grant"; else -> "Refresh" },
            ) { if (shellState == ShellClient.State.NeedsPermission) app.shell.requestPermission() else app.shell.refresh() }
            SetupItem("Draw over other apps", setup.overlay, detail = "Cursor on the glasses, lock screen blocker.", action = "Allow") {
                context.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
            }
            SetupItem("Notifications", setup.notifications, detail = "Session notification with Lock and Stop.", action = "Grant") {
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            val keysListed = KeyAccessibilityService.isListed(context)
            val keysConnected by KeyAccessibilityService.connected.collectAsStateWithLifecycle()
            SetupItem(
                "Volume keys while locked", setup.keys && keysConnected,
                detail = when {
                    setup.keys && keysConnected -> "Accessibility service: hold Volume Down to unlock; an external mouse and keyboard work on the glasses."
                    keysListed -> "Enabled but not running (Android stops it when the app updates). XR Buddy re-enables it through Shizuku when a session starts; or toggle it off and on in Accessibility settings. ${SetupModel.keysWhere(context)}"
                    KeyAccessibilityService.wasEnabledOnce(context) -> "Dropped by Android after a force-stop (swiping the app away does that on HyperOS). XR Buddy re-adds it through Shizuku when a session starts; or enable it again here. ${SetupModel.keysWhere(context)}"
                    else -> "Accessibility service: hold Volume Down to unlock; an external mouse and keyboard work on the glasses. ${SetupModel.keysWhere(context)} Greyed out? Sideloaded apps need App info › ⋮ › Allow restricted settings first."
                },
                action = "Open settings",
            ) {
                SetupModel.manualIntent(context, SetupModel.Item.Keys)?.let { context.startActivity(it) }
            }
            SetupItem("Answer calls while locked", setup.phone, detail = "Phone permission: hold Volume Up to answer.", action = "Grant", divider = false) {
                phoneLauncher.launch(arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.ANSWER_PHONE_CALLS))
            }
        }

        XrCard {
            SectionLabel("Glasses display")
            Spacer(Modifier.height(8.dp))
            Text(
                display?.let { "Display ${it.displayId} · ${it.productName.ifEmpty { it.name }} · ${it.width} × ${it.height}" } ?: "No external display. Plug in the glasses.",
                color = Xr.TextMuted, fontSize = XrType.Body,
            )
        }

        XrCard {
            SectionLabel("Shizuku")
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("Refresh") { app.shell.refresh() }
                Pill("Open Shizuku") {
                    val i = context.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                    if (i != null) context.startActivity(i) else app.log.log("Shizuku app not installed")
                }
            }
        }

        Text(
            "When Android asks which app should open the VITURE glasses, pick XR Buddy and tick Always.",
            color = Xr.TextDim, fontSize = XrType.Small, modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

@Composable
private fun SetupItem(title: String, ok: Boolean, detail: String, action: String, divider: Boolean = true, state: String? = null, onAction: () -> Unit) {
    Column {
        Row(
            // The state in words for TalkBack, not only the dot's colour (#175); the fix button stays its own item.
            Modifier.fillMaxWidth().heightIn(min = 64.dp)
                .semantics(mergeDescendants = true) { stateDescription = state ?: if (ok) "Ready" else "Needs a fix" }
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
