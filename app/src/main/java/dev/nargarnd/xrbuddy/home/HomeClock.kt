package dev.nargarnd.xrbuddy.home

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import android.text.format.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Glasses Home's clock and date (#225): in the language of its texts, and with the phone's 12 or 24 hour setting. */
internal object HomeClock {
    /** The language of the [texts], as the country of the [phone] writes it: the order of the day and the month. */
    fun locale(texts: Locale, phone: Locale): Locale =
        if (phone.language == texts.language) phone else Locale.Builder().setLanguage(texts.language).setRegion(phone.country).build()

    /** The phone's own language and country, also when Android's setting gives XR Buddy another language. */
    fun phoneLocales(context: Context): LocaleList = context.getSystemService(LocaleManager::class.java).systemLocales

    /** Without AM and PM, as the status bar's clock. */
    fun time(context: Context, locale: Locale, at: Date): String {
        // A phone whose setting was never touched goes by its country: the phone's, not that of the app's language.
        val phone = context.createConfigurationContext(Configuration().apply { setLocales(phoneLocales(context)) })
        val skeleton = if (DateFormat.is24HourFormat(phone)) "Hm" else "hm"
        return SimpleDateFormat(noDayPeriod(DateFormat.getBestDateTimePattern(locale, skeleton)), locale).format(at)
    }

    /** The day of the week, the day and the month: it stands alone, so it starts with a capital. */
    fun date(locale: Locale, at: Date): String =
        SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, "EEEEdMMMM"), locale).format(at).replaceFirstChar { it.titlecase(locale) }

    /** [pattern] ("h:mm a") without its mark for AM and PM, and the space at it. */
    fun noDayPeriod(pattern: String): String = pattern.replace(Regex("[\\s\u00a0\u202f]*[abB]+[\\s\u00a0\u202f]*"), "")
}
