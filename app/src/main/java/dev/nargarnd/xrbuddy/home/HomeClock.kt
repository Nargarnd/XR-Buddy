package dev.nargarnd.xrbuddy.home

import android.content.Context
import android.text.format.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Glasses Home's clock and date (#225): in the language of its texts, and with the phone's 12 or 24 hour setting. */
internal object HomeClock {
    /**
     * The language of the date: the phone's own ([phone]) when it is a kind of the language of the
     * [texts], for its order of the words (British or American English); else the one of the texts.
     */
    fun locale(texts: Locale, phone: Locale): Locale = if (phone.language == texts.language) phone else texts

    /** Without AM and PM, as the status bar's clock. */
    fun time(context: Context, locale: Locale, at: Date): String {
        val skeleton = if (DateFormat.is24HourFormat(context)) "Hm" else "hm"
        return SimpleDateFormat(noDayPeriod(DateFormat.getBestDateTimePattern(locale, skeleton)), locale).format(at)
    }

    /** The day of the week, the day and the month: it stands alone, so it starts with a capital. */
    fun date(locale: Locale, at: Date): String =
        SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, "EEEEdMMMM"), locale).format(at).replaceFirstChar { it.titlecase(locale) }

    /** [pattern] ("h:mm a") without its mark for AM and PM, and the space at it. */
    fun noDayPeriod(pattern: String): String = pattern.replace(Regex("[\\s\u00a0\u202f]*[abB]+[\\s\u00a0\u202f]*"), "")
}
