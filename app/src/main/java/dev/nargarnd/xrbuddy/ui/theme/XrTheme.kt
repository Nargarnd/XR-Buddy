package dev.nargarnd.xrbuddy.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import dev.nargarnd.xrbuddy.R
import kotlin.math.roundToInt
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.ProgressBarRangeInfo

/** Palette of the "Calm cockpit" design (docs/design/Main.dc.html and siblings). */
object Xr {
    val Bg = Color(0xFF0B0F14)
    val BgDeep = Color(0xFF07090C)
    val Surface = Color(0xFF111820)
    val SurfaceHi = Color(0xFF16202B)
    val Line = Color(0xFF1F2B38)
    val Border = Color(0xFF2A3A4C)
    val Accent = Color(0xFF7CC7FF)
    val AccentSoft = Color(0x297CC7FF)
    val OnAccent = Color(0xFF06131F)
    val Text = Color(0xFFE6EDF3)
    val TextMuted = Color(0xFFB3BEC9)
    val TextDim = Color(0xFF8A97A6)
    val TextFaint = Color(0xFF55636F)
    val Good = Color(0xFF6FD3A3)
    val Warn = Color(0xFFE0B45C)
    val Bad = Color(0xFFE06C6C)
    /** The one line on the black screen of a locked phone: just visible, not bright. */
    val LockText = Color(0xFF444444)

    /** The dim layer behind a dialog or a sheet; [ScrimLight] where the stream must stay visible behind it. */
    val Scrim = Color(0xCC05070A)
    val ScrimLight = Color(0x80000000)
    /** The centre of the trackpad's and the film remote's background gradient (to [BgDeep] at the edges). */
    val Glow = Color(0xFF0F161E)
    /** Pure black: see-through on the glasses, and the phone's panel as if off (Lock). */
    val Black = Color(0xFF000000)
    /** The film's subtitles: white text with a black shadow, on a box that keeps them readable on light scenes. */
    val SubtitleText = Color(0xFFFFFFFF)
    val SubtitleShadow = Color(0xFF000000)
    val SubtitleBox = Color(0x59000000)

    val Mono = FontFamily.Monospace
}

/**
 * The type scale (#138): every text size of the app is one of these. Weights, letter spacing and
 * colour stay with each use. XR Space's own controls are drawn in pixels of the glasses
 * (`SpaceChrome.textPx`) and are not on this scale.
 */
object XrType {
    /** Section labels, hints under a control, small print. */
    val Caption = 12.sp
    /** Secondary lines: a row's value, a status line, a chip. */
    val Small = 13.sp
    /** Body text and buttons on the phone. */
    val Body = 15.sp
    /** Body text on the glasses, and a phone card's title. */
    val BodyLarge = 17.sp
    /** A sub-title, a large button's label. */
    val TitleSmall = 20.sp
    /** A screen's or a card's title on the glasses. */
    val Title = 24.sp
    /** A phone screen's title, and the film's subtitles. */
    val Headline = 28.sp
    /** A large number or name: the hero card's state. */
    val Display = 34.sp

    /** Single-purpose sizes on the glasses: the PC's name in Moonlight, the pairing PIN, Glasses Home's clock. */
    val PcName = 44.sp
    val Pin = 56.sp
    val Clock = 88.sp

    /**
     * The readout style (#154): numbers that change in place, in the fixed-width font so their
     * digits do not shift: a slider's value, a clock, Glasses Home's and Moonlight's readouts, a
     * stream's statistics. Words, also short ones, use the main font.
     */
    val Readout get() = Xr.Mono
}

private val scheme = darkColorScheme(
    primary = Xr.Accent,
    onPrimary = Xr.OnAccent,
    primaryContainer = Xr.AccentSoft,
    onPrimaryContainer = Xr.Accent,
    secondary = Xr.TextMuted,
    secondaryContainer = Xr.SurfaceHi,
    onSecondaryContainer = Xr.Text,
    background = Xr.Bg,
    onBackground = Xr.Text,
    surface = Xr.Bg,
    onSurface = Xr.Text,
    surfaceVariant = Xr.Surface,
    onSurfaceVariant = Xr.TextMuted,
    surfaceContainer = Xr.Surface,
    surfaceContainerHigh = Xr.SurfaceHi,
    surfaceContainerHighest = Xr.SurfaceHi,
    surfaceContainerLow = Xr.Surface,
    outline = Xr.Border,
    outlineVariant = Xr.Line,
    error = Xr.Bad,
)

private val typography = Typography().let { t ->
    t.copy(
        bodyLarge = t.bodyLarge.copy(color = Xr.Text),
        bodyMedium = t.bodyMedium.copy(color = Xr.Text),
        bodySmall = t.bodySmall.copy(color = Xr.TextDim),
        labelLarge = t.labelLarge.copy(fontWeight = FontWeight.Bold),
    )
}

@Composable
fun XrTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, typography = typography, content = content)
}

// ---- shared building blocks -------------------------------------------------------------------

/**
 * Keeps a tap on this element (a dialog's card) from reaching what is under it (the dim layer that
 * closes the dialog). Unlike an empty `clickable`, it adds no click action: TalkBack reads the card
 * as a group, not as a control, and its text does not merge into the dim layer's "Close" button.
 * Only the press and the release are consumed: a drag still scrolls a list in the card.
 */
