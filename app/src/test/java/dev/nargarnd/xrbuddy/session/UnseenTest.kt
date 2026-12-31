package dev.nargarnd.xrbuddy.session

import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnseenTest {
    private class View : Unseen.Drawer {
        val calls = mutableListOf<String>()
        override var canDraw = true
        override fun rest() { calls += "rest" }
        override fun wake() { calls += "wake" }
    }

    private val a = View()
    private val b = View()

    @After fun tidy() { Unseen.leave(a); Unseen.leave(b); Unseen.end() }

    @Test fun `each view rests once and wakes once`() {
        Unseen.join(a); Unseen.join(a)
        Unseen.begin(); Unseen.begin()
        Unseen.end(); Unseen.end()
        assertEquals(listOf("rest", "wake"), a.calls)
    }

    @Test fun `a view that comes while the glasses are black rests, and one that left is not called`() {
        Unseen.join(a)
        Unseen.begin()
        Unseen.join(b); Unseen.leave(a)
        Unseen.end()
        assertEquals(listOf("rest"), a.calls)
        assertEquals(listOf("rest", "wake"), b.calls)
    }

    @Test fun `the picture is new when every view has drawn or left`() = runBlocking {
        Unseen.join(a); Unseen.join(b)
        Unseen.begin(); Unseen.end()
        val done = async { Unseen.awaitFresh(5_000) }
        Unseen.fresh(a)
        assertFalse(Unseen.awaitFresh(30))
        Unseen.leave(b)
        assertTrue(done.await())
    }

    @Test fun `a view without a surface wakes but is not waited for`() = runBlocking {
        Unseen.join(a); Unseen.join(b)
        b.canDraw = false
        Unseen.begin(); Unseen.end()
        Unseen.fresh(a)
        assertTrue(Unseen.awaitFresh(30))
        assertEquals(listOf("rest", "wake"), b.calls)
    }

    @Test fun `a picture drawn before the end does not count`() = runBlocking {
        Unseen.join(a)
        Unseen.begin(); Unseen.fresh(a); Unseen.end()
        assertFalse(Unseen.awaitFresh(30))
    }

    @Test fun `nothing to wait for without a view, or before the first rest`() = runBlocking {
        assertTrue(Unseen.awaitFresh(30))
        Unseen.begin(); Unseen.end()
        assertTrue(Unseen.awaitFresh(30))
    }
}
