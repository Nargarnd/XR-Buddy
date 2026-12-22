package dev.nargarnd.xrbuddy.setup

import android.Manifest
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.session.PhoneProfile
import dev.nargarnd.xrbuddy.setup.SetupModel.Item
import dev.nargarnd.xrbuddy.shell.ShellClient
import dev.nargarnd.xrbuddy.ui.theme.Divider
import dev.nargarnd.xrbuddy.ui.theme.Pill
import dev.nargarnd.xrbuddy.ui.theme.PrimaryButton
import dev.nargarnd.xrbuddy.ui.theme.QuietButton
import dev.nargarnd.xrbuddy.ui.theme.SectionLabel
import dev.nargarnd.xrbuddy.ui.theme.StatusDot
import dev.nargarnd.xrbuddy.ui.theme.Xr
import dev.nargarnd.xrbuddy.ui.theme.XrCard
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import dev.nargarnd.xrbuddy.ui.theme.XrType

private enum class Step(val title: String) {
    Welcome("Welcome"), Install("Install Shizuku"), Start("Start Shizuku"), Allow("Allow XR Buddy"),
    Permissions("Permissions"), Done("Done"),
}

/**
 * First-run guided setup: Shizuku installed, running and allowed, then every permission in one tap
 * through Shizuku, with Android's own screens as the fallback. Each step re-checks itself every
 * second (settings change in other apps) and moves on by itself once its requirement is met.
 */
@Composable
fun SetupWizard(onFinish: () -> Unit) {
    val context = LocalContext.current
    val app = XrBuddyApp.from(context)
    val shell by app.shell.state.collectAsStateWithLifecycle()
    var step by rememberSaveable { mutableStateOf(Step.Welcome) }

    // Live re-check: on resume (back from Settings / Shizuku) and once a second while open.
    var tick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { app.shell.refresh(); tick++; onPauseOrDispose { } }
    // retry = false: this check repeats by itself, so it leaves a service that kept dying at its start down.
    LaunchedEffect(Unit) { while (true) { delay(1_000); app.shell.refresh(retry = false); tick++ } }
    @Suppress("UNUSED_EXPRESSION") tick

    val installed = SetupModel.shizukuInstalled(context)
    val running = installed && shell != ShellClient.State.Unavailable
    val ready = installed && shell is ShellClient.State.Ready
    fun ok(s: Step) = when (s) {
        Step.Install -> installed
        Step.Start -> running
        Step.Allow -> ready
        else -> true
    }
    fun finish() { SetupModel.setWizardDone(context, true); onFinish() }
    val steps = Step.entries
    fun go(delta: Int) { step = steps[(step.ordinal + delta).coerceIn(0, steps.lastIndex)] }

    // Move on by itself when the requirement of the current step becomes true (not when coming back to it).
    var wasOk by remember(step) { mutableStateOf(ok(step)) }
    val nowOk = ok(step)
    LaunchedEffect(step, nowOk) {
        if (nowOk && !wasOk && step in setOf(Step.Install, Step.Start, Step.Allow)) { delay(STEP_DONE_MS); go(+1) }
        wasOk = nowOk
    }

    BackHandler(enabled = step != Step.Welcome) { go(-1) }

    Column(Modifier.fillMaxSize().background(Xr.Bg).padding(horizontal = 20.dp)) {
        // Progress and a way out.
        Row(Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                steps.forEach { s ->
                    Box(
                        Modifier.height(6.dp).width(if (s == step) 22.dp else 6.dp).clip(CircleShape)
                            .background(if (s.ordinal <= step.ordinal) Xr.Accent else Xr.Line),
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            if (step != Step.Done) QuietButton("Set up later") { finish() }
        }
        Text(
            "Step ${step.ordinal + 1} of ${steps.size} · ${step.title}",
            color = Xr.TextDim, fontSize = XrType.Small, modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
        )

        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            when (step) {
                Step.Welcome -> WelcomeStep()
                Step.Install -> InstallStep(installed)
                Step.Start -> StartStep(running)
                Step.Allow -> AllowStep(shell)
                Step.Permissions -> PermissionsStep(ready, tick)
                Step.Done -> DoneStep(ready, tick)
            }
            Spacer(Modifier.height(8.dp))
        }

        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (step != Step.Welcome) QuietButton("Back") { go(-1) } else Spacer(Modifier.width(1.dp))
            Spacer(Modifier.weight(1f))
            when (step) {
                Step.Done -> PrimaryButton("Finish", modifier = Modifier.width(180.dp)) { finish() }
                Step.Welcome -> PrimaryButton("Let's go", modifier = Modifier.width(180.dp)) { go(+1) }
                else -> PrimaryButton(
                    if (ok(step)) "Next" else "Waiting…", enabled = ok(step), modifier = Modifier.width(180.dp),
                ) { go(+1) }
            }
        }
    }
}