fun Modifier.consumeTaps(): Modifier = semantics(mergeDescendants = true) {}.pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown().consume()
        waitForUpOrCancellation()?.consume()
    }
}

/** Small caps label above a group: "SESSION", "PRESETS". */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(), modifier,
        color = Xr.TextDim, fontSize = XrType.Caption, fontWeight = FontWeight.Bold, letterSpacing = 0.12.em,
    )
}

/** Rounded card; `raised` uses the lighter surface (hero card). */
@Composable
fun XrCard(
    modifier: Modifier = Modifier,
    raised: Boolean = false,
    radius: Dp = 20.dp,
    padding: Dp = 18.dp,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(radius)).background(if (raised) Xr.SurfaceHi else Xr.Surface).padding(padding),
        content = content,
    )
}

@Composable
fun StatusDot(color: Color, size: Dp = 8.dp, halo: Boolean = false) {
    Box(
        Modifier.size(if (halo) size + 12.dp else size).background(if (halo) color.copy(alpha = 0.15f) else Color.Transparent, CircleShape),
        contentAlignment = Alignment.Center,
    ) { Box(Modifier.size(size).background(color, CircleShape)) }
}

/** Pill chip; selected = accent tint. Min 44 dp tall. */
@Composable
fun Pill(
    text: String,
    selected: Boolean = false,
    dashed: Boolean = false,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit = {},
) {
    val shape = RoundedCornerShape(999.dp)
    Box(
        modifier
            .clip(shape)
            .background(when { selected -> Xr.AccentSoft; dashed -> Color.Transparent; else -> Xr.SurfaceHi })
            .then(if (dashed) Modifier.border(BorderStroke(1.dp, Xr.Border), shape) else Modifier)
            .combinedClickable(role = Role.Button, onClick = onClick, onLongClick = onLongClick)
            .heightIn(min = 44.dp)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = when { selected -> Xr.Accent; dashed -> Xr.TextDim; else -> Xr.TextMuted },
            fontSize = XrType.Body, fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 3, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.padding(vertical = 4.dp),
        )
    }
}

/** Filled primary action, 56 dp tall, or more for a label of two lines. */
@Composable
fun PrimaryButton(text: String, icon: ImageVector? = null, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    // In the HUD look an outline: the shader breaks a filled shape with dark text in it (#149).
    val hud = LocalHudLook.current
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier.fillMaxWidth().heightIn(min = 56.dp).clip(shape)
            .then(if (hud) Modifier.border(HUD_OUTLINE, if (enabled) Xr.Text else Xr.TextDim, shape) else Modifier.background(if (enabled) Xr.Accent else Xr.SurfaceHi))
            .clickable(role = Role.Button, enabled = enabled, onClick = onClick).padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        val tint = if (hud) (if (enabled) Xr.Text else Xr.TextDim) else if (enabled) Xr.OnAccent else Xr.TextDim
        if (icon != null) { Icon(icon, null, Modifier.size(22.dp), tint = tint); Spacer(Modifier.width(10.dp)) }
        Text(text, color = tint, fontSize = XrType.BodyLarge, fontWeight = FontWeight.ExtraBold, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

/** Quiet text action, 44 dp tall. */
@Composable
fun QuietButton(text: String, modifier: Modifier = Modifier, color: Color = Xr.TextDim, onClick: () -> Unit) {
    Box(modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
        Text(text, color = color, fontSize = XrType.Body, fontWeight = FontWeight.SemiBold)
    }
}

/**
 * For a control whose room does not grow with its text (a tool of a remote, a segment): its texts follow
 * the phone's font size up to [max] times and no further, as those of Android's own bars do, so that a
 * word is not broken or cut at the largest sizes. A text with room to wrap or to scroll is not in here.
 */
@Composable
fun FixedRoom(max: Float, content: @Composable () -> Unit) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    if (density.fontScale <= max) content()
    else androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density, max), content = content,
    )
}

/**
 * Row with a chevron, 56 dp or more, used for the Setup / Settings / Diagnostics list. The title and
 * [trailing] are on one line when both fit whole; else [trailing] goes under the title and the row grows.
 */
