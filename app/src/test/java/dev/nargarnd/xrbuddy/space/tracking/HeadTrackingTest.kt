package dev.nargarnd.xrbuddy.space.tracking

import android.content.SharedPreferences
import dev.nargarnd.xrbuddy.glasses.DisplayOnlyGlasses
import dev.nargarnd.xrbuddy.glasses.ImuSink
import dev.nargarnd.xrbuddy.glasses.XrGlasses
import dev.nargarnd.xrbuddy.text.UiText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeadTrackingTest {
    private val glasses = FakeGlasses()
    private val tracking = HeadTracking(glasses, SpaceCalibrationStore(NoPrefs)) {}
    private val anchor = UiText.plain("Anchor")

    @Test fun aStreamTheGlassesRefusedStopsTheStartCheckWithTheReason() {
        var told: UiText? = null
        tracking.onStopped = { told = it }
        assertTrue(tracking.acquire())
        assertEquals(StartCheck.Verdict.Pending, tracking.startVerdict())

        glasses.end(anchor)

        assertEquals(StartCheck.Verdict.Stopped(anchor), tracking.startVerdict())
        assertEquals(anchor, told)
        assertNull(tracking.tracker)
    }

    @Test fun theNextStartForgetsWhyTheLastOneStopped() {
        tracking.acquire()
        glasses.end(anchor)

        assertTrue(tracking.acquire())

        assertEquals(StartCheck.Verdict.Pending, tracking.startVerdict())
    }

    @Test fun aStopOnPurposeIsNoReason() {
        tracking.acquire()
        tracking.release()
        assertEquals(StartCheck.Verdict.Pending, tracking.startVerdict())

        // Also after one that stopped by itself: whoever closes the space calls stop() then.
        tracking.acquire()
        glasses.end(anchor)
        tracking.stop()
        assertEquals(StartCheck.Verdict.Pending, tracking.startVerdict())
    }

    @Test fun theEndOfAnOlderStreamDoesNotStopTheNextTracker() {
        tracking.acquire()
        val older = glasses.onStopped!!
        tracking.release()
        tracking.acquire()

        older(anchor)

        assertFalse(tracking.tracker == null)
        assertEquals(StartCheck.Verdict.Pending, tracking.startVerdict())
    }

    /** Glasses whose motion stream opens, and ends when the test says so. */
    private class FakeGlasses : XrGlasses by DisplayOnlyGlasses() {
        var onStopped: ((UiText) -> Unit)? = null

        override val hostImuUnavailable: UiText? get() = null
        override fun openImu(hz: Int, sink: ImuSink, onStopped: ((reason: UiText) -> Unit)?): Boolean {
            this.onStopped = onStopped
            return true
        }

        fun end(reason: UiText) = onStopped!!(reason)
    }

    /** No stored bias, and nothing to store: these trackers get no samples. */
    private object NoPrefs : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = HashMap<String, Any>()
        override fun getString(key: String, defValue: String?) = defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?) = defValues
        override fun getInt(key: String, defValue: Int) = defValue
        override fun getLong(key: String, defValue: Long) = defValue
        override fun getFloat(key: String, defValue: Float) = defValue
        override fun getBoolean(key: String, defValue: Boolean) = defValue
        override fun contains(key: String) = false
        override fun edit(): SharedPreferences.Editor = throw UnsupportedOperationException()
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
    }
}
