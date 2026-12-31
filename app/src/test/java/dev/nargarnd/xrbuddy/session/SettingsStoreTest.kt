package dev.nargarnd.xrbuddy.session

import android.content.SharedPreferences
import dev.nargarnd.xrbuddy.glasses.Canvas
import dev.nargarnd.xrbuddy.session.SessionManager.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import kotlin.concurrent.thread

class SettingsStoreTest {
    private val prefs = MemoryPrefs()
    private fun store() = SettingsStore(prefs) { "Medium" }

    @Test fun `with nothing stored every setting has its default`() = assertEquals(Settings(), store().settings.value)

    /** One setting at a time is changed, stored and read again: fails for a setting missing in load or save, or stored under another one's key. */
    @Test fun `every setting comes back as it was stored`() {
        val names = Settings::class.java.declaredFields.map { it.name }.filter { it.first().isLowerCase() && !it.startsWith("$") }
        val constructor = Settings::class.java.declaredConstructors.single { it.parameterCount == names.size }
        fun values(s: Settings) = names.indices.map { Settings::class.java.getMethod("component${it + 1}").invoke(s) }.toTypedArray()
        for ((i, name) in names.withIndex()) {
            prefs.map.clear()
            val changed = values(Settings()).also { it[i] = other(name, it[i]) }
            val wanted = constructor.newInstance(*changed) as Settings
            assertNotEquals(name, Settings(), wanted)
            store().update { wanted }
            assertEquals(name, wanted, store().settings.value)
        }
    }

    /** A value of setting [name] that isn't [now]. */
    private fun other(name: String, now: Any?): Any = when {
        name == "protectOffAfterS" -> RestRules.OFF_AFTER_S.first { it != now }
        name == "protectDimAfterS" -> RestRules.DIM_AFTER_S.first { it != now }
        name == "protectDarkAfterS" -> RestRules.DARK_AFTER_S.first { it != now }
        now == null -> "a.package/.Activity"
        now is Boolean -> !now
        now is Int -> now + 1
        now is Float -> now + 0.125f
        now is Enum<*> -> now.javaClass.enumConstants!!.first { it != now }
        now is DisplayConfig.Prefs -> DisplayConfig.Prefs(density = now.density + 40, ignoreOrientation = !now.ignoreOrientation)
        else -> error("$name: a kind of setting this test does not know")
    }

    @Test fun `the parked multi-window settings stay off`() {
        store().update { it.copy(display = DisplayConfig.Prefs(forceDesktopMode = true, freeform = true)) }
        assertEquals(DisplayConfig.Prefs(), store().settings.value.display)
    }

    @Test fun `settings of older versions are carried over, and a value no longer offered gives the default`() {
        prefs.map["holdGlassesLink"] = true
        prefs.map["wideCanvas"] = true
        prefs.map["protectOffAfterS"] = 7
        val d = Settings()
        assertEquals(d.copy(linkPolicy = SessionManager.LinkPolicy.Always, canvas = Canvas.UltraWide), store().settings.value)
    }

    @Test fun `two threads that change settings lose none of the changes`() {
        val store = store()
        val threads = listOf<(Settings) -> Settings>(
            { it.copy(hudColor = it.hudColor + 1) }, { it.copy(sdkLogLevel = it.sdkLogLevel + 1) },
        ).map { change -> thread { repeat(5_000) { store.update(change) } } }
        threads.forEach { it.join() }
        val d = Settings()
        assertEquals(d.copy(hudColor = d.hudColor + 5_000, sdkLogLevel = d.sdkLogLevel + 5_000), store.settings.value)
        assertEquals("stored too", store.settings.value, store().settings.value)
    }

    /** Preferences in memory. */
    private class MemoryPrefs : SharedPreferences {
        val map = java.util.concurrent.ConcurrentHashMap<String, Any>()
        override fun getAll(): MutableMap<String, *> = HashMap(map)
        override fun getString(key: String, d: String?) = map[key] as String? ?: d
        override fun getStringSet(key: String, d: MutableSet<String>?): MutableSet<String>? = error("not used")
        override fun getInt(key: String, d: Int) = map[key] as Int? ?: d
        override fun getLong(key: String, d: Long) = map[key] as Long? ?: d
        override fun getFloat(key: String, d: Float) = map[key] as Float? ?: d
        override fun getBoolean(key: String, d: Boolean) = map[key] as Boolean? ?: d
        override fun contains(key: String) = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun edit() = object : SharedPreferences.Editor {
            private val changes = LinkedHashMap<String, Any?>()
            private fun put(key: String, v: Any?) = apply { changes[key] = v }
            override fun putString(key: String, v: String?) = put(key, v)
            override fun putStringSet(key: String, v: MutableSet<String>?) = put(key, v)
            override fun putInt(key: String, v: Int) = put(key, v)
            override fun putLong(key: String, v: Long) = put(key, v)
            override fun putFloat(key: String, v: Float) = put(key, v)
            override fun putBoolean(key: String, v: Boolean) = put(key, v)
            override fun remove(key: String) = put(key, null)
            override fun clear() = error("not used")
            override fun commit(): Boolean { apply(); return true }
            override fun apply() { for ((k, v) in changes) if (v == null) map.remove(k) else map[k] = v }
        }
    }
}