// ---- steps ------------------------------------------------------------------------------------------

@Composable
private fun Heading(title: String, body: String) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
        Text(title, color = Xr.Text, fontSize = XrType.Headline, fontWeight = FontWeight.ExtraBold, lineHeight = 32.sp)
        Text(body, color = Xr.TextMuted, fontSize = XrType.Body, lineHeight = 21.sp)
    }
}

@Composable
private fun WelcomeStep() {
    Heading(
        "Let's get your glasses ready",
        "XR Buddy runs your apps on the glasses and turns the phone into a trackpad. To do that it needs a " +
            "helper app called Shizuku and a few permissions. This takes about three minutes, once.",
    )
    XrCard {
        SectionLabel("What we'll set up")
        Spacer(Modifier.height(10.dp))
        Bullet("Shizuku", "Lets XR Buddy open apps on the glasses and send them touches. Free and open source.")
        Bullet("Permissions", "Granted in one tap once Shizuku is running.")
        Bullet("Background", "So Android doesn't stop the session while the phone screen is off.")
    }
}

@Composable
private fun Bullet(title: String, body: String) {
    Row(Modifier.padding(vertical = 6.dp)) {
        Box(Modifier.padding(top = 7.dp)) { StatusDot(Xr.Accent, size = 6.dp) }
        Spacer(Modifier.width(12.dp))
        Column {
            Text(title, color = Xr.Text, fontSize = XrType.Body, fontWeight = FontWeight.SemiBold)
            Text(body, color = Xr.TextDim, fontSize = XrType.Small, lineHeight = 18.sp)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InstallStep(installed: Boolean) {
    val context = LocalContext.current
    Heading(
        "Install Shizuku",
        "Shizuku gives apps the same rights as a computer connected over adb, without root. XR Buddy uses it to " +
            "launch apps on the glasses, move the cursor and switch the phone screen off.",
    )
    StatusCard(installed, okText = "Shizuku is installed", waitingText = "Waiting for Shizuku to be installed…")
    if (!installed) {
        XrCard {
            Text("Install it from either store, then come back here.", color = Xr.TextMuted, fontSize = XrType.Body)
            Spacer(Modifier.height(12.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("Google Play", selected = true) { SetupModel.openUrl(context, SetupModel.SHIZUKU_PLAY) }
                Pill("GitHub releases") { SetupModel.openUrl(context, SetupModel.SHIZUKU_GITHUB) }
            }
        }
    }
}

@Composable
private fun StartStep(running: Boolean) {
    val context = LocalContext.current
    val family = PhoneProfile.family
    val device = if (context.resources.configuration.smallestScreenWidthDp >= 600) "tablet" else "phone"
    val dev = SetupModel.developerOptionsOn(context)
    val wifi = SetupModel.wirelessDebuggingOn(context)
    Heading("Start Shizuku", "Shizuku starts through Wireless debugging. The phone needs to be on Wi-Fi.")
    StatusCard(running, okText = "Shizuku is running", waitingText = "Waiting for Shizuku to start…")
    XrCard(padding = 0.dp) {
        Task(
            1, "Turn on Developer options", dev || running,
            when (family) {
                PhoneProfile.Family.Xiaomi -> "Settings › About $device: tap OS version seven times."
                PhoneProfile.Family.Samsung -> "Settings › About $device › Software information: tap Build number seven times."
                else -> "Settings › About $device: tap Build number seven times."
            },
            "Open About $device",
        ) { SetupModel.open(context, Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)) }
        Divider(Modifier.padding(horizontal = 18.dp))
        Task(
            2, "Turn on Wireless debugging", wifi || running,
            when (family) {
                PhoneProfile.Family.Xiaomi -> "Settings › Additional settings › Developer options › Wireless debugging."
                PhoneProfile.Family.Samsung -> "Settings › Developer options (at the bottom) › Wireless debugging."
                PhoneProfile.Family.Honor -> "Settings › System & updates › Developer options › Wireless debugging."
                else -> "Settings › System › Developer options › Wireless debugging."
            },
            "Open Developer options",
        ) { SetupModel.open(context, Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
        Divider(Modifier.padding(horizontal = 18.dp))
        Task(
            3, "Start Shizuku", running,
            "The first time, tap Pairing in Shizuku, then in Wireless debugging tap \"Pair device with pairing code\" and " +
                "type the code into Shizuku's notification. Then tap Start.",
            "Open Shizuku",
        ) { SetupModel.openShizuku(context) }
    }
    Hint("Shizuku stops when the phone restarts. After a restart, open Shizuku and tap Start again.")
}

@Composable
private fun AllowStep(shell: ShellClient.State) {
    val context = LocalContext.current
    val app = XrBuddyApp.from(context)
    val ready = shell is ShellClient.State.Ready
    Heading("Allow XR Buddy in Shizuku", "Shizuku asks once whether XR Buddy may use it. Choose Allow all the time.")
    StatusCard(
        ready, okText = "XR Buddy can use Shizuku",
        waitingText = when (shell) {
            ShellClient.State.Binding -> "Connecting to Shizuku…"
            is ShellClient.State.Failed -> "Shizuku failed: ${shell.reason}"
            else -> "Waiting for permission…"
        },
    )
    if (!ready) PrimaryButton("Allow") { app.shell.requestPermission() }
}

@Composable
private fun PermissionsStep(ready: Boolean, tick: Int) {
    val context = LocalContext.current
    val app = XrBuddyApp.from(context)
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var tried by rememberSaveable { mutableStateOf(false) }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val phoneLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { app.session.calls.start() }
    @Suppress("UNUSED_EXPRESSION") tick
    val missing = SetupModel.items.filter { !SetupModel.isOk(context, it) }

    Heading(
        "Permissions",
        "Everything else XR Buddy needs. With Shizuku running it can grant all of it for you; whatever doesn't " +
            "work that way gets a button to the right Android screen.",
    )
    if (missing.isEmpty()) StatusCard(true, okText = "Everything is granted", waitingText = "")
    else PrimaryButton(
        when { busy -> "Granting…"; tried -> "Try again"; else -> "Grant everything" },
        enabled = ready && !busy,
    ) {
        val service = app.shell.service ?: return@PrimaryButton
        busy = true
        scope.launch {
            val left = SetupModel.grantAll(app, service)
            app.log.log("Setup: grant everything; still missing: ${left.joinToString { it.name }.ifEmpty { "nothing" }}")
            busy = false; tried = true
        }
    }
    if (busy) Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(18.dp), color = Xr.Accent, strokeWidth = 2.dp)
        Spacer(Modifier.width(10.dp))
        Text("Asking Shizuku…", color = Xr.TextDim, fontSize = XrType.Small)
    }

    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Xr.Surface)) {
        SetupModel.items.forEachIndexed { i, item ->
            val ok = SetupModel.isOk(context, item)
            ItemRow(item, ok, showManual = !ok && (tried || !ready), last = i == SetupModel.items.lastIndex) {
                when (item) {
                    Item.Notifications -> notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    Item.Phone -> phoneLauncher.launch(arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.ANSWER_PHONE_CALLS))
                    else -> SetupModel.manualIntent(context, item)?.let { SetupModel.open(context, it) }
                }
            }
            if (item == Item.Autostart && !ok && (tried || !ready)) {
                Row(Modifier.padding(start = 40.dp, bottom = 12.dp)) {
                    Pill("I've turned it on") { SetupModel.confirmAutostart(context) }
                }
            }
        }
    }

    // Sideloaded APKs: Android greys out the accessibility switch until restricted settings are allowed.
    if (tried && Item.Keys in missing) {
        XrCard {
            SectionLabel("Volume keys greyed out?")
            Spacer(Modifier.height(8.dp))
            Text(
                "Android blocks accessibility for apps installed from outside the Play Store until you allow it:\n" +
                    "1. Open App info below.\n2. Tap ⋮ in the top-right corner › Allow restricted settings.\n" +
                    "3. Come back and tap Open settings next to Volume keys.",
                color = Xr.TextMuted, fontSize = XrType.Body, lineHeight = 21.sp,
            )
            Spacer(Modifier.height(12.dp))
            Pill("Open App info", selected = true) { SetupModel.open(context, SetupModel.appInfoIntent(context)) }
        }
    }
}

