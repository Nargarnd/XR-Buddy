package dev.nargarnd.xrbuddy.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.util.text
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.space.tracking.HeadCheck
import dev.nargarnd.xrbuddy.space.tracking.HeadCheckRunner
import dev.nargarnd.xrbuddy.ui.theme.AvailableWhen
import dev.nargarnd.xrbuddy.ui.theme.PrimaryButton
import dev.nargarnd.xrbuddy.ui.theme.ProgressRing
import dev.nargarnd.xrbuddy.ui.theme.SecondaryButton
import dev.nargarnd.xrbuddy.ui.theme.SectionLabel
import dev.nargarnd.xrbuddy.ui.theme.StatusDot
import dev.nargarnd.xrbuddy.ui.theme.StepCard
import dev.nargarnd.xrbuddy.ui.theme.SubScreenHeader
import dev.nargarnd.xrbuddy.ui.theme.Xr
import dev.nargarnd.xrbuddy.ui.theme.XrCard
import dev.nargarnd.xrbuddy.ui.theme.XrType
import kotlin.math.ceil
import kotlin.math.roundToLong

/**
 * Diagnostics › Check head tracking (#118): four steps, each with its result. For the owner of a
 * model nobody here has: the result goes into the log and the device report, so one report says
 * how the app reads their glasses' motion sensor. Works in release builds.
 */
@Composable
internal fun HeadCheckScreen(onBack: () -> Unit) {
    val app = XrBuddyApp.from(LocalContext.current)
    val check = app.headCheck
    val state by check.state.collectAsStateWithLifecycle()
    // Leaving the screen ends a run: it holds the motion sensor's stream. A rotation is not leaving:
    // the phone turns in the hand while the head moves.
    val activity = LocalContext.current as? android.app.Activity
    LifecycleStartEffect(Unit) { onStopOrDispose { if (activity?.isChangingConfigurations != true) check.cancel() } }
    // The screen stays on during a run: a screen that times out would end it.
    val view = LocalView.current
    val running = state is HeadCheckRunner.State.Still || state is HeadCheckRunner.State.Ready || state is HeadCheckRunner.State.Moving
    DisposableEffect(running) { view.keepScreenOn = running; onDispose { view.keepScreenOn = false } }
    // Why it can't start, read again each second: glasses plugged in, or XR Space closed, meanwhile.
    val unavailable by produceState(check.unavailable, state) { while (true) { value = check.unavailable; delay(1_000) } }

    val lines: List<HeadCheck.Line> = when (val s = state) {
        is HeadCheckRunner.State.Ready -> s.lines
        is HeadCheckRunner.State.Moving -> s.lines
        is HeadCheckRunner.State.Done -> s.lines
        else -> emptyList()
    }
    val moves = HeadCheck.Move.entries
    // The still part's lines come first; then one for each move that was watched.
    val stillLines = if (lines.size >= STILL_LINES) lines.take(STILL_LINES) else emptyList()
    val moveLines = lines.drop(STILL_LINES)
    val idle = state is HeadCheckRunner.State.Idle || state is HeadCheckRunner.State.Stopped || state is HeadCheckRunner.State.Done

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SubScreenHeader(stringResource(R.string.common_check_tracking), onBack)
        Text(
            stringResource(R.string.head_check_text, (HeadCheck.LEAD_MS / 1000).toInt(), (HeadCheck.MOVE_MS / 1000).toInt()),
            color = Xr.TextMuted, fontSize = XrType.Body,
        )
        (state as? HeadCheckRunner.State.Stopped)?.let { Text(it.reason.text(), color = Xr.Warn, fontSize = XrType.Body) }

        val still = state as? HeadCheckRunner.State.Still
        StepCard(
            1, stringResource(R.string.head_check_still), stringResource(R.string.head_check_still_text, (HeadCheck.STILL_MS / 1000).toInt()),
            done = stillLines.isNotEmpty() && stillLines.all { it.ok }, current = idle || still != null,
        ) {
            when {
                still != null -> Progress(still.progress, HeadCheck.STILL_MS, stringResource(R.string.head_check_keep))
                // Not running: the button, over the last run's lines when it is done.
                idle -> {
                    if (stillLines.isNotEmpty()) Lines(stillLines)
                    Box(Modifier.padding(top = 12.dp)) {
                        AvailableWhen(unavailable?.text()) { PrimaryButton(stringResource(if (state is HeadCheckRunner.State.Done) R.string.head_check_again else R.string.head_check_start)) { check.start() } }
                    }
                }
                else -> Lines(stillLines)
            }
        }

        moves.forEachIndexed { i, move ->
            val ready = (state as? HeadCheckRunner.State.Ready)?.takeIf { it.move == move }
            val moving = (state as? HeadCheckRunner.State.Moving)?.takeIf { it.move == move }
            val line = moveLines.getOrNull(i)
            StepCard(i + 2, move.title.text(), move.ask.text(), done = line?.ok == true, current = ready != null || moving != null) {
                when {
                    moving != null && moving.leadIn -> Progress(moving.progress, HeadCheck.LEAD_MS, stringResource(R.string.head_check_ahead), preparing = true)
                    moving != null -> Progress(moving.progress, HeadCheck.MOVE_MS, stringResource(R.string.head_check_now))
                    ready != null -> PrimaryButton(stringResource(R.string.head_check_ready), modifier = Modifier.padding(top = 12.dp)) { check.go() }
                    line != null -> Lines(listOf(line))
                }
            }
        }

        // The last run's result, as the device report has it: in English.
        (state as? HeadCheckRunner.State.Idle)?.last?.let { last ->
            XrCard {
                SectionLabel(stringResource(R.string.head_check_last))
                Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    last.forEachIndexed { i, l -> Text(l.trim(), color = if (i == 0) Xr.Text else Xr.TextDim, fontSize = XrType.Small) }
                }
            }
        }

        (state as? HeadCheckRunner.State.Done)?.let { done ->
            val passed = done.lines.all { it.ok }
            XrCard(raised = true) {
                SectionLabel(stringResource(R.string.head_check_result))
                Text(
                    if (passed) stringResource(R.string.head_check_passed) else stringResource(R.string.head_check_failed, done.lines.count { !it.ok }, done.lines.size),
                    color = if (passed) Xr.Good else Xr.Warn, fontSize = XrType.Body, modifier = Modifier.padding(top = 8.dp),
                )
                Text(
                    stringResource(R.string.head_check_send),
                    color = Xr.TextDim, fontSize = XrType.Small, modifier = Modifier.padding(top = 6.dp),
                )
            }
            done.axes?.let { AxesCard(it, onUse = check::useFoundAxes, onStandard = check::standardAxes) }
        }
    }
}

