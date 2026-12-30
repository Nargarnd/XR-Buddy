package dev.nargarnd.xrbuddy.ui

import android.app.Application
import android.app.LocaleConfig
import android.app.LocaleManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.content.res.Resources
import android.net.Uri
import android.os.LocaleList
import android.provider.Settings

/**
 * The app's language (#220): the phone's, or the one the user gives XR Buddy in Android's per-app
 * language setting. The app has no picker of its own: Settings › Language opens Android's.
 */
internal object AppLanguage {
    /** The languages chosen for the app, as last read ([refresh]); empty while it follows the phone. */
    @Volatile private var chosen: LocaleList = LocaleList.getEmptyLocaleList()

    /** Reads what is chosen for the app from Android. At the app's start, and when a screen opens or the configuration changes. */
    fun refresh(context: Context) {
        chosen = context.getSystemService(LocaleManager::class.java).applicationLocales
    }

    /**
     * The resources of what is not a screen (the application, a service), in the app's language. A
     * screen always has it, but Android can give the process the phone's configuration without the
     * language chosen for the app (seen when the glasses' display goes at Stop), and the
     * notification, the tile, XR Space and the overlays were then in the phone's language (#228).
     */
    class OwnResources {
        private var made: Pair<LocaleList, Resources>? = null

        /** [given], the resources Android gives [base], while they are in the app's language; else resources of our own that are. */
        @Synchronized fun of(base: Context, given: Resources): Resources {
            val chosen = chosen
            val locales = inLanguage(chosen, given.configuration.locales) ?: return given
            made?.let { (l, r) -> if (l == locales) return r }
            // Only the languages are set: the rest follows the phone (a font size of 0 is "not set").
            val own = Configuration().apply { fontScale = 0f; setLocales(locales) }
            return base.createConfigurationContext(own).resources.also { made = locales to it }
        }

        private fun inLanguage(chosen: LocaleList, given: LocaleList): LocaleList? {
            fun LocaleList.tags() = List(size()) { get(it).toLanguageTag() }
            return languagesToSet(chosen.tags(), given.tags())?.let { LocaleList.forLanguageTags(it.joinToString(",")) }
        }
    }

    /** Whether this build has more than one language (`res/xml/locales_config.xml`): without a choice there is no row. */
    fun hasChoice(context: Context): Boolean = (LocaleConfig(context).supportedLocales?.size() ?: 0) > 1

    /** The language the user chose for XR Buddy, by its own name ("Español"); null while it follows the phone. */
    fun chosen(context: Context): String? {
        val locales = context.getSystemService(LocaleManager::class.java).applicationLocales
        if (locales.isEmpty) return null
        val l = locales[0]
        return l.getDisplayLanguage(l).replaceFirstChar { it.titlecase(l) }
    }

    /** For the log: the languages chosen for the app, those Android gives its process, those its texts are read in, and their font size. */
    fun describe(app: Application): String {
        val c = app.resources.configuration
        val chosen = app.getSystemService(LocaleManager::class.java).applicationLocales
        val given = app.baseContext.resources.configuration.locales
        return "Language: chosen ${chosen.toLanguageTags().ifEmpty { "none" }}, given ${given.toLanguageTags()}, texts in ${c.locales.toLanguageTags()}, font ${c.fontScale}"
    }

    /** Android's page with XR Buddy's language; its page about the app where the phone has none. */
    fun openSettings(context: Context) {
        val app = Uri.fromParts("package", context.packageName, null)
        val pages = listOf(Settings.ACTION_APP_LOCALE_SETTINGS, Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        pages.firstOrNull { page -> runCatching { context.startActivity(Intent(page, app)) }.isSuccess }
    }
}

/**
 * The languages (tags) to give resources that Android gave in [given], for them to be in the [chosen] one: the chosen
 * ones first, then the rest. Null when there is nothing to set: the app follows the phone, or has its language.
 */
internal fun languagesToSet(chosen: List<String>, given: List<String>): List<String>? =
    if (chosen.isEmpty() || given.firstOrNull() == chosen[0]) null else (chosen + given).distinct()