@Composable
private fun DoneStep(ready: Boolean, tick: Int) {
    val context = LocalContext.current
    @Suppress("UNUSED_EXPRESSION") tick
    val missing = SetupModel.items.filter { !SetupModel.isOk(context, it) }
    val essentials = ready && SetupModel.isOk(context, Item.Overlay)
    Heading(
        if (essentials) "You're all set" else "Almost there",
        if (essentials) "Plug your glasses into the phone. The session starts by itself and Glasses Home appears on them."
        else "XR Buddy can't start a session until Shizuku is running and it may draw over other apps. You can finish " +
            "later from Setup & permissions.",
    )
    if (missing.isNotEmpty()) XrCard {
        SectionLabel("Still missing")
        Spacer(Modifier.height(8.dp))
        missing.forEach { Text("· ${it.title}" + if (it.optional) " (optional)" else "", color = Xr.TextMuted, fontSize = XrType.Body) }
        Spacer(Modifier.height(6.dp))
        Text("Setup & permissions on the main screen has all of these.", color = Xr.TextDim, fontSize = XrType.Small)
    }
    Hint("When Android asks which app should open the glasses, pick XR Buddy and tick Always.")
}

// ---- pieces -----------------------------------------------------------------------------------------

@Composable
private fun StatusCard(ok: Boolean, okText: String, waitingText: String) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(if (ok) Xr.Good.copy(alpha = 0.12f) else Xr.Surface)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (ok) StatusDot(Xr.Good, halo = true)
        else CircularProgressIndicator(Modifier.size(18.dp), color = Xr.Accent, strokeWidth = 2.dp)
        Spacer(Modifier.width(12.dp))
        Text(if (ok) okText else waitingText, color = if (ok) Xr.Good else Xr.TextMuted, fontSize = XrType.Body, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun Task(n: Int, title: String, done: Boolean, body: String, action: String, onAction: () -> Unit) {
    // The state in words for TalkBack, not the check mark and its colour (#175); the action stays its own item.
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { stateDescription = if (done) "Done" else "To do" }.padding(18.dp)) {
        Box(
            Modifier.clearAndSetSemantics {}.size(26.dp).clip(CircleShape).background(if (done) Xr.Good.copy(alpha = 0.18f) else Xr.SurfaceHi),
            contentAlignment = Alignment.Center,
        ) { Text(if (done) "✓" else "$n", color = if (done) Xr.Good else Xr.TextMuted, fontSize = XrType.Small, fontWeight = FontWeight.Bold) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, color = Xr.Text, fontSize = XrType.Body, fontWeight = FontWeight.SemiBold)
            Text(body, color = Xr.TextDim, fontSize = XrType.Small, lineHeight = 18.sp)
            if (!done) { Spacer(Modifier.height(6.dp)); Pill(action, selected = true, onClick = onAction) }
        }
    }
}

