package dev.nargarnd.xrbuddy.trackpad

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import dev.nargarnd.xrbuddy.ui.theme.Xr

/**
 * Before the first lock (#122): how to unlock a dark phone. One button; the phone locks when it is
 * tapped ([onGotIt]). Back and a tap outside do not close it: leaving the trackpad does, with no lock.
 */
@Composable
internal fun LockExplainDialog(onGotIt: () -> Unit) {
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text("Before the phone locks") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("The phone screen goes dark. The glasses continue to work.", color = Xr.TextMuted, fontSize = 15.sp)
                Text("• Hold Volume Down to unlock.", color = Xr.Text, fontSize = 15.sp)
                Text("• If the volume keys do not work, hold three fingers on the screen for 4 s.", color = Xr.Text, fontSize = 15.sp)
                Text("• The phone also unlocks by itself when the session ends, and when you take off glasses that sense it.", color = Xr.Text, fontSize = 15.sp)
            }
        },
        confirmButton = { TextButton(onClick = onGotIt) { Text("Got it") } },
    )
}
