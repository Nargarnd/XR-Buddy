package dev.nargarnd.xrbuddy.ui.theme

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.semantics.paneTitle
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.text.UiText
import dev.nargarnd.xrbuddy.util.text

/**
 * One control of a session remote (#143): its icon and label, why it can't be used now (greyed; a
 * tap shows why), whether its panel is open, and a modifier for its tour anchor.
 */
data class RemoteAction(
    val icon: ImageVector,
    val label: String,
    val unavailable: String? = null,
    val selected: Boolean = false,
    val modifier: Modifier = Modifier,
    val onClick: () -> Unit,
)

/**
 * The phone during a session (#143): the trackpad, the film remote and the XR Space remote share
 * this layout, so that a position learned on one holds on the others. The user looks at the glasses
 * and finds the controls by feel and by place:
 *
 * - **A** at the top: the status, what ends the screen's activity ([exit]: Stop film, Exit space),
 *   and Lock. Away from the thumb, so that a blind press can't end a film or the space.
 * - **B** the surface ([surface]), with what goes above it ([top]: the external mouse bar, a hint).
 *   A [panel] opens at the bottom of B, above C, and never covers C or D.
 * - [message]: one line above C (a "press again", the reason of a greyed control), read by TalkBack.
 * - **C** four tools, each with a label.
 * - **D** three round buttons, always in the same places: left Back, centre the screen's main action
 *   ([main]), right a list ([list]: running apps, tracks, apps). A tap with two fingers is Back and
 *   with three the centre button, on every surface.
 *
 * Each button gives haptic feedback: the centre button and [exit] their own.
 *
 * A wide window (a phone held sideways, a handheld console: [RemoteLayout.isWide]) has the same parts
 * in other places (#189), so that the surface keeps most of the screen: C is a column on the left,
 * D a column on the right (Back, the main action, the list, from the top), and A is a row above the
 * surface, between them, with [strip] in it. A is then next to Back, not away from the thumb.
 * [message] shows over the top of the surface, as wide as it needs. TalkBack reads A and B first,
 * then C, then D, as in the upright layout.
 */
