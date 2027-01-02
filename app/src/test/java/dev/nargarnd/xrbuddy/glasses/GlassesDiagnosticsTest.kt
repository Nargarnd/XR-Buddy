package dev.nargarnd.xrbuddy.glasses

import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The display-mode probe and the IMU streams, on glasses that answer as the test says. */
class GlassesDiagnosticsTest {
    private val standard = Viture.NATIVE_DISPLAY_1920_1200_60
    private val probed = Viture.NATIVE_DISPLAY_ULTRAWIDE_3840_1200_60

    private val lines = mutableListOf<String>()
    private val done = mutableListOf<String>()
    private val results = mutableListOf<Pair<Int, Boolean>>()
    private var nativeMode = Viture.MODE_NATIVE
    private var displayMode = standard
    private var sendCode = Viture.SUCCESS
    /** How long the glasses take for a mode; null: they say yes, and do nothing. */
    private var applyAfterMs: Long? = 1_000L
    private var due: Pair<Long, Int>? = null
    private var now = 0L
    private var rawListener: RawImuListener? = null
    private var openCode = Viture.SUCCESS

    private val link = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(VitureLink::class.java)) { _, method, args ->
        when (method.name) {
            "getKind" -> "fake"
            "nativeGetMode" -> nativeMode
            "nativeGetDisplayMode" -> { due?.let { (at, mode) -> if (now >= at) { displayMode = mode; due = null } }; displayMode }
            "supportsImuFrequency" -> true
            "setRawListener" -> { rawListener = args!![0] as RawImuListener?; null }
            "openRawStream" -> openCode
            else -> throw UnsupportedOperationException(method.name)
        }
    } as VitureLink

    private val host = object : GlassesDiagnostics.Host {
        var later: Pair<Long, Runnable>? = null
        override val link get() = this@GlassesDiagnosticsTest.link
        override val state = GlassesState(phase = GlassesPhase.Connected)
        override var preferredDisplayMode = standard
        override val readsInfo = ""
        override fun whenConnected(action: () -> Unit) = action()
        override fun later(delayMs: Long, task: Runnable) { later = delayMs to task }
        override fun cancel(task: Runnable) { if (later?.second === task) later = null }
        override fun readState() = Unit
        override fun refreshAll() = Unit
        override fun scheduleIdleRelease() { done += "idle release" }
        override fun awaitModeSettled() = Unit
        override fun sendDisplayMode(mode: Int): Int {
            done += "send ${Viture.nativeDisplayModeName(mode)}"
            if (sendCode == Viture.SUCCESS) applyAfterMs?.let { due = now + it to mode }
            return sendCode
        }
        override fun keepDisplayMode(mode: Int) { preferredDisplayMode = mode; done += "keep" }
        override fun applyStandardMode(dof: Int) = Unit
        override fun report(what: String, code: Int) = code == Viture.SUCCESS
        override fun takeStream() { done += "take" }
        override fun streamOpened(mode: Int) { done += "opened" }
        override fun closeStream(): Int { done += "close"; diagnostics.streamClosed(); return Viture.SUCCESS }
        override fun resumeHeadTracking() { done += "resume" }
    }

    private val diagnostics: GlassesDiagnostics = GlassesDiagnostics(host, { lines += it }, { now }, { now += it }).apply {
        onProbeResult = { code, accepted -> results += code to accepted }
    }

    private fun sent(mode: Int) = "send ${Viture.nativeDisplayModeName(mode)}"

    @Test fun anAcceptedModeIsHeldAndThenReverted() {
        diagnostics.tryDisplayMode(probed, holdMs = 7_000)

        assertEquals(listOf(probed to true), results)
        assertEquals("the read-back is polled, not waited out", 1_000L, now)
        assertTrue(diagnostics.probing)
        assertEquals(7_000L, host.later!!.first)

        host.later!!.second.run()

        assertEquals(listOf(sent(probed), sent(standard), "idle release"), done)
        assertFalse(diagnostics.probing)
    }

    @Test fun aKeptModeIsNotReverted() {
        diagnostics.tryDisplayMode(probed)
        diagnostics.keepProbedMode()

        assertEquals(null, host.later)
        assertEquals(probed, host.preferredDisplayMode)
        assertEquals(listOf(sent(probed), "keep"), done)
        assertFalse(diagnostics.probing)
    }

    @Test fun keepWithNoProbeChangesNothing() {
        diagnostics.keepProbedMode()

        assertEquals(standard, host.preferredDisplayMode)
        assertEquals(emptyList<String>(), done)
    }

    @Test fun aRefusedModeEndsAtOnce() {
        sendCode = Viture.ERROR_UNKNOWN

        diagnostics.tryDisplayMode(probed)

        assertEquals(listOf(probed to false), results)
        assertEquals(0L, now)
        assertEquals(listOf(sent(probed)), done)
        assertFalse(diagnostics.probing)
    }

    @Test fun aModeThatTheGlassesIgnorePutsThePreferredOneBack() {
        // The firmware says yes, and the read-back stays on another mode for all of the 4 s.
        displayMode = Viture.NATIVE_DISPLAY_1920_1200_120
        applyAfterMs = null

        diagnostics.tryDisplayMode(probed)

        assertEquals(listOf(probed to false), results)
        assertEquals(4_000L, now)
        assertEquals(listOf(sent(probed), sent(standard)), done)
        assertEquals(null, host.later)
        assertFalse(diagnostics.probing)
    }

    @Test fun noProbeOutsideTheNativeMode() {
        nativeMode = Viture.MODE_BYPASS

        diagnostics.tryDisplayMode(probed)

        assertEquals(emptyList<String>(), done)
        assertFalse(diagnostics.probing)
    }

    @Test fun aStreamTakesTheSensorAndGivesItBack() {
        diagnostics.imuStreamStart(Viture.IMU_500HZ)
        assertEquals(listOf("take", "opened"), done)
        rawListener!!.onRaw(FloatArray(10), 1L, 0L)
        now += 2_000

        diagnostics.imuStreamStop()

        assertEquals(listOf("take", "opened", "close", "resume"), done)
        assertTrue(lines.any { "samples=1 in 2000 ms" in it })
    }

    @Test fun aStreamThatSomethingElseClosedIsNotClosedAgain() {
        diagnostics.imuStreamStart(Viture.IMU_500HZ)
        diagnostics.streamClosed() // a teardown, or the app's head tracking
        done.clear()

        diagnostics.imuStreamStop()

        assertEquals(emptyList<String>(), done)
        assertEquals("IMU stream: none open", lines.last())
    }

    @Test fun aRefusedStreamLeavesNoListener() {
        openCode = Viture.ERROR_UNKNOWN

        diagnostics.imuStreamStart(Viture.IMU_500HZ)

        assertEquals(listOf("take"), done)
        assertEquals(null, rawListener)
    }

    @Test fun anImuTestHoldsTheWorkerAndGivesTheSensorBack() {
        diagnostics.imuTest(Viture.IMU_MODE_RAW, Viture.IMU_500HZ, durationMs = 3_000)
        assertEquals(3_000L, now)
        assertEquals(listOf("take", "opened", "close", "resume"), done)

        done.clear()
        openCode = Viture.ERROR_UNKNOWN
        diagnostics.imuTest(Viture.IMU_MODE_RAW, Viture.IMU_500HZ, durationMs = 3_000)
        assertEquals("a refused stream is not waited for", 3_000L, now)
        assertEquals(listOf("take", "opened", "close", "resume"), done)
    }
}
