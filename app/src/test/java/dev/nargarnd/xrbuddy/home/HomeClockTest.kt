package dev.nargarnd.xrbuddy.home

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

/** Glasses Home's clock and date (#225): the parts that need no phone. */
class HomeClockTest {
    private val spanish = Locale.forLanguageTag("es")

    @Test fun `the date is in the language of the texts, as the phone's country writes it`() {
        assertEquals(Locale.UK, HomeClock.locale(texts = Locale.ENGLISH, phone = Locale.UK))
        assertEquals(Locale.US, HomeClock.locale(texts = Locale.ENGLISH, phone = Locale.US))
        assertEquals(Locale.forLanguageTag("es-ES"), HomeClock.locale(texts = spanish, phone = Locale.forLanguageTag("es-ES")))
        // A phone in a language that the app does not have: its texts are English, and so is the date.
        assertEquals(Locale.ENGLISH, HomeClock.locale(texts = Locale.ENGLISH, phone = Locale.GERMANY))
    }

    @Test fun `a 12 hour clock has no AM or PM`() {
        assertEquals("h:mm", HomeClock.noDayPeriod("h:mm a"))
        assertEquals("h:mm", HomeClock.noDayPeriod("h:mm\u202fa"))
        assertEquals("h:mm", HomeClock.noDayPeriod("a h:mm"))
        assertEquals("H:mm", HomeClock.noDayPeriod("H:mm"))
    }
}
