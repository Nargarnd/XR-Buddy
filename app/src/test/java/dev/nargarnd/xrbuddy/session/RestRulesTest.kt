package dev.nargarnd.xrbuddy.session

import dev.nargarnd.xrbuddy.session.RestRules.Config
import dev.nargarnd.xrbuddy.session.RestRules.Wear
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the glasses go black to spare their panels (#235). */
class RestRulesTest {
    private val s = 1_000L
    private fun rules(config: Config = Config(), wear: Wear = Wear.Off, at: Long = 0) = RestRules().apply { configure(config); wear(wear, at) }

    @Test fun blackAfterTheTimeOffTheHead() {
        val r = rules(at = 100 * s)
        assertFalse(r.black(129 * s))
        assertEquals(1 * s, r.blackIn(129 * s))
        assertTrue(r.black(130 * s))
        assertNull(r.blackIn(130 * s))
    }

    @Test fun theSameReportAgainDoesNotStartTheTimeAgain() {
        val r = rules()
        r.wear(Wear.Off, 20 * s)
        assertTrue(r.black(30 * s))
    }

    @Test fun puttingThemOnBringsThePictureBackAtOnce() {
        val r = rules()
        r.wear(Wear.On, 40 * s)
        assertFalse(r.black(40 * s))
        assertFalse(r.black(1_000 * s))
    }

    @Test fun anUnknownValueNeverGoesBlack() {
        assertFalse(rules(wear = Wear.Unknown).black(1_000 * s))
        // The link closed while black: the last value may be old.
        val r = rules()
        r.wear(Wear.Unknown, 60 * s)
        assertFalse(r.black(60 * s))
    }

    @Test fun inputWakesAndIsKeptFromTheApps() {
        val r = rules()
        assertTrue(r.input(60 * s)) // it found the picture black
        assertFalse(r.black(60 * s))
        assertTrue(r.input(60 * s + 200)) // the rest of the same gesture
        assertFalse(r.input(60 * s + RestRules.SWALLOW_MS))
        // A sensor that says "off" on a worn head: black again only after the time with no input.
        assertFalse(r.black(89 * s))
        assertTrue(r.black(91 * s))
    }

    @Test fun aTouchThatWakesIsOneGestureHoweverLong() {
        val r = rules()
        r.touch(down = true, now = 60 * s)
        assertFalse(r.black(60 * s))
        assertTrue(r.input(63 * s)) // still the same finger
        r.touch(down = false, now = 64 * s)
        assertTrue(r.input(64 * s + 300)) // its tap, told a moment later
        assertFalse(r.input(65 * s))
        r.touch(down = true, now = 66 * s)
        assertFalse(r.input(66 * s))
    }

    @Test fun aTouchWithNoEndStopsHoldingInputBack() {
        val r = rules()
        r.touch(down = true, now = 60 * s)
        assertFalse(r.input(60 * s + RestRules.LONGEST_TOUCH_MS))
    }

    @Test fun nothingIsSwallowedWhileTheBlackWindowIsNotUp() {
        val r = rules()
        assertFalse(r.input(60 * s, shown = false))
        r.touch(down = true, now = 200 * s, shown = false)
        assertFalse(r.input(200 * s, shown = false))
    }

    @Test fun inputWithThePictureOnGoesToTheApps() {
        assertFalse(rules().input(10 * s))
        assertFalse(rules(wear = Wear.On).input(60 * s))
    }

    @Test fun offInSettingsOrNeverStaysOn() {
        assertFalse(rules(Config(enabled = false)).black(1_000 * s))
        assertFalse(rules(Config(offAfterMs = null)).black(1_000 * s))
        assertFalse(rules(Config(enabled = false)).input(1_000 * s))
    }

    @Test fun aChangedSettingAppliesAtOnce() {
        val r = rules()
        assertTrue(r.black(60 * s))
        r.configure(Config(offAfterMs = 300 * s))
        assertFalse(r.black(60 * s))
        r.configure(Config(offAfterMs = 10 * s))
        assertTrue(r.black(60 * s))
    }

    @Test fun aPauseEndsByItself() {
        val r = rules()
        r.pause(600 * s, 0)
        assertFalse(r.black(599 * s))
        assertTrue(r.black(600 * s))
    }

    @Test fun aNewSessionHasItsFullTime() {
        val r = rules()
        r.startOver(100 * s)
        assertFalse(r.black(129 * s))
        assertTrue(r.black(130 * s))
    }
}