@Composable
fun ChevronRow(title: String, trailing: String? = null, trailingColor: Color = Xr.TextDim, divider: Boolean = true, onClick: () -> Unit) {
    Column {
        Layout(
            content = {
                Text(title, color = Xr.Text, fontSize = XrType.Body, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(20.dp), tint = Xr.TextDim)
                if (trailing != null) {
                    Text(trailing, color = trailingColor, fontSize = XrType.Small, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            },
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 20.dp),
        ) { parts, constraints ->
            val w = constraints.maxWidth
            val icon = parts[1].measure(Constraints())
            val room = (w - icon.width - 8.dp.roundToPx()).coerceAtLeast(0)
            val stacked = chevronRowStacks(room, 16.dp.roundToPx(), parts[0].maxIntrinsicWidth(Constraints.Infinity), parts.getOrNull(2)?.maxIntrinsicWidth(Constraints.Infinity))
            val titleP = parts[0].measure(Constraints(maxWidth = room))
            val trailingP = parts.getOrNull(2)?.measure(Constraints(maxWidth = room))
            val texts = if (stacked) titleP.height + (trailingP?.height ?: 0) else maxOf(titleP.height, trailingP?.height ?: 0)
            val h = maxOf(constraints.minHeight, texts + 16.dp.roundToPx())
            layout(w, h) {
                if (stacked) {
                    titleP.place(0, (h - texts) / 2)
                    trailingP?.place(0, (h - texts) / 2 + titleP.height)
                } else {
                    titleP.place(0, (h - titleP.height) / 2)
                    trailingP?.place(room - trailingP.width, (h - trailingP.height) / 2)
                }
                icon.place(w - icon.width, (h - icon.height) / 2)
            }
        }
        if (divider) Divider()
    }
}

/** Whether a [ChevronRow] puts its hint under its title: when the two, with [gap] between them, do not fit in [room]. */
internal fun chevronRowStacks(room: Int, gap: Int, title: Int, trailing: Int?): Boolean = trailing != null && title + gap + trailing > room

@Composable
fun Divider(modifier: Modifier = Modifier) { Box(modifier.fillMaxWidth().height(1.dp).background(Xr.Line)) }

/**
 * Label + switch, 52 dp tall. Optional caption under the label. The whole row is the switch (#170):
 * a tap anywhere on it changes it, and TalkBack reads it as one item, its label, caption and state.
 */
@Composable
fun ToggleRow(label: String, checked: Boolean, caption: String? = null, onChange: (Boolean) -> Unit) {
    // One press for the row and the switch: the thumb still grows while the row is pressed.
    val press = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(12.dp))
            .toggleable(value = checked, interactionSource = press, indication = androidx.compose.foundation.LocalIndication.current, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Text(label, color = Xr.Text, fontSize = XrType.Body)
            if (caption != null) Text(caption, color = Xr.TextDim, fontSize = XrType.Small)
        }
        Switch(
            // The row takes the taps; the switch only shows the state.
            checked = checked, onCheckedChange = null, interactionSource = press,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Xr.OnAccent, checkedTrackColor = Xr.Accent,
                uncheckedThumbColor = Xr.TextDim, uncheckedTrackColor = Xr.Line, uncheckedBorderColor = Color.Transparent,
            ),
        )
    }
}

/** [value] on the nearest of the [steps] marks between the ends of [range] (none: any value), inside it. */
internal fun snapToStep(value: Float, range: ClosedFloatingPointRange<Float>, steps: Int): Float {
    val v = value.coerceIn(range.start, range.endInclusive)
    if (steps <= 0) return v
    val step = (range.endInclusive - range.start) / (steps + 1)
    return (range.start + ((v - range.start) / step).roundToInt() * step).coerceIn(range.start, range.endInclusive)
}

/** Label + value row, 52 dp, for read-only values or ones that open a menu. */
@Composable
fun ValueRow(label: String, value: String, modifier: Modifier = Modifier, mono: Boolean = false, onClick: (() -> Unit)? = null) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 52.dp).then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(label, Modifier.weight(1f), color = Xr.Text, fontSize = XrType.Body)
        Text(
            if (onClick != null) "$value ›" else value,
            color = Xr.TextDim, fontSize = XrType.Body, fontFamily = if (mono) XrType.Readout else FontFamily.Default,
        )
    }
}

