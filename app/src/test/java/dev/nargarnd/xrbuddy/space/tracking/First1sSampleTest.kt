package dev.nargarnd.xrbuddy.space.tracking

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class First1sSampleTest {
    @Test fun restartNeedsANewSampleFromTheSameTracker() = runBlocking {
        var samples = 240L
        val ready = async(start = CoroutineStart.UNDISPATCHED) {
            awaitFirst1sSample(active = { true }, sample = { samples }, after = samples)
        }
        assertFalse(ready.isCompleted)
        samples++
        assertTrue(ready.await())
    }

    @Test fun aSilentStreamTimesOut() = runBlocking {
        assertFalse(awaitFirst1sSample(active = { true }, sample = { 0L }, timeoutMs = 10L))
    }

    @Test fun aReplacementCannotSupplyTheMissingSample() = runBlocking {
        var same = true
        var samples = 0L
        val ready = async(start = CoroutineStart.UNDISPATCHED) {
            awaitFirst1sSample(active = { same }, sample = { samples })
        }
        same = false
        samples++
        assertFalse(ready.await())
    }

    @Test fun exitCancelsTheWaitInsteadOfOpeningOrTimingOut() = runBlocking {
        var returned = false
        val wait = async(start = CoroutineStart.UNDISPATCHED) {
            awaitFirst1sSample(active = { true }, sample = { 0L })
            returned = true
        }
        wait.cancelAndJoin()
        assertFalse(returned)
    }
}
