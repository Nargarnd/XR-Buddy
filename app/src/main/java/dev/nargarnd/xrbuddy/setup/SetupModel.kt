package dev.nargarnd.xrbuddy.setup

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.session.KeyAccessibilityService
import dev.nargarnd.xrbuddy.session.PhoneProfile
import dev.nargarnd.xrbuddy.shell.IShellService
import dev.nargarnd.xrbuddy.shell.ShellClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * What the first-run setup checks, and how it fixes it. Everything after Shizuku can be granted
 * through the shell in one go ([grantAll]); each item also has a manual way through Android's own
 * screens ([manualIntent]) for when the shell route fails.
 */
object SetupModel {

    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    const val SHIZUKU_PLAY = "https://play.google.com/store/apps/details?id=$SHIZUKU_PACKAGE"
    const val SHIZUKU_GITHUB = "https://github.com/RikkaApps/Shizuku/releases"

    /** Xiaomi's own app op for "Autostart" (MIUI / HyperOS); not in AOSP. */
    private const val MIUI_OP_AUTO_START = 10008

    private const val PREFS = "setup"
    private const val KEY_DONE = "wizardDone"
    private const val KEY_AUTOSTART = "autostartOk"

    /** Debug builds: pretend Shizuku is not installed, to walk through the install step (diag `setup:sim:noshizuku`). */
    @Volatile var simulateNoShizuku = false

    /** Bumped to open the wizard over whatever the phone UI shows (Setup screen button, diag `setup:show`). */
    val showRequests = kotlinx.coroutines.flow.MutableStateFlow(0)

    fun wizardDone(context: Context) = prefs(context).getBoolean(KEY_DONE, false)
    fun setWizardDone(context: Context, done: Boolean) = prefs(context).edit().putBoolean(KEY_DONE, done).apply()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---- checks -----------------------------------------------------------------------------------

    enum class Item(val title: String, val why: String, val optional: Boolean = false) {
        Overlay("Draw over other apps", "The cursor on the glasses and the lock-screen blocker."),
        Notifications("Notifications", "The session notification with Lock, Recenter and Stop."),
        Phone("Phone calls", "Answer or reject calls from the glasses while the phone is locked.", optional = true),
        Keys("Volume keys while locked", "Hold Volume Down to unlock, hold Volume Up to answer a call. An external mouse and keyboard work on the glasses.", optional = true),
        Battery("No battery restrictions", "Keeps the session alive while the phone screen is off."),
        Autostart("Autostart", "HyperOS, MIUI and MagicOS stop apps that aren't allowed to start by themselves."),
    }

    /** Set by the app at start: whether this device can make phone calls (Wi-Fi tablets can't). */
    @Volatile var hasTelephony = true

    /** Items that apply on this device: Autostart on Xiaomi and Honor only, phone calls need a phone. */
    val items: List<Item> get() = Item.entries.filter {
        (it != Item.Autostart || PhoneProfile.hasAutostartGate) && (it != Item.Phone || hasTelephony)
    }

