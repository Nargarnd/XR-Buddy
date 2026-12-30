package dev.nargarnd.xrbuddy.session

import dev.nargarnd.xrbuddy.session.RestRules.Config
import dev.nargarnd.xrbuddy.session.RestRules.Level
import dev.nargarnd.xrbuddy.session.RestRules.Wear
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the glasses go black to spare their panels (#235). */
class RestRulesTest {
    private val s = 1_000L
    private fun RestRules.black(now: Long) = level(now) == Level.Black
    /** In a session, worn, no black: the idle rules alone. */
    private fun idle(config: Config = Config()) = rules(config, Wear.On).apply { session(true) }
    private fun rules(config: Config = Config(), wear: Wear = Wear.Off, at: Long = 0) = RestRules().apply { configure(config); wear(wear, at) }

    @Test fun blackAfterTheTimeOffTheHead() {
        val r = rules(at = 100 * s)
        assertFalse(r.black(129 * s))
        assertEquals(1 * s, r.nextIn(129 * s))
        assertTrue(r.black(130 * s))
        assertNull(r.nextIn(130 * s))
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

    // ---- idle ----------------------------------------------------------------------------------

    @Test fun idleDimsThenGoesDark() {
        val r = idle()
        assertEquals(Level.Picture, r.level(119 * s))
        assertEquals(Level.Dim, r.level(120 * s))
        assertEquals(180 * s, r.nextIn(120 * s))
        assertEquals(Level.Dark, r.level(300 * s))
        assertNull(r.nextIn(300 * s))
    }

    @Test fun aMovingPictureNeverDims() {
        val r = idle()
        for (t in 0..3600 step 5) { r.moved(t * s); assertEquals(Level.Picture, r.level(t * s)) }
        assertEquals(Level.Dim, r.level(3720 * s))
    }

    @Test fun inputOnADimmedPictureGoesOnAndUndimsIt() {
        val r = idle()
        assertFalse(r.input(150 * s))
        assertEquals(Level.Picture, r.level(150 * s))
    }

    @Test fun inputOnTheDarkScreenOnlyWakes() {
        val r = idle()
        assertTrue(r.input(400 * s))
        assertEquals(Level.Picture, r.level(400 * s))
        assertFalse(r.input(401 * s))
    }

    @Test fun withoutASessionOnlyNotWornApplies() {
        val r = rules(wear = Wear.On)
        assertEquals(Level.Picture, r.level(9_000 * s))
        r.wear(Wear.Off, 9_000 * s)
        assertEquals(Level.Black, r.level(9_030 * s))
    }

    @Test fun notWornIsBlackAlsoWhenIdle() {
        val r = rules().apply { session(true) }
        assertEquals(Level.Black, r.level(400 * s))
    }

    @Test fun puttingThemOnIsAUser() {
        val r = rules().apply { session(true) }
        r.wear(Wear.On, 1_000 * s)
        assertEquals(Level.Picture, r.level(1_000 * s))
        assertEquals(Level.Dim, r.level(1_120 * s))
    }

    @Test fun neverAndOffApplyToIdleToo() {
        assertEquals(Level.Picture, idle(Config(dimAfterMs = null, darkAfterMs = null)).level(9_000 * s))
        assertEquals(Level.Dark, idle(Config(dimAfterMs = null)).level(300 * s))
        assertEquals(Level.Dim, idle(Config(darkAfterMs = null)).level(9_000 * s))
        assertEquals(Level.Picture, idle(Config(enabled = false)).level(9_000 * s))
    }

    @Test fun aPauseHoldsTheIdleRulesToo() {
        val r = idle()
        r.pause(600 * s, 0)
        assertEquals(Level.Picture, r.level(599 * s))
        assertEquals(Level.Dark, r.level(600 * s))
    }

    @Test fun thePictureIsLookedAtOnlyWhenItMatters() {
        assertFalse(idle().watchesPicture(19 * s))
        assertTrue(idle().watchesPicture(20 * s))
        assertFalse(idle(Config(dimAfterMs = null, darkAfterMs = null)).watchesPicture(60 * s))
        assertFalse(rules(wear = Wear.On).watchesPicture(60 * s))
    }

    @Test fun dimStaysBeforeDark() {
        assertEquals(600, RestRules.darkFor(dim = 300, dark = 300))
        assertEquals(1800, RestRules.darkFor(dim = 600, dark = 120))
        assertEquals(0, RestRules.darkFor(dim = 600, dark = 0))
        assertEquals(300, RestRules.darkFor(dim = 0, dark = 300))
        assertEquals(60, RestRules.dimFor(dark = 120, dim = 600))
        assertEquals(120, RestRules.dimFor(dark = 300, dim = 120))
        assertEquals(0, RestRules.dimFor(dark = 120, dim = 0))
        for (d in RestRules.DIM_AFTER_S) for (k in RestRules.DARK_AFTER_S) {
            assertTrue(RestRules.darkFor(d, k) in RestRules.DARK_AFTER_S)
            assertTrue(RestRules.dimFor(k, d) in RestRules.DIM_AFTER_S)
        }
    }
}

class PixelShiftTest {
    @Test fun itStartsInTheMiddleAndMovesOnePixelAStep() {
        for (vertical in listOf(false, true)) {
            assertEquals(0 to 0, PixelShift.at(0, vertical))
            val seen = (0L until 400).map { PixelShift.at(it, vertical) }
            seen.zipWithNext { a, b -> assertEquals(1, kotlin.math.abs(a.first - b.first) + kotlin.math.abs(a.second - b.second)) }
            assertTrue(seen.all { kotlin.math.abs(it.first) <= PixelShift.REACH && kotlin.math.abs(it.second) <= PixelShift.REACH })
            assertEquals(if (vertical) 9 else 81, seen.toSet().size)
            if (vertical) assertTrue(seen.all { it.first == 0 })
        }
    }
}

class PictureChangeTest {
    private val n = PictureChange.W * PictureChange.H
    private fun gray(v: Int) = (0xFF shl 24) or (v shl 16) or (v shl 8) or v

    @Test fun aCursorOrAClockIsNoMovementAFilmIs() {
        val still = IntArray(n) { gray(40) }
        assertFalse(PictureChange.moved(still, still.clone()))
        assertFalse(PictureChange.moved(still, still.clone().also { a -> repeat(30) { a[it] = gray(220) } }))
        assertTrue(PictureChange.moved(still, still.clone().also { a -> repeat(n / 10) { a[it] = gray(90) } }))
    }

    @Test fun noiseIsNoMovement() = assertFalse(PictureChange.moved(IntArray(n) { gray(40) }, IntArray(n) { gray(46) }))
}