/**
 * The axes the moves gave (#195). Some units of a model turn their motion sensor another way: when
 * the moves give other axes than the ones in use, these glasses can keep them. Shown only when
 * there is something to do: axes to use, or stored axes to remove.
 */
@Composable
private fun AxesCard(axes: HeadCheckRunner.Axes, onUse: () -> Unit, onStandard: () -> Unit) {
    // The moves give the model's own axes while other ones are stored: going back is the only action.
    val offer = axes.offer?.takeIf { !axes.offerIsStandard }
    if (offer == null && !axes.canReset && axes.note == null) return
    XrCard {
        SectionLabel(stringResource(R.string.head_check_axes))
        Text(
            when {
                axes.offerIsStandard -> stringResource(R.string.head_check_axes_standard)
                offer != null -> stringResource(R.string.head_check_axes_offer)
                axes.canReset -> stringResource(R.string.head_check_axes_own)
                else -> stringResource(R.string.head_check_axes_model)
            },
            color = Xr.TextMuted, fontSize = XrType.Body, modifier = Modifier.padding(top = 8.dp),
        )
        Text(
            axes.offer?.let { stringResource(R.string.head_check_axes_both, axes.now.inUse.text, it.text) } ?: stringResource(R.string.head_check_axes_now, axes.now.inUse.text),
            color = Xr.TextDim, fontSize = XrType.Small, modifier = Modifier.padding(top = 6.dp),
        )
        axes.note?.let { Text(it.text(), color = Xr.Text, fontSize = XrType.Small, modifier = Modifier.padding(top = 6.dp)) }
        if (offer != null) PrimaryButton(stringResource(R.string.head_check_axes_use), modifier = Modifier.padding(top = 12.dp), onClick = onUse)
        if (axes.canReset) SecondaryButton(stringResource(R.string.head_check_axes_reset), modifier = Modifier.padding(top = 8.dp), onClick = onStandard)
    }
}

/** The lines the still part gives ([HeadCheck.Still.lines]). */
private const val STILL_LINES = 4

@Composable
private fun Progress(progress: Float, ms: Long, text: String, preparing: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(top = 12.dp)) {
        // Recover elapsed milliseconds first so float rounding cannot add a second at a boundary.
        val remaining = (ms - (progress * ms).roundToLong()).coerceAtLeast(0L)
        val time = stringResource(R.string.common_seconds, ceil(remaining / 1000.0).toInt())
        if (preparing) Text(time, color = Xr.Accent, fontSize = XrType.BodyLarge)
        else ProgressRing(progress, time)
        Text(text, color = Xr.TextMuted, fontSize = XrType.Body)
    }
}

@Composable
private fun Lines(lines: List<HeadCheck.Line>) {
    Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        lines.forEach { l ->
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.padding(top = 5.dp)) { StatusDot(if (l.ok) Xr.Good else Xr.Bad) }
                Column(Modifier.weight(1f)) {
                    Text(l.text.text(), color = if (l.ok) Xr.TextMuted else Xr.Text, fontSize = XrType.Small)
                    l.detail?.let { Text(it.text(), color = Xr.TextDim, fontSize = XrType.Small) }
                }
            }
        }
    }
}
