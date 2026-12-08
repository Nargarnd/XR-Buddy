package dev.nargarnd.xrbuddy.session

import dev.nargarnd.xrbuddy.session.LetterboxCheck.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** When "Letterbox portrait-only apps" is checked again, and when it is greyed out. */
class LetterboxCheckTest {

    private val build = "Xiaomi/pudding/pudding:17/OS4.0.3.0"

    @Test fun `encodes and decodes`() {
        val c = LetterboxCheck(build, wanted = false, Outcome.Forced)
        assertEquals(c, LetterboxCheck.decode(c.encode()))
    }

    @Test fun `bad stored values decode to nothing`() {
        assertNull(LetterboxCheck.decode(null))
        assertNull(LetterboxCheck.decode("old-boolean-true"))
        assertNull(LetterboxCheck.decode("$build|maybe|Forced"))
        assertNull(LetterboxCheck.decode("$build|true|Sometimes"))
    }

    @Test fun `known outcome only for the same build and the same value`() {
        val c = LetterboxCheck(build, wanted = true, Outcome.Default)
        assertEquals(Outcome.Default, LetterboxCheck.cached(c, build, wanted = true))
        // A system update or another value: checked again.
        assertNull(LetterboxCheck.cached(c, "$build.1", wanted = true))
        assertNull(LetterboxCheck.cached(c, build, wanted = false))
        assertNull(LetterboxCheck.cached(null, build, wanted = true))
    }

    @Test fun `greyed out with the value Android keeps`() {
        val work = LetterboxCheck(build, wanted = false, Outcome.Forced)
        assertEquals(true, LetterboxCheck.forcedValue(null, work, appsOnWorkDisplay = true, build, wanted = false))
    }

    @Test fun `a refusal stored for an older value does not grey out the new one`() {
        // The value changed while a session was starting: the check holds the old one.
        val work = LetterboxCheck(build, wanted = false, Outcome.Forced)
        assertNull(LetterboxCheck.forcedValue(null, work, appsOnWorkDisplay = true, build, wanted = true))
    }

    @Test fun `only the display apps run on counts`() {
        // The glasses display keeps the setting, the work display (3D desktop) does not.
        val physical = LetterboxCheck(build, wanted = false, Outcome.Set)
        val work = LetterboxCheck(build, wanted = false, Outcome.Forced)
        assertNull(LetterboxCheck.forcedValue(physical, work, appsOnWorkDisplay = false, build, wanted = false))
        assertEquals(true, LetterboxCheck.forcedValue(physical, work, appsOnWorkDisplay = true, build, wanted = false))
    }

    @Test fun `nothing known, nothing greyed out`() {
        assertNull(LetterboxCheck.forcedValue(null, null, appsOnWorkDisplay = true, build, wanted = false))
    }
}