/**
 * Slider with a label and a mono value on the right; thin track, 20 dp round thumb.
 * Commits on release only (each glasses command is a USB round trip).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ValueSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    valueText: (Float) -> String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onCommit: (Float) -> Unit,
) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    val shown = dragging ?: value.coerceIn(range.start, range.endInclusive)
    Column(modifier.fillMaxWidth()) {
        // For TalkBack the slider says its name and its value itself (#171): the line above is for the eye.
        Row(Modifier.fillMaxWidth().clearAndSetSemantics {}) {
            Text(label, Modifier.weight(1f), color = Xr.Text, fontSize = XrType.Body)
            Text(valueText(shown), color = Xr.TextDim, fontSize = XrType.Small, fontFamily = XrType.Readout)
        }
        // One TalkBack item with the name, the value as the line above shows it, and its range: the
        // Slider's own semantics put the name on a node apart from the one that moves (#171). A change
        // from TalkBack (swipe up or down, volume keys) goes to the next step and is committed at once.
        Slider(
            modifier = Modifier.clearAndSetSemantics {
                contentDescription = label
                stateDescription = valueText(shown)
                progressBarRangeInfo = ProgressBarRangeInfo(shown, range, steps)
                if (enabled) setProgress { v -> onCommit(snapToStep(v, range, steps)); true } else disabled()
            },
            value = shown,
            onValueChange = { dragging = it },
            onValueChangeFinished = { val v = dragging; dragging = null; if (v != null) onCommit(v) },
            valueRange = range,
            steps = steps,
            enabled = enabled,
            colors = SliderDefaults.colors(
                thumbColor = Xr.Text, activeTrackColor = Xr.Accent, inactiveTrackColor = Xr.Line,
                activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent,
                disabledThumbColor = Xr.TextDim, disabledActiveTrackColor = Xr.Border, disabledInactiveTrackColor = Xr.Line,
            ),
            thumb = { Box(Modifier.size(20.dp).background(if (enabled) Xr.Text else Xr.TextDim, CircleShape)) },
            track = { state ->
                SliderDefaults.Track(
                    sliderState = state,
                    modifier = Modifier.height(6.dp),
                    colors = SliderDefaults.colors(
                        activeTrackColor = Xr.Accent, inactiveTrackColor = Xr.Line,
                        activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent,
                        disabledActiveTrackColor = Xr.Border, disabledInactiveTrackColor = Xr.Line,
                    ),
                    enabled = enabled,
                    thumbTrackGapSize = 0.dp,
                    drawStopIndicator = null,
                )
            },
        )
    }
}

/** Custom segmented control: 14 dp shell, 10 dp items, 44 dp tall; all grow together when a label needs more. */
@Composable
fun Segmented(
    options: List<Pair<Int, String>>,
    selected: Int,
    modifier: Modifier = Modifier,
    onSelect: (Int) -> Unit,
) {
    Row(
        modifier.clip(RoundedCornerShape(14.dp)).background(Xr.SurfaceHi).padding(4.dp).height(androidx.compose.foundation.layout.IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEach { (key, label) ->
            val on = key == selected
            Box(
                Modifier.weight(1f).fillMaxHeight().heightIn(min = 44.dp).clip(RoundedCornerShape(10.dp))
                    .background(if (on) Xr.Accent else Color.Transparent)
                    .selectable(selected = on, role = Role.RadioButton) { onSelect(key) },
                contentAlignment = Alignment.Center,
            ) {
                FixedRoom(1.25f) {
                    Text(
                        label, color = if (on) Xr.OnAccent else Xr.TextMuted, fontSize = XrType.Body, fontWeight = if (on) FontWeight.ExtraBold else FontWeight.SemiBold,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            }
        }
    }
}

/**
 * [Segmented] wrapped onto rows of [columns] items, for option sets too long for one row. [hints]
 * (by key) puts a second, smaller line under an option's label: a plain name with its usual name
 * under it (#146). The items of a row share the row's height.
 */
@Composable
fun SegmentedGrid(
    options: List<Pair<Int, String>>,
    selected: Int,
    columns: Int,
    modifier: Modifier = Modifier,
    hints: Map<Int, String> = emptyMap(),
    onSelect: (Int) -> Unit,
) {
    Column(
        modifier.clip(RoundedCornerShape(14.dp)).background(Xr.SurfaceHi).padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.chunked(columns).forEach { row ->
            Row(Modifier.height(androidx.compose.foundation.layout.IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                row.forEach { (key, label) ->
                    val on = key == selected
                    Column(
                        Modifier.weight(1f).fillMaxHeight().heightIn(min = 44.dp).clip(RoundedCornerShape(10.dp))
                            .background(if (on) Xr.Accent else Color.Transparent)
                            .selectable(selected = on, role = Role.RadioButton) { onSelect(key) }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                    ) {
                        FixedRoom(1.6f) {
                            Text(
                                label, color = if (on) Xr.OnAccent else Xr.TextMuted, fontSize = XrType.Body,
                                fontWeight = if (on) FontWeight.ExtraBold else FontWeight.SemiBold,
                                lineHeight = 18.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            )
                            hints[key]?.let { Text(it, color = if (on) Xr.OnAccent.copy(alpha = 0.75f) else Xr.TextDim, fontSize = XrType.Caption) }
                        }
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/**
 * Greys out and blocks [content] when [reason] is set (a feature the glasses or phone can't do),
 * with the reason above it unless [showReason] is false (a banner says it once for a group).
 * With no reason it is just [content].
 */
@Composable
fun AvailableWhen(reason: String?, showReason: Boolean = true, content: @Composable () -> Unit) {
    if (reason == null) { content(); return }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (showReason) Text(reason, color = Xr.TextDim, fontSize = XrType.Caption)
        // TalkBack: one item that says why, and is disabled; the controls under it take no action.
        Box(Modifier.alpha(0.38f).clearAndSetSemantics { contentDescription = reason; disabled() }) {
            content()
            Box(
                Modifier.matchParentSize().pointerInput(Unit) {
                    awaitPointerEventScope { while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() } }
                },
            )
        }
    }
}

/** Outlined full-height button, with an icon before its label. */
@Composable
fun SecondaryButton(text: String, icon: ImageVector? = null, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(
        modifier.heightIn(min = 56.dp).clip(RoundedCornerShape(16.dp)).border(1.dp, Xr.Border, RoundedCornerShape(16.dp)).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(20.dp), tint = Xr.Text)
        Text(text, color = Xr.Text, fontSize = XrType.Body, fontWeight = FontWeight.Medium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

/** A search field: [hint] while it is empty, a button that empties it otherwise. Its width is the caller's. */
@Composable
fun SearchField(value: String, hint: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.height(46.dp).clip(RoundedCornerShape(14.dp)).background(Xr.SurfaceHi).hudFrame(RoundedCornerShape(14.dp)).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(Icons.Filled.Search, null, Modifier.size(20.dp), tint = Xr.TextDim)
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text(hint, color = Xr.TextDim, fontSize = XrType.BodyLarge)
            BasicTextField(
                value = value, onValueChange = onChange, singleLine = true,
                textStyle = TextStyle(color = Xr.Text, fontSize = XrType.BodyLarge),
                cursorBrush = SolidColor(Xr.Accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (value.isNotEmpty()) {
            Box(Modifier.size(32.dp).clip(CircleShape).clickable(role = Role.Button) { onChange("") }, contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Close, stringResource(R.string.common_clear), Modifier.size(16.dp), tint = Xr.TextDim)
            }
        }
    }
}

/** One choice of a list where exactly one is picked (audio and subtitle tracks). */
@Composable
fun RadioRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp))
            .background(if (selected) Xr.AccentSoft else Color.Transparent).selectable(selected = selected, role = Role.RadioButton, onClick = onClick).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(18.dp).border(2.dp, if (selected) Xr.Accent else Xr.TextFaint, CircleShape), contentAlignment = Alignment.Center) {
            if (selected) Box(Modifier.size(8.dp).background(Xr.Accent, CircleShape))
        }
        Text(label, color = Xr.Text, fontSize = XrType.Body, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}

/** Square icon button on the raised surface (recenter, lock). */
@Composable
fun IconSquare(icon: ImageVector, description: String, size: Dp = 48.dp, shape: Shape = RoundedCornerShape(14.dp), tint: Color = Xr.Text, background: Color = Xr.SurfaceHi, onClick: () -> Unit) {
    Box(Modifier.size(size).clip(shape).background(background).clickable(role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, description, Modifier.size(22.dp), tint = tint)
    }
}

/**
 * A progress ring (mockups 4A and 4B): [fraction] of it in the accent, the rest on the background,
 * [text] in its middle.
 */
@Composable
fun ProgressRing(fraction: Float, text: String, size: Dp = 76.dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        androidx.compose.foundation.Canvas(Modifier.matchParentSize()) {
            val stroke = this.size.minDimension * 0.08f
            val inset = stroke / 2f
            val arc = androidx.compose.ui.geometry.Size(this.size.width - stroke, this.size.height - stroke)
            val at = androidx.compose.ui.geometry.Offset(inset, inset)
            drawArc(Xr.Bg, 0f, 360f, false, at, arc, style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
            drawArc(
                Xr.Accent, -90f, 360f * fraction.coerceIn(0f, 1f), false, at, arc,
                style = androidx.compose.ui.graphics.drawscope.Stroke(stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round),
            )
        }
        Text(text, color = Xr.Text, fontSize = (size.value * 0.22f).sp, fontWeight = FontWeight.ExtraBold)
    }
}

/**
 * One step of a short checklist (mockup 4B): a numbered circle (ticked when [done]), its title and
 * text, and what the step needs now ([extra]). The [current] step is raised and ringed in the accent;
 * steps not reached yet are faded.
 */
@Composable
fun StepCard(n: Int, title: String, text: String, done: Boolean, current: Boolean, extra: @Composable () -> Unit = {}) {
    val shape = RoundedCornerShape(18.dp)
    Row(
        Modifier.fillMaxWidth().alpha(if (done || current) 1f else 0.7f).clip(shape)
            .background(if (current) Xr.SurfaceHi else Xr.Surface)
            .then(if (current) Modifier.border(1.5.dp, Xr.Accent, shape) else Modifier)
            .padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            Modifier.size(32.dp).clip(CircleShape).background(when { done -> Xr.Good; current -> Xr.Accent; else -> Xr.SurfaceHi }),
            contentAlignment = Alignment.Center,
        ) {
            if (done) Icon(Icons.Filled.Check, null, Modifier.size(18.dp), tint = Xr.OnAccent)
            else FixedRoom(1.2f) { Text("$n", color = if (current) Xr.OnAccent else Xr.TextDim, fontWeight = FontWeight.ExtraBold) }
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = Xr.Text, fontSize = XrType.BodyLarge, fontWeight = FontWeight.Bold)
            Text(text, color = Xr.TextDim, fontSize = XrType.Body, lineHeight = 21.sp, modifier = Modifier.padding(top = 3.dp))
            extra()
        }
    }
}

/**
 * An app's chip (mockup 3A's window strip): its icon (or, without one, [glyph]: a grid unless
 * another is given) and name, 54 dp tall; [selected] rings it in the accent. A tap is [onClick], a
 * double tap [onDoubleClick].
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun AppChip(
    label: String,
    icon: androidx.compose.ui.graphics.ImageBitmap?,
    selected: Boolean,
    modifier: Modifier = Modifier,
    glyph: ImageVector = Icons.Filled.Apps,
    onDoubleClick: (() -> Unit)? = null,
    /** What the double tap does, as TalkBack lists it among the chip's actions (#174): its own double tap is a click. */
    doubleClickLabel: String? = null,
    /** What a tap does, as TalkBack says it ("double tap to …"). */
    clickLabel: String = label,
    onClick: () -> Unit,
) {
    // A double tap needs its words, or TalkBack users can't reach it (#174).
    require(onDoubleClick == null || doubleClickLabel != null) { "AppChip: onDoubleClick needs a doubleClickLabel" }
    val shape = RoundedCornerShape(14.dp)
    Row(
        // Selected: a fill and a mark as well as the border, not the colour alone (#143).
        modifier.height(54.dp).clip(shape).background(if (selected) Xr.AccentSoft else Xr.SurfaceHi).border(1.5.dp, if (selected) Xr.Accent else Xr.Line, shape)
            .semantics {
                this.selected = selected
                if (onDoubleClick != null && doubleClickLabel != null) {
                    customActions = listOf(CustomAccessibilityAction(doubleClickLabel) { onDoubleClick(); true })
                }
            }
            .combinedClickable(role = Role.Button, onClickLabel = clickLabel, onDoubleClick = onDoubleClick, onClick = onClick)
            .padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) androidx.compose.foundation.Image(icon, null, Modifier.size(20.dp).clip(RoundedCornerShape(6.dp)))
        else Icon(glyph, null, Modifier.size(20.dp), tint = Xr.TextMuted)
        Text(label, color = Xr.Text, fontSize = XrType.Small, fontWeight = FontWeight.Bold, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        if (selected) Icon(Icons.Filled.Check, null, Modifier.size(16.dp), tint = Xr.Accent)
    }
}

/**
 * Launch rows stacked in one rounded container (mockup 1C, Glasses Home: Moonlight over XR Space),
 * on the surface with a line around it.
 */
@Composable
fun LaunchStack(modifier: Modifier = Modifier, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(17.dp)
    // In the HUD look the line must be one the shader keeps (#149).
    Column(modifier.fillMaxWidth().clip(shape).background(Xr.Surface).then(if (LocalHudLook.current) Modifier.hudFrame(shape) else Modifier.border(1.dp, Xr.Line, shape)), content = content)
}

/**
 * One row of a [LaunchStack]: an icon, a title and a chevron, with an optional [status] line under
 * the title (a dot of [statusColor] and the text in it). [primary] fills it with the accent (69 dp);
 * the others are raised (83 dp with a status line). A long status makes the row higher: it can be the
 * reason XR Space didn't open, whose last words say what to do (#195). A row that can't be used
 * ([enabled] false) is faded and its status says why.
 */
@Composable
fun LaunchRow(
    title: String,
    icon: ImageVector,
    primary: Boolean = false,
    status: String? = null,
    statusColor: Color = Xr.TextDim,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    // In the HUD look the primary row is an outline with light text, not an accent fill (#149).
    val hud = LocalHudLook.current
    val filled = primary && !hud
    val fg = if (filled) Xr.OnAccent else Xr.Text
    Row(
        Modifier.fillMaxWidth().heightIn(min = if (status != null) 83.dp else 69.dp)
            .background(if (filled) Xr.Accent else Xr.SurfaceHi)
            // The stack clips the row's outer corners and draws its frame over the outer edges, so
            // the outline is a plain rectangle and sits on the same fill as the rows under it.
            .then(if (primary && hud) Modifier.border(HUD_OUTLINE, if (enabled) Xr.Text else Xr.TextDim, RectangleShape) else Modifier)
            .clickable(role = Role.Button, enabled = enabled, onClickLabel = title, onClick = onClick)
            .padding(horizontal = 19.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, null, Modifier.size(25.dp), tint = if (filled) Xr.OnAccent else if (enabled) Xr.Accent else Xr.TextFaint)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, color = if (enabled) fg else Xr.TextDim, fontSize = XrType.TitleSmall, fontWeight = FontWeight.Bold, maxLines = 2)
            if (status != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                StatusDot(statusColor, 7.dp)
                Text(status, color = statusColor, fontSize = XrType.Small, maxLines = 6, lineHeight = 16.sp, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(19.dp), tint = if (filled) Xr.OnAccent else Xr.TextMuted)
    }
}

/** Header for sub-screens: back chevron + title. */
@Composable
fun SubScreenHeader(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onBack), contentAlignment = Alignment.Center) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(R.string.common_back), Modifier.size(24.dp).rotate(180f), tint = Xr.TextMuted)
        }
        Spacer(Modifier.width(4.dp))
        Text(title, color = Xr.Text, fontSize = XrType.TitleSmall, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.02).em)
    }
}

