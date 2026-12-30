package dev.nargarnd.xrbuddy.util

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import dev.nargarnd.xrbuddy.text.UiText

/** This message in the user's language, read again when the language changes. */
@Composable
fun UiText.text(): String {
    LocalConfiguration.current
    return text(LocalContext.current)
}
