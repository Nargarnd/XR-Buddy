package dev.nargarnd.xrbuddy.session

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * What the user told us about external displays the app doesn't recognise: which are XR glasses
 * (and so start a session) and which are not (a monitor, a TV); keyed by product name, or the
 * display's unique id when it has none. Also the debug switch that treats VITURE glasses as
 * display-only, to exercise the generic path on the reference hardware.
 */
class GlassesDisplayStore(context: Context) {

    private val prefs = context.getSharedPreferences("glasses_displays", Context.MODE_PRIVATE)

    private val _accepted = MutableStateFlow(prefs.getStringSet(ACCEPTED, emptySet())!!.toSet())
    val accepted: StateFlow<Set<String>> = _accepted
    private val _rejected = MutableStateFlow(prefs.getStringSet(REJECTED, emptySet())!!.toSet())
    val rejected: StateFlow<Set<String>> = _rejected
    private val _forceGeneric = MutableStateFlow(prefs.getBoolean(FORCE_GENERIC, false))
    val forceGeneric: StateFlow<Boolean> = _forceGeneric

    fun accept(key: String) {
        _accepted.value = _accepted.value + key
        _rejected.value = _rejected.value - key
        save()
    }

    fun reject(key: String) {
        _rejected.value = _rejected.value + key
        _accepted.value = _accepted.value - key
        save()
    }

    /** Forgets every answer: unknown displays ask again. */
    fun forgetAll() {
        _accepted.value = emptySet()
        _rejected.value = emptySet()
        save()
    }

    fun setForceGeneric(on: Boolean) {
        _forceGeneric.value = on
        prefs.edit().putBoolean(FORCE_GENERIC, on).apply()
    }

    private fun save() = prefs.edit().putStringSet(ACCEPTED, _accepted.value).putStringSet(REJECTED, _rejected.value).apply()

    private companion object {
        const val ACCEPTED = "accepted"
        const val REJECTED = "rejected"
        const val FORCE_GENERIC = "forceGeneric"
    }
}