/**
 * A step of a screen's tour (#122): the screen dims except [target] (in this box's coordinates),
 * which an accent ring marks, and a card next to it says [text], "[step] of [steps]", with Skip tour
 * and Next (Done on the last step). A tap anywhere is Next; the controls under it take no taps. The
 * card goes under the control, else over it, else beside it (a column as high as the screen), else
 * (a control that fills the screen) in the middle: [tourCardPlace].
 * With no [target] (between two steps) the screen is only dim, and takes no taps.
 */
@Composable
fun TourSpotlight(target: androidx.compose.ui.geometry.Rect?, text: String, step: Int, steps: Int, onNext: () -> Unit, onSkip: () -> Unit) {
    val next by androidx.compose.runtime.rememberUpdatedState(onNext)
    if (target == null) {
        // Between two steps: dim, and the taps go nowhere.
        Box(Modifier.fillMaxSize().background(TOUR_DIM).pointerInput(Unit) { detectTapGestures { } })
        return
    }
    Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { next() } }) {
        androidx.compose.foundation.Canvas(
            Modifier.fillMaxSize().graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen },
        ) {
            val hole = target.inflate(TOUR_HOLE_PAD.toPx())
            val corner = androidx.compose.ui.geometry.CornerRadius(14.dp.toPx())
            drawRect(TOUR_DIM)
            drawRoundRect(Color.Black, hole.topLeft, hole.size, corner, blendMode = androidx.compose.ui.graphics.BlendMode.Clear)
            drawRoundRect(Xr.Accent, hole.topLeft, hole.size, corner, style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
        }
        Layout(
            content = {
                Column(
                    Modifier.clip(RoundedCornerShape(18.dp)).background(Xr.SurfaceHi).border(1.dp, Xr.Border, RoundedCornerShape(18.dp))
                        .padding(start = 16.dp, end = 6.dp, top = 14.dp, bottom = 4.dp),
                ) {
                    Text(text, Modifier.padding(end = 10.dp), color = Xr.Text, fontSize = XrType.Body, lineHeight = 21.sp)
                    FixedRoom(1.2f) { Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.tour_count, step, steps), Modifier.weight(1f), color = Xr.TextDim, fontSize = XrType.Caption)
                        QuietButton(stringResource(R.string.tour_skip), onClick = onSkip)
                        QuietButton(if (step >= steps) stringResource(R.string.common_done) else stringResource(R.string.tour_next), color = Xr.Accent, onClick = onNext)
                    } }
                }
                TourArrow(up = true)
                TourArrow(up = false)
            },
        ) { ms, c ->
            val margin = 16.dp.roundToPx()
            val gap = 10.dp.roundToPx()
            val w = minOf(c.maxWidth - 2 * margin, 340.dp.roundToPx()).coerceAtLeast(0)
            val card = ms[0].measure(Constraints.fixedWidth(w))
            val up = ms[1].measure(Constraints())
            val down = ms[2].measure(Constraints())
            val hole = target.inflate(TOUR_HOLE_PAD.toPx())
            val at = tourCardPlace(hole, w, card.height, c.maxWidth, c.maxHeight, margin, gap)
            val (x, y) = at
            // The arrow points at the control's middle, inside the card's rounded corners.
            // A card narrower than its two rounded corners and the arrow (a very small window) has no
            // room left: coerceIn with an empty range would throw (#194).
            val axMin = x + 18.dp.roundToPx()
            val ax = (hole.center.x - up.width / 2f).toInt().coerceIn(axMin, (x + w - 18.dp.roundToPx() - up.width).coerceAtLeast(axMin))
            layout(c.maxWidth, c.maxHeight) {
                card.place(x, y)
                when (at.side) {
                    TourCardSide.Below -> up.place(ax, y - up.height + 1)
                    TourCardSide.Above -> down.place(ax, y + card.height - 1)
                    TourCardSide.Beside, TourCardSide.Middle -> Unit
                }
            }
        }
    }
}

