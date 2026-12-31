package dev.nargarnd.xrbuddy.trackpad

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.ui.theme.Xr
import dev.nargarnd.xrbuddy.ui.theme.XrType

/**
 * Before the first lock (#122): how to unlock a dark phone. One button; the phone locks when it is
 * tapped ([onGotIt]). Back and a tap outside do not close it: leaving the trackpad does, with no lock.
 */
@Composable
internal fun LockExplainDialog(onGotIt: () -> Unit) {
    // Over the trackpad: TalkBack's touches must reach it (#172).
    CoverTouchPassthrough(true)
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.lock_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.lock_dark), color = Xr.TextMuted, fontSize = XrType.Body)
                Text("• " + stringResource(R.string.lock_volume), color = Xr.Text, fontSize = XrType.Body)
                Text("• " + stringResource(R.string.lock_fingers), color = Xr.Text, fontSize = XrType.Body)
                Text("• " + stringResource(R.string.lock_other), color = Xr.Text, fontSize = XrType.Body)
            }
        },
        confirmButton = { TextButton(onClick = onGotIt) { Text(stringResource(R.string.lock_got_it)) } },
    )
}
