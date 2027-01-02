package dev.nargarnd.xrbuddy.session

import dev.nargarnd.xrbuddy.space.windows.SpaceWindows
import org.junit.Assert.assertEquals
import org.junit.Test

/** In `testDebug`, as [DiagReceiver] is in debug builds only. */
class DiagReceiverTest {
    @Test fun `space open's argument names the app and how it comes in`() {
        val ask = SpaceWindows.Arrival.Ask
        val move = SpaceWindows.Arrival.Move
        val fresh = SpaceWindows.Arrival.Fresh
        assertEquals("com.example" to ask, DiagReceiver.openTarget("com.example"))
        assertEquals("com.example" to move, DiagReceiver.openTarget("com.example:move"))
        assertEquals("com.example/.Main" to fresh, DiagReceiver.openTarget("com.example/.Main:fresh"))
        assertEquals("com.example" to ask, DiagReceiver.openTarget("com.example:ask"))
    }
}
