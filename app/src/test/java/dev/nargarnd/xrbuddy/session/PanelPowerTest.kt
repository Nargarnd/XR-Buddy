package dev.nargarnd.xrbuddy.session

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The panel ends in the state asked for last, also when calls are slow or fail (#248). */
class PanelPowerTest {
    private var locked = false
    private var works = true
    private val sent = mutableListOf<Boolean>()
    /** Holds the next call until completed. */
    private var hold: CompletableDeferred<Unit>? = null
    private val power = PanelPower({ !locked }) { on -> hold?.also { hold = null }?.await(); sent += on; works }

    @Test fun `an unlock right after a lock comes after it`() = runBlocking {
        val slow = CompletableDeferred<Unit>().also { hold = it }
        locked = true
        val off = launch(start = CoroutineStart.UNDISPATCHED) { power.apply(on = false) }
        locked = false
        val on = launch(start = CoroutineStart.UNDISPATCHED) { power.apply(on = true) }
        assertEquals(emptyList<Boolean>(), sent)
        slow.complete(Unit); off.join(); on.join()
        assertEquals(listOf(false, true), sent)
    }

    @Test fun `an unlock that a new lock overtook sends nothing`() = runBlocking {
        val slow = CompletableDeferred<Unit>().also { hold = it }
        locked = true
        val off = launch(start = CoroutineStart.UNDISPATCHED) { power.apply(on = false) }
        val on = launch(start = CoroutineStart.UNDISPATCHED) { assertNull(power.apply(on = true)) }
        slow.complete(Unit); off.join(); on.join()
        assertEquals(listOf(false), sent)
    }

    @Test fun `an on that failed is sent once the service is back`() = runBlocking {
        locked = true; power.apply(on = false)
        works = false; locked = false
        assertEquals(false, power.apply(on = true))
        assertEquals(false, power.serviceBack()) // back, but the call fails: still owed
        works = true
        assertEquals(true, power.serviceBack())
        assertNull(power.serviceBack())
    }

    @Test fun `a service that comes back finds nothing to do on a phone never locked, or locked now`() = runBlocking {
        assertNull(power.serviceBack())
        locked = true; power.apply(on = false)
        assertNull(power.serviceBack())
        assertEquals(listOf(false), sent)
    }
}
