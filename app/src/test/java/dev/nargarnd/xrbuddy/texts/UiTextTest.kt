package dev.nargarnd.xrbuddy.texts

import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.session.RestartGuard
import dev.nargarnd.xrbuddy.text.Texts
import dev.nargarnd.xrbuddy.text.UiText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test

/** One message, in the user's language on the screen and in English in the log (#221). */
class UiTextTest {
    @Before fun english() = EnglishTexts.install()

    /** Another language: each text between « and », its arguments after it. */
    private object Other : Texts {
        override val locale: java.util.Locale = java.util.Locale.ENGLISH
        override fun string(id: Int, args: Array<Any>) = "«$id»" + args.joinToString("")
        override fun plural(id: Int, count: Int, args: Array<Any>) = "«$id:$count»" + args.joinToString("")
    }

    private val why = RestartGuard.reason(mapOf(RestartGuard.Cause.Replugged to 5))

    @Test fun aLogLineHasItInEnglish() {
        assertEquals(
            "stopped: The session restarted 5 times in 60 s (the glasses display was re-plugged), so XR Buddy stopped it. " +
                "To try again, unplug the glasses for 5 s, or tap Start session.",
            "stopped: $why",
        )
    }

    @Test fun theScreenHasItInTheUsersLanguageWithItsParts() {
        assertEquals("«${R.string.loop_reason}»560«${R.string.loop_cause_replugged}»«${R.string.loop_try_again}»", why.text(Other))
        assertEquals("«7:2»2", UiText.plural(7, 2, 2).text(Other))
    }

    @Test fun plainWordsAreTheSameEverywhere() {
        assertEquals("Beast 100%", UiText.plain("Beast 100%").text(Other))
        assertEquals("Beast 100%", UiText.plain("Beast 100%").toString())
    }

    @Test fun messagesAreEqualByResourceAndArguments() {
        assertEquals(why, RestartGuard.reason(mapOf(RestartGuard.Cause.Replugged to 5)))
        assertNotEquals(why, RestartGuard.reason(mapOf(RestartGuard.Cause.Replugged to 6)))
        assertNotEquals(why, RestartGuard.reason(mapOf(RestartGuard.Cause.Shell to 5)))
    }
}