@Composable
fun RemoteScaffold(
    /** The remote's name for TalkBack ("Trackpad", "Film remote"): a change of remote is announced (#173). */
    paneTitle: UiText,
    status: String,
    statusOn: Boolean,
    exit: RemoteAction?,
    lockEnabled: Boolean,
    lockDescription: String,
    lockModifier: Modifier,
    onLock: () -> Unit,
    tools: List<RemoteAction>,
    back: RemoteAction,
    main: RemoteAction,
    list: RemoteAction,
    locked: Boolean,
    message: String? = null,
    navModifier: Modifier = Modifier,
    top: @Composable ColumnScope.() -> Unit = {},
    /** What the wide layout shows in row A, after the status (XR Space's windows); the upright layout does not show it. */
    strip: (@Composable () -> Unit)? = null,
    /** A shorter [status] for the wide layout's row A, to leave the [strip] more room ("Tracking"). */
    statusWide: String? = null,
    panel: (@Composable () -> Unit)? = null,
    surface: @Composable BoxScope.() -> Unit,
) {
    val view = LocalView.current
    val paneName = paneTitle.text()
    // A panel is drawn over the surface: TalkBack's touch handling must reach it (#172).
    dev.nargarnd.xrbuddy.trackpad.CoverTouchPassthrough(panel != null)
    var why by remember { mutableStateOf<String?>(null) }
    // A tap on a greyed control says why; a tap on any control clears it.
    fun press(a: RemoteAction, haptic: Int) {
        view.performHapticFeedback(haptic)
        if (a.unavailable != null) why = a.unavailable else { why = null; a.onClick() }
    }
    // After an unlock, the message line says so for a moment: TalkBack reads it (#173).
    var unlocked by remember { mutableStateOf(false) }
    var wasLocked by remember { mutableStateOf(locked) }
    LaunchedEffect(locked) {
        if (wasLocked && !locked) { unlocked = true; kotlinx.coroutines.delay(UNLOCKED_NOTE_MS); unlocked = false }
        wasLocked = locked
    }
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Brush.radialGradient(listOf(Xr.Glow, Xr.BgDeep), center = Offset.Unspecified, radius = 1400f))
            .semantics { this.paneTitle = paneName },
    ) {
        val wide = RemoteLayout.isWide(maxWidth.value, maxHeight.value)
        val size = "${maxWidth.value.toInt()}x${maxHeight.value.toInt()} dp"
        SideEffect { RemoteLayout.shown = "$paneTitle: ${if (wide) "wide" else "upright"} layout, $size" }
        DisposableEffect(Unit) { onDispose { RemoteLayout.shown = RemoteLayout.NONE } }
        // One line, always there: TalkBack reads a live region when its text changes.
        // A reason that went away (the film plays now, the session started) is not left on the line.
        val shownWhy = why?.takeIf { w -> (tools + listOfNotNull(exit, back, main, list)).any { it.unavailable == w } }
        val line = message ?: (if (unlocked) stringResource(R.string.remote_unlocked) else null) ?: shownWhy.orEmpty()
        val lineColor = if (message != null || unlocked) Xr.Text else Xr.TextDim
        // Row A's controls are a little higher in the wide layout, which has the room: a full touch target.
        val rowA = if (wide) WIDE_ROW_A else 44.dp
        val exitButton: @Composable () -> Unit = { exit?.let { e -> RemoteExit(e, rowA) { press(e, HapticFeedbackConstants.LONG_PRESS) } } }
        val lockButton: @Composable () -> Unit = {
            RemoteLock(lockModifier, rowA, lockEnabled, lockDescription) { view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK); onLock() }
        }
        CompositionLocalProvider(LocalRemoteWide provides wide) {
            if (wide) Row(
                Modifier.fillMaxSize().safeDrawingPadding().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // ---- C: four tools with labels, a column on the left
                Column(
                    Modifier.width(WIDE_TOOLS).fillMaxHeight().semantics { isTraversalGroup = true; traversalIndex = 1f },
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    tools.forEach { t -> RemoteTool(t, Modifier.weight(1f).fillMaxWidth()) { press(t, HapticFeedbackConstants.VIRTUAL_KEY) } }
                }
                Column(Modifier.weight(1f).fillMaxHeight().semantics { isTraversalGroup = true; traversalIndex = 0f }) {
                    // ---- A: status, the strip, exit, lock
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        // Exit and Lock keep their size, as in the upright layout: the status and the strip share
                        // the room they leave, and the status is cut only when that is too little.
                        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            RemoteStatus(statusWide ?: status, statusOn)
                            Box(Modifier.weight(1f)) { FixedRoom(SURFACE_FONT) { strip?.invoke() } }
                        }
                        exitButton()
                        lockButton()
                    }
                    FixedRoom(SURFACE_FONT) { top() }
                    // ---- B: the surface; a panel at its bottom
                    Box(Modifier.fillMaxWidth().weight(1f).padding(top = 8.dp)) {
                        FixedRoom(SURFACE_FONT) { this@Box.surface() }
                        panel?.let { Box(Modifier.align(Alignment.BottomCenter).padding(8.dp)) { it() } }
                        // The line is over the top of the surface, as wide as it needs: row A has no room for a
                        // long reason. Touches fall through it.
                        Text(
                            line,
                            Modifier.align(Alignment.TopCenter).padding(start = 12.dp, end = 12.dp, top = 10.dp)
                                .then(if (line.isEmpty()) Modifier else Modifier.clip(RoundedCornerShape(999.dp)).background(Xr.SurfaceHi).padding(horizontal = 14.dp, vertical = 6.dp))
                                .semantics { liveRegion = LiveRegionMode.Polite },
                            color = lineColor, fontSize = XrType.Small, textAlign = TextAlign.Center,
                        )
                    }
                }
                // ---- D: Back, the main action, a list, a column on the right
                Column(
                    navModifier.width(WIDE_NAV).fillMaxHeight().semantics { isTraversalGroup = true; traversalIndex = 2f },
                    verticalArrangement = Arrangement.SpaceEvenly, horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    RemoteRound(back, 56.dp, slot = 56.dp) { press(back, HapticFeedbackConstants.VIRTUAL_KEY) }
                    RemoteRound(main, 76.dp, primary = true, slot = 76.dp) { press(main, HapticFeedbackConstants.CONFIRM) }
                    RemoteRound(list, 56.dp, slot = 56.dp) { press(list, HapticFeedbackConstants.VIRTUAL_KEY) }
                }
            } else Column(Modifier.fillMaxSize().safeDrawingPadding().padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 22.dp)) {
                // ---- A: status, exit, lock
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    // The status takes the room the exit and the lock leave; it is cut only when that is too little.
                    Box(Modifier.weight(1f)) { RemoteStatus(status, statusOn) }
                    exitButton()
                    lockButton()
                }
                FixedRoom(SURFACE_FONT) { top() }
                // ---- B: the surface, and a panel above C
                Box(Modifier.fillMaxWidth().weight(1f).padding(top = 12.dp)) {
                    FixedRoom(SURFACE_FONT) { this@Box.surface() }
                    panel?.let { Box(Modifier.align(Alignment.BottomCenter).padding(8.dp)) { it() } }
                }
                Text(
                    line,
                    Modifier.fillMaxWidth().heightIn(min = 20.dp).padding(top = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    color = lineColor, fontSize = XrType.Small, textAlign = TextAlign.Center,
                )
                // ---- C: four tools with labels
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    tools.forEach { t -> RemoteTool(t, Modifier.weight(1f)) { press(t, HapticFeedbackConstants.VIRTUAL_KEY) } }
                }
                // ---- D: Back, the main action, a list
                Row(navModifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.Top) {
                    RemoteRound(back, 64.dp) { press(back, HapticFeedbackConstants.VIRTUAL_KEY) }
                    RemoteRound(main, 80.dp, primary = true) { press(main, HapticFeedbackConstants.CONFIRM) }
                    RemoteRound(list, 64.dp) { press(list, HapticFeedbackConstants.VIRTUAL_KEY) }
                }
            }
        }
        if (locked) {
            Box(Modifier.fillMaxSize().background(Xr.Black), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.remote_locked), color = Xr.LockText)
            }
        }
    }
}

