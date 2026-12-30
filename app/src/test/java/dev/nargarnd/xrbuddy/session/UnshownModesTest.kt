package dev.nargarnd.xrbuddy.session

import android.content.SharedPreferences
import dev.nargarnd.xrbuddy.texts.EnglishTexts
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class UnshownModesTest {
    @Before fun english() = EnglishTexts.install()
    private val hz120 = 0x36

    @Test
    fun twoPlugInsGreyTheMode() {
        val m = UnshownModes(FakePrefs(), "build")
        assertFalse(m.notShown("VITURE Beast", hz120, 60f))
        assertNull(m.reason("VITURE Beast", hz120))
        assertTrue(m.notShown("VITURE Beast", hz120, 60f))
        assertTrue(m.reason("VITURE Beast", hz120).toString().contains("60 Hz only"))
        // Another model, or another build, is not greyed.
        assertNull(m.reason("VITURE Pro", hz120))
        assertNull(UnshownModes(FakePrefs(), "other").reason("VITURE Beast", hz120))
    }

    @Test
    fun aModeShownOnceIsNeverGreyed() {
        // The reference phone: 120 Hz was shown, then a stale switch left the glasses at 60 Hz twice.
        val m = UnshownModes(FakePrefs(), "build")
        m.shown("VITURE Beast", hz120)
        assertFalse(m.notShown("VITURE Beast", hz120, 60f))
        assertFalse(m.notShown("VITURE Beast", hz120, 60f))
        assertNull(m.reason("VITURE Beast", hz120))
        assertTrue(m.wasShown("VITURE Beast", hz120))
    }

    @Test
    fun aStartByHandTriesTheModeAgain() {
        val m = UnshownModes(FakePrefs(), "build")
        m.notShown("VITURE Beast", hz120, 60f)
        m.notShown("VITURE Beast", hz120, 60f)
        assertNotNull(m.reason("VITURE Beast", hz120))
        assertTrue(m.forget())
        assertNull(m.reason("VITURE Beast", hz120))
        assertFalse(m.forget())
    }

    @Test
    fun forgetKeepsTheModesShown() {
        val m = UnshownModes(FakePrefs(), "build")
        m.shown("VITURE Beast", hz120)
        assertFalse(m.forget())
        assertTrue(m.wasShown("VITURE Beast", hz120))
    }

    @Test
    fun aWideModeIsRememberedAfterTwoPlugIns() {
        val wide1200 = 0x40
        val m = UnshownModes(FakePrefs(), "build")
        assertFalse(m.isNotShown("VITURE Beast", wide1200))
        m.notShown("VITURE Beast", wide1200, 0f)
        assertFalse(m.isNotShown("VITURE Beast", wide1200))
        m.notShown("VITURE Beast", wide1200, 0f)
        assertTrue(m.isNotShown("VITURE Beast", wide1200))
        assertFalse(m.isNotShown("VITURE Beast", 0x3d))
        m.shown("VITURE Beast", wide1200)
        assertFalse(m.isNotShown("VITURE Beast", wide1200))
    }

    /** SharedPreferences over a map: just what [UnshownModes] uses. */
    private class FakePrefs : SharedPreferences {
        private val map = HashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = map
        override fun getString(key: String, defValue: String?) = map[key] as? String ?: defValue
        override fun getInt(key: String, defValue: Int) = map[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long) = map[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float) = map[key] as? Float ?: defValue
        override fun getBoolean(key: String, defValue: Boolean) = map[key] as? Boolean ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?) = defValues
        override fun contains(key: String) = key in map
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = ArrayList<() -> Unit>()
            private fun put(key: String, value: Any?): SharedPreferences.Editor = apply { pending += { map[key] = value } }
            override fun putString(key: String, value: String?) = put(key, value)
            override fun putStringSet(key: String, values: MutableSet<String>?) = put(key, values)
            override fun putInt(key: String, value: Int) = put(key, value)
            override fun putLong(key: String, value: Long) = put(key, value)
            override fun putFloat(key: String, value: Float) = put(key, value)
            override fun putBoolean(key: String, value: Boolean) = put(key, value)
            override fun remove(key: String) = apply { pending += { map.remove(key) } }
            override fun clear() = apply { pending.add(0) { map.clear() } }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() { pending.forEach { it() }; pending.clear() }
        }
    }
}
