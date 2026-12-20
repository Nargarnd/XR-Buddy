package dev.nargarnd.xrbuddy.util

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** In-memory ring buffer mirrored to logcat, shown on the phone UI. */
class AppLog(private val capacity: Int = 400) {
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines

    fun log(message: String) {
        Log.i(TAG, message)
        // Called from several threads (the worker, the link's readers, the UI): the format is not thread-safe.
        val line = "${synchronized(fmt) { fmt.format(Date()) }}  $message"
        _lines.update { (it + line).takeLast(capacity) }
    }

    fun clear() { _lines.value = emptyList() }

    companion object { const val TAG = "XrBuddy" }
}