/** Where a [TourSpotlight]'s card is, seen from its control; an arrow joins them when it is below or above. */
internal enum class TourCardSide { Below, Above, Beside, Middle }

internal data class TourCardPlace(val x: Int, val y: Int, val side: TourCardSide)

/**
 * Where a tour's card of [cardW] x [cardH] goes in a box of [boxW] x [boxH] (pixels), for a control
 * whose spotlight is [hole]: under it, else over it, else beside it (a control as high as the box, as
 * a column of the wide remotes, #189), else in the middle. Free of Compose's layout, for unit tests.
 */
internal fun tourCardPlace(hole: androidx.compose.ui.geometry.Rect, cardW: Int, cardH: Int, boxW: Int, boxH: Int, margin: Int, gap: Int): TourCardPlace {
    val x = (hole.center.x - cardW / 2f).toInt().coerceIn(margin, (boxW - margin - cardW).coerceAtLeast(margin))
    if (hole.bottom + gap + cardH <= boxH - margin) return TourCardPlace(x, hole.bottom.toInt() + gap, TourCardSide.Below)
    if (hole.top - gap - cardH >= margin) return TourCardPlace(x, hole.top.toInt() - gap - cardH, TourCardSide.Above)
    val y = (hole.center.y - cardH / 2f).toInt().coerceIn(margin, (boxH - margin - cardH).coerceAtLeast(margin))
    if (hole.left - gap - cardW >= margin) return TourCardPlace(hole.left.toInt() - gap - cardW, y, TourCardSide.Beside)
    if (hole.right + gap + cardW <= boxW - margin) return TourCardPlace(hole.right.toInt() + gap, y, TourCardSide.Beside)
    return TourCardPlace(x, (boxH - cardH) / 2, TourCardSide.Middle)
}

