package dev.nargarnd.xrbuddy.media.depth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class SameInputsTest {
    private fun input(vararg v: Float) = v

    @Test fun anEqualInputGivesItsOutput() {
        val cache = SameInputs(2)
        val out = floatArrayOf(9f)
        cache.remember(input(1f, 2f), out)
        assertSame(out, cache.find(input(1f, 2f)))
    }

    @Test fun anyDifferenceIsAnotherInput() {
        val cache = SameInputs(2)
        cache.remember(input(1f, 2f), floatArrayOf(9f))
        assertNull(cache.find(input(1f, 2.0001f)))
        assertNull(cache.find(input(2f, 1f)))
        // Bit for bit: -0 is not 0 (the model may well treat them alike; the cache does not guess).
        val zero = SameInputs(1).apply { remember(input(0f), floatArrayOf(1f)) }
        assertNull(zero.find(input(-0f)))
    }

    @Test fun twoStatesOfABlinkingCaretBothHit() {
        val cache = SameInputs(2)
        val on = floatArrayOf(1f); val off = floatArrayOf(2f)
        cache.remember(input(1f, 1f), on)
        cache.remember(input(1f, 0f), off)
        assertSame(on, cache.find(input(1f, 1f)))
        assertSame(off, cache.find(input(1f, 0f)))
    }

    @Test fun theOldestIsForgottenAndItsArrayFilledNext() {
        val cache = SameInputs(2)
        val first = input(1f)
        assertNotSame(first, cache.remember(first, floatArrayOf(1f)))
        cache.remember(input(2f), floatArrayOf(2f))
        val next = cache.remember(input(3f), floatArrayOf(3f))
        // The first input's array comes back to be filled with the next input, and is not found any more.
        assertSame(first, next)
        next[0] = 7f
        assertNull(cache.find(input(1f)))
        assertNull(cache.find(input(7f)))
        assertEquals(2, cache.count)
    }

    @Test fun clearForgetsAll() {
        val cache = SameInputs(2)
        cache.remember(input(1f), floatArrayOf(1f))
        cache.clear()
        assertNull(cache.find(input(1f)))
        assertEquals(0, cache.count)
    }
}
