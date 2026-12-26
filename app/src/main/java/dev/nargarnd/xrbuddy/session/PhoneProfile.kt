package dev.nargarnd.xrbuddy.session

import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * What differs between phone makers, in one place. Xiaomi (HyperOS: the POCO F8 Ultra this app is
 * built on) keeps exactly what the app always did; other phones get the AOSP-like defaults, which are
 * untested there. Samsung and Pixel are named only so their quirks have a home once someone reports
 * them (DeX taking over external displays, Pixel's desktop mode).
 */
object PhoneProfile {

    enum class Family(val label: String) { Xiaomi("Xiaomi / HyperOS"), Samsung("Samsung"), Pixel("Google Pixel"), Honor("Honor / MagicOS"), Other("Android") }

    val family: Family by lazy {
        val maker = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase()
        when {
            listOf("xiaomi", "redmi", "poco").any { it in maker } -> Family.Xiaomi
            "samsung" in maker -> Family.Samsung
            "google" in maker -> Family.Pixel
            "honor" in maker -> Family.Honor
            else -> Family.Other
        }
    }

    /**
     * Makers whose OS stops apps that aren't allowed to start by themselves: Xiaomi (Autostart) and
     * Honor (MagicOS "App launch", which also freezes a background app about 2 s after it leaves the
     * screen unless it is set to "Manage manually" with all three switches on).
     */
    val hasAutostartGate get() = family == Family.Xiaomi || family == Family.Honor

    /** Xiaomi's launcher, which also hosts its Recents screen. */
    const val XIAOMI_LAUNCHER = "com.mi.android.globallauncher"

    /**
     * The section of Accessibility settings that lists accessibility services of installed apps,
     * by its name on this phone: "Downloaded apps" on HyperOS 4 and AOSP, "Installed apps" on One UI 7.
     * An app can only open the top of Accessibility settings (#6), so the user is told this one step.
     */
    val accessibilityAppsSection: String get() = if (family == Family.Samsung) "Installed apps" else "Downloaded apps"

    /**
     * The phone maker shows a DisplayPort "connection error" tip on plug-in that takes the focus
     * ([VendorTip]): Honor's "Easy Projection" dialog. Elsewhere nothing looks for it.
     */
    val hasProjectionTip get() = family == Family.Honor

    /**
     * A glasses display that goes away with the glasses still on USB is enabled again through the
     * shell (`cmd display enable-display`, [DisplayRecovery]): HyperOS re-adds it disabled after a
     * re-plug. Other phones have their own rules for external displays (Pixel's desktop mode, #193),
     * and the command must not fight them.
     */
    val reenablesDisplay get() = family == Family.Xiaomi

    /** Xiaomi's Recents screen can be opened on the glasses (an opt-in experiment). */
    val hasXiaomiRecents get() = family == Family.Xiaomi

    /**
     * An AYANEO console: its Android turns the console's screens off while a display is connected
     * ([AyaneoScreenFix], #187). [ayaneoOverride]: the diag `ayaneo:pretend`, to see the setting on another phone.
     */
    val isAyaneo get() = ayaneoOverride ?: AyaneoScreenFix.isAyaneo(Build.MANUFACTURER, Build.BRAND, Build.MODEL, Build.PRODUCT, Build.DEVICE)
    @Volatile var ayaneoOverride: Boolean? = null

    /**
     * Packages never listed as apps running on the glasses: this app (Glasses Home, players) and the
     * phone's launcher(s). On Xiaomi that is Xiaomi's launcher, as always; elsewhere every app that
     * can be the home screen.
     */
    fun notRunningApps(context: Context): Set<String> = when (family) {
        Family.Xiaomi -> setOf(context.packageName, XIAOMI_LAUNCHER)
        else -> setOf(context.packageName) + homePackages(context)
    }

    private var homeCache: Set<String>? = null

    private fun homePackages(context: Context): Set<String> = homeCache ?: runCatching {
        context.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
            .map { it.activityInfo.packageName }.toSet()
    }.getOrDefault(emptySet()).also { homeCache = it }

    /** One line for the log and Diagnostics. */
    fun describe(): String = "${family.label} · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}"
}