/** The small triangle between a [TourSpotlight]'s card and its control. */
@Composable
private fun TourArrow(up: Boolean) {
    androidx.compose.foundation.Canvas(Modifier.size(18.dp, 9.dp)) {
        val p = androidx.compose.ui.graphics.Path().apply {
            if (up) { moveTo(0f, size.height); lineTo(size.width / 2, 0f); lineTo(size.width, size.height) }
            else { moveTo(0f, 0f); lineTo(size.width / 2, size.height); lineTo(size.width, 0f) }
            close()
        }
        drawPath(p, Xr.SurfaceHi)
    }
}

/** The dim of a [TourSpotlight] around its control. */
private val TOUR_DIM = Xr.BgDeep.copy(alpha = 0.8f)

/** How far the ring of a [TourSpotlight] stands off its control. */
private val TOUR_HOLE_PAD = 6.dp

val HeroNumber = TextStyle(fontSize = XrType.Display, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.03).em, color = Xr.Text)

/** One option of a [ChoiceRow]: its label, and why it can't be picked now (null when it can). */
data class Choice(val label: String, val unavailable: String? = null)

/**
 * One choice among several (#144), for option sets whose labels differ in length: each option is as
 * wide as its label, and the room left is shared out. Never a break inside a word: when the labels
 * don't fit on one row, a label may break at a space ("3D / Game"); when that is not enough either,
 * the options wrap onto a second row, and the options of a row share its height. An option that
 * can't be picked is greyed; a tap on it shows why under the row, and TalkBack reads the reason as
 * its state. It is not marked disabled (unlike [AvailableWhen]): a double tap must still show why.
 */
