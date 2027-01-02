package dev.nargarnd.xrbuddy.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.glasses.GlassesController
import dev.nargarnd.xrbuddy.glasses.GlassesState
import dev.nargarnd.xrbuddy.glasses.OneSDisplay
import dev.nargarnd.xrbuddy.glasses.OneSMode
import dev.nargarnd.xrbuddy.glasses.XrealGlasses
import dev.nargarnd.xrbuddy.ui.theme.AvailableWhen
import dev.nargarnd.xrbuddy.ui.theme.PrimaryButton
import dev.nargarnd.xrbuddy.ui.theme.QuietButton
import dev.nargarnd.xrbuddy.ui.theme.SectionLabel
import dev.nargarnd.xrbuddy.ui.theme.Segmented
import dev.nargarnd.xrbuddy.ui.theme.ToggleRow
import dev.nargarnd.xrbuddy.ui.theme.ValueRow
import dev.nargarnd.xrbuddy.ui.theme.ValueSlider
import dev.nargarnd.xrbuddy.ui.theme.Xr
import dev.nargarnd.xrbuddy.ui.theme.XrType
import kotlin.math.roundToInt

/** Device modes are independent of the VITURE DoF settings and presets. */
@Composable
internal fun OneSSpatialControls(glasses: XrealGlasses, state: GlassesState, connected: Boolean) {
    val spatial = state.oneSSpatial
    val busy = spatial.pending || state.oneSDisplay.pending
    val mode = spatial.mode
    val stabilized = spatial.stabilized
    val unread = stringResource(R.string.glasses_1s_unread)
    val disabled = when {
        !connected -> stringResource(R.string.glasses_link_none)
        spatial.tracking -> stringResource(R.string.glasses_1s_tracking)
        busy -> stringResource(R.string.glasses_1s_pending)
        mode == null -> unread
        else -> null
    }
    val needsRead = mode == null || (mode == OneSMode.Follow && stabilized == null) || spatial.failed
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(stringResource(R.string.glasses_1s_mode), Modifier.weight(1f))
            if (mode == OneSMode.SideView) {
                Text(stringResource(R.string.glasses_side), color = Xr.TextMuted, fontSize = XrType.Small)
            }
            if (connected && !busy && needsRead) {
                QuietButton(stringResource(R.string.glasses_1s_refresh), color = Xr.Accent) { glasses.refreshBrightness() }
            }
        }
        AvailableWhen(disabled, showReason = connected) {
            val modes = listOf(OneSMode.Anchor, OneSMode.Follow)
            Segmented(
                options = listOf(0 to stringResource(R.string.glasses_1s_anchor), 1 to stringResource(R.string.glasses_dof_follow)),
                selected = mode?.let(modes::indexOf) ?: -1, modifier = Modifier.fillMaxWidth(),
            ) { index ->
                val next = modes[index]
                if (disabled == null && mode != next) glasses.setOneSMode(next)
            }
        }
        val label = stringResource(R.string.glasses_1s_stabilizer)
        if (mode == OneSMode.Anchor || mode == OneSMode.SideView) {
            ValueRow(label, stringResource(R.string.glasses_1s_follow_only))
        } else if (mode == null || stabilized == null) {
            ValueRow(label, unread)
        } else {
            AvailableWhen(disabled, showReason = false) {
                ToggleRow(label, stabilized) { enabled ->
                    if (disabled == null && mode == OneSMode.Follow) glasses.setOneSStabilizer(enabled)
                }
            }
        }
        if (connected && !busy && spatial.failed) {
            Text(stringResource(R.string.glasses_1s_failed), color = Xr.Warn, fontSize = XrType.Caption)
        }
    }
}