@Composable
private fun ItemRow(item: Item, ok: Boolean, showManual: Boolean, last: Boolean, onManual: () -> Unit) {
    Column {
        Row(
            // The state in words for TalkBack, not only the dot's colour (#175); the fix button stays its own item.
            Modifier.fillMaxWidth().heightIn(min = 64.dp)
                .semantics(mergeDescendants = true) { stateDescription = when { ok -> "Granted"; showManual && !item.optional -> "Needs a fix"; else -> "Not granted" } }
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The dot sits on the title line, not halfway down a two-line description.
            Box(Modifier.align(Alignment.Top).padding(top = 7.dp)) { StatusDot(if (ok) Xr.Good else if (item.optional) Xr.Warn else Xr.Bad) }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(item.title + if (item.optional) "  · optional" else "", color = Xr.Text, fontSize = XrType.Body, fontWeight = FontWeight.SemiBold)
                Text(item.why, color = Xr.TextDim, fontSize = XrType.Small, lineHeight = 18.sp)
                // Settings opens at the top of Accessibility: say the rest of the way.
                if (showManual && item == Item.Keys) Text(SetupModel.keysWhere(LocalContext.current), color = Xr.TextDim, fontSize = XrType.Small, lineHeight = 18.sp)
                // The shell can't set MagicOS "App launch": say what to set there.
                if (showManual && item == Item.Autostart) SetupModel.autostartWhat?.let { Text(it, color = Xr.TextDim, fontSize = XrType.Small, lineHeight = 18.sp) }
            }
            if (showManual) {
                Spacer(Modifier.width(10.dp))
                Pill(
                    when (item) { Item.Notifications, Item.Phone -> "Grant"; Item.Overlay -> "Allow"; else -> "Open settings" },
                    selected = true, onClick = onManual,
                )
            }
        }
        if (!last) Divider(Modifier.padding(horizontal = 18.dp))
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, color = Xr.TextDim, fontSize = XrType.Small, lineHeight = 18.sp, modifier = Modifier.padding(horizontal = 4.dp))
}

/**
 * How long a step shows its done state before the next one (#154): long enough to see that it
 * passed after coming back from a system page.
 */
private const val STEP_DONE_MS = 1_500L