    fun shizukuInstalled(context: Context): Boolean = !simulateNoShizuku && runCatching {
        context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0); true
    }.getOrDefault(false)

    fun developerOptionsOn(context: Context) =
        Settings.Global.getInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1

    fun wirelessDebuggingOn(context: Context) =
        Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) == 1

    fun isOk(context: Context, item: Item): Boolean = when (item) {
        Item.Overlay -> Settings.canDrawOverlays(context)
        Item.Notifications -> granted(context, Manifest.permission.POST_NOTIFICATIONS)
        Item.Phone -> granted(context, Manifest.permission.READ_PHONE_STATE) && granted(context, Manifest.permission.ANSWER_PHONE_CALLS)
        Item.Keys -> KeyAccessibilityService.isEnabled(context)
        Item.Battery -> context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
        Item.Autostart -> prefs(context).getBoolean(KEY_AUTOSTART, false)
    }

    /** The user said they turned Autostart on (Xiaomi's Security app, MagicOS "App launch"); Android can't tell us. */
    fun confirmAutostart(context: Context) = prefs(context).edit().putBoolean(KEY_AUTOSTART, true).apply()

    /** Shizuku ready and the two permissions nothing works without. */
    fun essentialsOk(context: Context, shell: ShellClient.State) =
        shell is ShellClient.State.Ready && isOk(context, Item.Overlay)

    private fun granted(context: Context, p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    // ---- one-tap grant through Shizuku ------------------------------------------------------------

    /**
     * Grants every missing item through the shell and returns which ones are still missing. The
     * shell uid may grant runtime permissions, set app ops and secure settings, and edit the
     * battery whitelist; anything a phone refuses is left for the manual step.
     */
    suspend fun grantAll(app: XrBuddyApp, service: IShellService): Set<Item> {
        val pkg = app.packageName
        fun cmds(item: Item): List<String> = when (item) {
            Item.Overlay -> listOf("appops set $pkg SYSTEM_ALERT_WINDOW allow")
            Item.Notifications -> listOf("pm grant $pkg ${Manifest.permission.POST_NOTIFICATIONS}")
            Item.Phone -> listOf(
                "pm grant $pkg ${Manifest.permission.READ_PHONE_STATE}",
                "pm grant $pkg ${Manifest.permission.ANSWER_PHONE_CALLS}",
            )
            // Sideloaded apps may not have accessibility turned on until "restricted settings" are allowed.
            Item.Keys -> listOf("appops set $pkg ACCESS_RESTRICTED_SETTINGS allow") + KeyAccessibilityService.repairCommands(app)
            Item.Battery -> listOf(
                "cmd deviceidle whitelist +$pkg",
                "appops set $pkg RUN_ANY_IN_BACKGROUND allow",
            )
            // MagicOS keeps "App launch" in its own database, out of the shell's reach: the user confirms it.
            Item.Autostart -> if (PhoneProfile.family == PhoneProfile.Family.Xiaomi) listOf("appops set $pkg $MIUI_OP_AUTO_START allow") else emptyList()
        }
        val todo = items.filter { !isOk(app, it) }
        withContext(Dispatchers.IO) {
            for (item in todo) {
                for (c in cmds(item)) {
                    val out = runCatching { service.exec(c) }.getOrElse { "failed: $it" }
                    app.log.log("Setup: $c -> ${out.trim().ifEmpty { "ok" }}")
                }
                if (item == Item.Autostart && PhoneProfile.family == PhoneProfile.Family.Xiaomi) {
                    val now = runCatching { service.exec("appops get $pkg $MIUI_OP_AUTO_START") }.getOrDefault("")
                    if ("allow" in now.lowercase()) confirmAutostart(app)
                }
            }
        }
        delay(1_200) // the accessibility service and app ops settle
        if (Item.Keys in todo && KeyAccessibilityService.isEnabled(app)) KeyAccessibilityService.markEnabledOnce(app)
        if (Item.Phone in todo && isOk(app, Item.Phone)) app.session.calls.start()
        return items.filter { !isOk(app, it) }.toSet()
    }

    // ---- manual routes ----------------------------------------------------------------------------

    fun manualIntent(context: Context, item: Item): Intent? {
        val pkgUri = Uri.parse("package:${context.packageName}")
        return when (item) {
            Item.Overlay -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri)
            // The top of Accessibility settings: no route opens our service's own page. The extras
            // `:settings:fragment_args_key` / `:settings:show_fragment_args` are ignored by HyperOS 4
            // and One UI 7, and ACCESSIBILITY_DETAILS_SETTINGS needs a system permission (#6).
            // [keysWhere] tells the user the rest of the way.
            Item.Keys -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            @Suppress("BatteryLife")
            Item.Battery -> Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri)
            Item.Autostart -> when (PhoneProfile.family) {
                // MagicOS "App launch" list (Phone Manager), exported (checked on a Magic V3, Android 17); [open] falls back to app info.
                PhoneProfile.Family.Honor -> Intent().setComponent(ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"))
                else -> Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"))
            }
            Item.Notifications, Item.Phone -> null // runtime permissions: asked with the system dialog
        }
    }

    /**
     * Where the key service is, from the Accessibility page that [manualIntent] opens. Settings list
     * it under the service's own label ("XR Buddy keys and mouse"), not the app's name.
     */
    fun keysWhere(context: Context): String =
        "In Accessibility, open ${PhoneProfile.accessibilityAppsSection} › ${context.getString(dev.nargarnd.xrbuddy.R.string.key_service_label)}."

    /**
     * What to set on the screen the Autostart step opens, where the shell can't set it, or null.
     * MagicOS: "App launch" left on automatic freezes the app about 2 s after it leaves the screen
     * ([PhoneProfile.hasAutostartGate]).
     */
    val autostartWhat: String? get() = when (PhoneProfile.family) {
        PhoneProfile.Family.Honor -> "In App launch, set XR Buddy to Manage manually, with all three switches on: Auto-launch, Secondary launch and Run in background."
        else -> null
    }

    fun appInfoIntent(context: Context) =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))

    /** Opens [intent], falling back to the app's info page if this phone has no such screen. */
    fun open(context: Context, intent: Intent) {
        val i = intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(i) }.onFailure { runCatching { context.startActivity(appInfoIntent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
    }

    fun openUrl(context: Context, url: String) = open(context, Intent(Intent.ACTION_VIEW, Uri.parse(url)))

    fun openShizuku(context: Context) {
        context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)?.let { open(context, it) }
    }
}