/** The 1S labels its five scale presets in inches at the current distance. */
@Composable
internal fun OneSDisplayControls(glasses: XrealGlasses, state: GlassesState, connected: Boolean) {
    val display = state.oneSDisplay
    val size = display.sizePercent
    val distance = display.distanceMetres
    val distances = OneSDisplay.Field.Distance.stops
    val mode = state.oneSSpatial.mode
    val context = LocalContext.current
    val unread = stringResource(R.string.glasses_1s_unread)

    fun canAdjust(current: GlassesState) = connected && current.phase == GlassesController.Phase.Connected &&
        current.device == state.device && current.oneSSpatial.mode == mode &&
        (mode == OneSMode.Anchor || mode == OneSMode.Follow) &&
        !current.oneSSpatial.tracking && !current.oneSSpatial.pending && !current.oneSDisplay.pending

    val ready = canAdjust(state)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(stringResource(R.string.glasses_1s_screen), Modifier.weight(1f))
            if (ready && (size == null || distance == null || display.feedback == OneSDisplay.Feedback.Rejected)) {
                QuietButton(stringResource(R.string.glasses_1s_refresh), color = Xr.Accent) { glasses.refreshBrightness() }
            }
        }
        // Cancel a drag if the glasses, mode or availability changes before release.
        key(state.device, mode, ready, distance) {
            ValueSlider(
                stringResource(R.string.glasses_distance), (distance ?: distances.first()).toFloat(),
                distances.first().toFloat()..distances.last().toFloat(), distances.size - 2,
                { if (distance == null) unread else context.getString(R.string.glasses_1s_distance_value, it.roundToInt()) },
                enabled = ready && distance != null,
            ) { value ->
                val current = glasses.state.value
                if (distance != null && canAdjust(current) && current.oneSDisplay.distanceMetres == distance) {
                    glasses.setOneSScreenDistance(value.roundToInt())
                }
            }
        }
        val actual = display.inches?.let { stringResource(R.string.glasses_1s_inches, it) }
            ?: size?.let { stringResource(R.string.glasses_1s_size_value, it) } ?: unread
        ValueRow(stringResource(R.string.glasses_size), actual)
        if (distance != null && display.sizeOptions.isNotEmpty()) {
            val disabled = when {
                !connected -> stringResource(R.string.glasses_link_none)
                state.oneSSpatial.tracking -> stringResource(R.string.glasses_1s_tracking)
                mode == OneSMode.SideView -> stringResource(R.string.glasses_1s_screen_modes)
                size == null || mode == null -> unread
                !ready -> stringResource(R.string.glasses_1s_pending)
                else -> null
            }
            key(state.device, mode, distance, display.menu) {
                AvailableWhen(disabled, showReason = false) {
                    Segmented(
                        options = display.sizeOptions.map { (percent, inches) ->
                            percent to stringResource(R.string.glasses_1s_inches_short, inches)
                        },
                        selected = display.selectedPercent ?: -1, modifier = Modifier.fillMaxWidth(),
                    ) { percent ->
                        val current = glasses.state.value
                        if (disabled == null && canAdjust(current) && current.oneSDisplay.sizePercent != null &&
                            current.oneSDisplay.distanceMetres == distance && current.oneSDisplay.menu == display.menu) {
                            glasses.setOneSScreenSize(percent, distance)
                        }
                    }
                }
            }
        }
        PrimaryButton(stringResource(R.string.glasses_recenter), Icons.Filled.CenterFocusStrong, enabled = ready) {
            if (canAdjust(glasses.state.value)) glasses.recenterOneS()
        }
        val note = when {
            connected && mode == OneSMode.SideView -> R.string.glasses_1s_screen_modes
            !ready -> null // The mode section already explains why these controls are disabled.
            else -> when (display.feedback) {
                OneSDisplay.Feedback.Accepted -> R.string.glasses_1s_recenter_accepted
                OneSDisplay.Feedback.Rejected -> R.string.glasses_1s_failed
                OneSDisplay.Feedback.LongPress -> R.string.glasses_1s_long_press
                null -> null
            }
        }
        if (note != null) {
            Text(stringResource(note), color = if (note == R.string.glasses_1s_failed) Xr.Warn else Xr.TextDim, fontSize = XrType.Caption)
        }
    }
}
