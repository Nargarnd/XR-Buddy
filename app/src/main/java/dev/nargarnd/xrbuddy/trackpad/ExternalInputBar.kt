package dev.nargarnd.xrbuddy.trackpad

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.input.KeyRouting
import dev.nargarnd.xrbuddy.ui.theme.Pill
import dev.nargarnd.xrbuddy.ui.theme.Xr
import dev.nargarnd.xrbuddy.ui.theme.XrType
import dev.nargarnd.xrbuddy.util.text

/**
 * The external mouse and keyboard's switch (#123), while a session runs and one is connected: the
 * pill says where they are and a tap gives them to the phone or the glasses; under it, the key
 * shortcut that does the same, or why they stay on the phone.
 */
@Composable
internal fun ExternalInputBar(app: XrBuddyApp, modifier: Modifier = Modifier) {
    val s by app.session.input.state.collectAsStateWithLifecycle()
    if (!s.session || (s.devices == 0 && s.unavailable == null)) return
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // The phone's devices can't be read (#194): greyed, with the reason under it.
        s.unavailable?.let { reason ->
            Pill(stringResource(R.string.input_bar_phone), dashed = true)
            Text(reason.text(), color = Xr.TextDim, fontSize = XrType.Caption, textAlign = TextAlign.Center)
            return@Column
        }
        // One line: the reason, when there is one, goes under it.
        Pill(if (s.on) stringResource(R.string.input_bar_glasses) else stringResource(R.string.input_bar_phone), selected = s.on) { app.session.input.toggle("trackpad screen") }
        Text(
            s.why?.text() ?: stringResource(R.string.input_bar_shortcut, KeyRouting.SHORTCUT),
            color = Xr.TextDim, fontSize = XrType.Caption, textAlign = TextAlign.Center,
        )
    }
}
