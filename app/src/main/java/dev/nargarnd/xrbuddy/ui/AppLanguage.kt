package dev.nargarnd.xrbuddy.ui

import android.app.LocaleConfig
import android.app.LocaleManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

/**
 * The app's language (#220): the phone's, or the one the user gives XR Buddy in Android's per-app
 * language setting. The app has no picker of its own: Settings › Language opens Android's.
 */
internal object AppLanguage {
    /** Whether this build has more than one language (`res/xml/locales_config.xml`): without a choice there is no row. */
    fun hasChoice(context: Context): Boolean = (LocaleConfig(context).supportedLocales?.size() ?: 0) > 1

    /** The language the user chose for XR Buddy, by its own name ("Español"); null while it follows the phone. */
    fun chosen(context: Context): String? {
        val locales = context.getSystemService(LocaleManager::class.java).applicationLocales
        if (locales.isEmpty) return null
        val l = locales[0]
        return l.getDisplayLanguage(l).replaceFirstChar { it.titlecase(l) }
    }

    /** Android's page with XR Buddy's language; its page about the app where the phone has none. */
    fun openSettings(context: Context) {
        val app = Uri.fromParts("package", context.packageName, null)
        val pages = listOf(Settings.ACTION_APP_LOCALE_SETTINGS, Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        pages.firstOrNull { page -> runCatching { context.startActivity(Intent(page, app)) }.isSuccess }
    }
}