/**
 * Which layout a session remote has (#189). The rule is free of Android, so it runs in unit tests.
 */
object RemoteLayout {
    /** A window wider than high and lower than this (dp) is wide: a phone held sideways, a handheld console. */
    const val WIDE_BELOW_HEIGHT = 600f

    /** The wide layout's two columns and row A need this width (dp); a narrower window keeps the upright layout. */
    const val WIDE_FROM_WIDTH = 600f

    /**
     * A tablet held sideways is high enough for the upright layout: its surface is large there. A
     * window that is wide but narrow (half of a split screen, a square cover screen) keeps it too.
     * Under about 290 dp of height neither layout has room for its buttons.
     */
    fun isWide(widthDp: Float, heightDp: Float): Boolean =
        widthDp > heightDp && heightDp < WIDE_BELOW_HEIGHT && widthDp >= WIDE_FROM_WIDTH

    const val NONE = "no remote on screen"

    /** The remote on screen and its layout, as last drawn (diag `remote`). */
    @Volatile var shown: String = NONE
}

/** Whether the remote around this content has the wide layout ([RemoteLayout.isWide]). */
val LocalRemoteWide = staticCompositionLocalOf { false }

/** Row A's status: a dot and one line. */
@Composable
private fun RemoteStatus(status: String, on: Boolean) {
    Row(
        Modifier.clip(RoundedCornerShape(999.dp)).background(Xr.SurfaceHi.copy(alpha = 0.9f))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        StatusDot(if (on) Xr.Good else Xr.TextDim)
        // A live region on the text itself, as the message line has it: a change of display mode, a film's
        // state or XR Space's tracking is read (#173).
        FixedRoom(LABEL_FONT) {
            Text(
                status, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = Xr.TextMuted, fontSize = XrType.Small, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Row A's exit: what ends the screen's activity (Stop film, Exit space). */
@Composable
private fun RemoteExit(e: RemoteAction, height: Dp, onClick: () -> Unit) {
    Row(
        e.modifier.height(height).clip(RoundedCornerShape(999.dp)).border(1.dp, Xr.Border, RoundedCornerShape(999.dp))
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(e.icon, null, Modifier.size(18.dp), tint = Xr.TextMuted)
        FixedRoom(LABEL_FONT) { Text(e.label, color = Xr.Text, fontSize = XrType.Small, fontWeight = FontWeight.SemiBold, maxLines = 1) }
    }
}

/** Row A's Lock. */
@Composable
private fun RemoteLock(modifier: Modifier, size: Dp, enabled: Boolean, description: String, onClick: () -> Unit) {
    Box(
        modifier.size(size).clip(CircleShape).background(Xr.SurfaceHi.copy(alpha = 0.9f))
            .clickable(role = Role.Button, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(Icons.Filled.Lock, description, Modifier.size(22.dp), tint = if (enabled) Xr.TextMuted else Xr.TextFaint) }
}

/** The surface of a remote: a rounded card, the same on the three screens. */
@Composable
fun RemoteSurface(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(
        modifier.fillMaxSize().clip(RoundedCornerShape(26.dp)).background(Xr.Surface).border(1.dp, Xr.Line, RoundedCornerShape(26.dp)),
        contentAlignment = Alignment.Center, content = content,
    )
}

/**
 * The gestures of a remote's surface, one per line, the action first ("Scroll: two fingers"). For
 * TalkBack the group is one item, named [label] ("Trackpad") when given, not a stop per line (#172).
 */
@Composable
fun RemoteHints(lines: List<String>, modifier: Modifier = Modifier, label: String? = null) {
    Column(
        modifier.semantics(mergeDescendants = true) { if (label != null) contentDescription = label },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        lines.forEach { Text(it, color = Xr.TextDim, fontSize = XrType.Small, textAlign = TextAlign.Center) }
    }
}

@Composable
private fun RemoteTool(t: RemoteAction, modifier: Modifier, onClick: () -> Unit) {
    Column(
        t.modifier.then(modifier).heightIn(min = 64.dp).clip(RoundedCornerShape(16.dp))
            .alpha(if (t.unavailable != null) 0.45f else 1f)
            .background(if (t.selected) Xr.Accent else Xr.SurfaceHi)
            .semantics { t.unavailable?.let { stateDescription = it } }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        val tint = if (t.selected) Xr.OnAccent else Xr.Text
        Icon(t.icon, null, Modifier.size(22.dp), tint = tint)
        Spacer(Modifier.height(4.dp))
        FixedRoom(LABEL_FONT) {
            Text(t.label, color = tint, fontSize = XrType.Caption, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun RemoteRound(a: RemoteAction, size: Dp, primary: Boolean = false, slot: Dp = ROUND_SLOT, onClick: () -> Unit) {
    Column(a.modifier.width(96.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        // In a row the three circles share one centre line and their labels one baseline ([slot]).
        Box(Modifier.size(slot), contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(size).clip(CircleShape).alpha(if (a.unavailable != null) 0.45f else 1f)
                    // The list button lights up while its panel is open, as a tool does.
                    .background(if (primary || a.selected) Xr.Accent else Xr.SurfaceHi)
                    .semantics { a.unavailable?.let { stateDescription = it } }
                    .clickable(role = Role.Button, onClickLabel = a.label, onClick = onClick),
                contentAlignment = Alignment.Center,
            ) { Icon(a.icon, a.label, Modifier.size(if (primary) 32.dp else 26.dp), tint = if (primary || a.selected) Xr.OnAccent else Xr.Text) }
        }
        Spacer(Modifier.height(6.dp))
        // The button already says it to TalkBack.
        FixedRoom(LABEL_FONT) { Text(a.label, Modifier.clearAndSetSemantics {}, color = Xr.TextDim, fontSize = XrType.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

/** The height of the round buttons' row: the centre button's size. */
private val ROUND_SLOT = 80.dp

/**
 * How far a remote's texts follow the phone's font size ([FixedRoom]): those on the surface, which does not
 * scroll, and the labels of the buttons. The message line and the panels follow it whole.
 */
private const val SURFACE_FONT = 1.25f
private const val LABEL_FONT = 1.1f

/** The wide layout's columns: the tools on the left, the round buttons on the right. */
private val WIDE_TOOLS = 88.dp
private val WIDE_NAV = 96.dp

/** The height of Exit and Lock in the wide layout's row A; what a remote puts in that row has it too. */
val WIDE_ROW_A = 48.dp

/** How long the message line says "Unlocked" after an unlock. */
private const val UNLOCKED_NOTE_MS = 3_000L