@Composable
fun ChoiceRow(
    choices: List<Choice>,
    selected: Int,
    modifier: Modifier = Modifier,
    track: Color = Xr.Surface,
    onSelect: (Int) -> Unit,
) {
    if (choices.isEmpty()) return
    var why by remember { mutableStateOf<String?>(null) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Layout(
            content = {
                choices.forEachIndexed { i, c ->
                    val on = i == selected
                    val reason = c.unavailable.takeIf { !on }
                    Box(
                        Modifier.heightIn(min = CHOICE_H).clip(RoundedCornerShape(10.dp)).alpha(if (reason != null) 0.38f else 1f)
                            .background(if (on) Xr.Accent else Color.Transparent)
                            .semantics { if (reason != null) stateDescription = reason }
                            .selectable(selected = on, role = Role.RadioButton) {
                                if (reason != null) why = reason else { why = null; onSelect(i) }
                            }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            c.label, color = if (on) Xr.OnAccent else Xr.TextMuted, fontSize = XrType.Body,
                            fontWeight = if (on) FontWeight.ExtraBold else FontWeight.SemiBold,
                            lineHeight = 17.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                }
            },
            modifier = Modifier.fillMaxWidth().selectableGroup().clip(RoundedCornerShape(14.dp)).background(track).padding(4.dp),
        ) { items, constraints ->
            val gap = 4.dp.roundToPx()
            val h = CHOICE_H.roundToPx()
            val wide = items.map { it.maxIntrinsicWidth(h) }
            val narrow = items.map { it.minIntrinsicWidth(h) }
            // With no bound (a scrolling parent, an intrinsic measure), as wide as the labels on one row.
            val width = if (constraints.hasBoundedWidth) constraints.maxWidth else wide.sum() + gap * (items.size - 1)
            // Rows of item indexes, and the width each item starts from before the rest is shared out.
            val (rows, base) = choiceRows(wide, narrow, width, gap)
            val placeables = rows.map { row ->
                val used = row.sumOf { base[it] } + gap * (row.size - 1)
                val extra = (width - used).coerceAtLeast(0)
                val widths = row.mapIndexed { k, i -> (base[i] + extra / row.size + if (k < extra % row.size) 1 else 0).coerceAtMost(width) }
                // One height for the row: a label on two lines makes its neighbours as tall.
                val rowH = row.indices.maxOf { k -> items[row[k]].minIntrinsicHeight(widths[k]) }.coerceAtLeast(h)
                row.mapIndexed { k, i -> items[i].measure(Constraints(minWidth = widths[k], maxWidth = widths[k], minHeight = rowH)) }
            }
            val heights = placeables.map { r -> r.maxOf { it.height } }
            layout(width, heights.sum() + gap * (heights.size - 1)) {
                var y = 0
                placeables.forEachIndexed { r, row ->
                    var x = 0
                    row.forEach { p -> p.placeRelative(x, y + (heights[r] - p.height) / 2); x += p.width + gap }
                    y += heights[r] + gap
                }
            }
        }
        // Only while it still holds: a reason that went away (XR Space closed) is not left under the row.
        why?.takeIf { w -> choices.any { it.unavailable == w } }?.let { Text(it, color = Xr.TextDim, fontSize = XrType.Small) }
    }
}

/**
 * How [ChoiceRow] lays out items of [wide] (one line) and [narrow] (broken at spaces only) widths in
 * [width]: one row at the wide widths if they fit, else one row at the narrow widths, else rows filled
 * in order at the wide widths. Returns the rows (item indexes) and the base width of each item.
 */
internal fun choiceRows(wide: List<Int>, narrow: List<Int>, width: Int, gap: Int): Pair<List<List<Int>>, List<Int>> {
    val all = wide.indices.toList()
    fun fits(w: List<Int>) = w.sum() + gap * (w.size - 1) <= width
    if (fits(wide)) return listOf(all) to wide
    if (fits(narrow)) return listOf(all) to narrow
    val rows = mutableListOf<MutableList<Int>>()
    var used = 0
    for (i in all) {
        val w = wide[i]
        if (rows.isEmpty() || used + gap + w > width) { rows += mutableListOf(i); used = w } else { rows.last() += i; used += gap + w }
    }
    return rows to wide
}

private val CHOICE_H = 44.dp

/**
 * The screen is drawn through the HUD shader (#149): Glasses Home and the Moonlight library on the
 * HUD's display. The shader draws the picture again as one-colour line art from its edges, so a
 * control takes a form that it keeps: a filled shape with dark text in it becomes an outline with
 * light text ([PrimaryButton], [LaunchRow]), and a container keeps a frame ([hudFrame]).
 * The HUD has one brightness, so weight is all that sets text apart there: what is quietly bold on
 * a normal screen comes out heavy.
 */
val LocalHudLook = compositionLocalOf { false }

/** An outline in the HUD look, for a control that is filled elsewhere. */
val HUD_OUTLINE = 2.dp

/** In the HUD look, a frame the shader keeps around a container (a field, a card, a row); none elsewhere. */
fun Modifier.hudFrame(shape: Shape): Modifier = composed { if (LocalHudLook.current) border(1.5.dp, Xr.TextMuted, shape) else this }
