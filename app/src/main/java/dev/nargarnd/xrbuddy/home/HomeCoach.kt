package dev.nargarnd.xrbuddy.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.tour.Tours
import dev.nargarnd.xrbuddy.ui.theme.FixedRoom
import dev.nargarnd.xrbuddy.ui.theme.LocalHudLook
import dev.nargarnd.xrbuddy.ui.theme.Xr
import dev.nargarnd.xrbuddy.ui.theme.XrType
import dev.nargarnd.xrbuddy.ui.theme.consumeTaps
import dev.nargarnd.xrbuddy.ui.theme.hudFrame

/**
 * Glasses Home's coach card (#152): at the first session, how the phone moves the pointer that the
 * glasses show. It lies just under the pointer's start (the middle of the display), clear of the
 * launch rows, and goes at the first click on anything ([closeOnFirstPress]); it is kept with the
 * tours ([Tours.HOME_COACH]), so Settings › App tour skips it and brings it back.
 */
@Composable
internal fun HomeCoach(modifier: Modifier = Modifier, onShown: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    val hud = LocalHudLook.current
    LaunchedEffect(Unit) { onShown() }
    Column(
        modifier.width(COACH_WIDTH).clip(shape)
            // In the HUD look a frame the shader keeps, on the background colour, which it draws
            // black: the tiles under the card must not show through its text (#149).
            .then(if (hud) Modifier.background(Xr.Bg).hudFrame(shape) else Modifier.background(Xr.SurfaceHi).border(1.dp, Xr.Border, shape))
            // A click on the card closes it and goes no further: the tile under it is hidden.
            .consumeTaps()
            .padding(horizontal = 22.dp, vertical = 18.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // The card stands in the glasses' short canvas, which does not scroll under it.
        FixedRoom(1.3f) {
            Text(
                stringResource(R.string.home_coach),
                color = Xr.Text, fontSize = XrType.BodyLarge,
            )
            Text(stringResource(R.string.home_coach_goes), color = Xr.TextDim, fontSize = XrType.Small)
        }
    }
}

/**
 * Where the card's left edge goes in a view [viewWidth] wide, centred in a box [boxWidth] wide (the
 * Wide canvas centres the view): under the middle, but never over the left column, which a higher
 * text size (density) makes take more of the width.
 */
internal fun coachStart(boxWidth: Float, viewWidth: Float): Float {
    val viewLeft = (boxWidth - viewWidth) / 2f
    return maxOf((boxWidth - COACH_WIDTH_DP) / 2f, viewLeft + LEFT_COLUMN_END_DP + 24f)
}

/** Calls [onPress] at the first press anywhere under it, without taking the press from what is under the pointer. */
internal fun Modifier.closeOnFirstPress(onPress: () -> Unit): Modifier = pointerInput(onPress) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        onPress()
    }
}

private const val COACH_WIDTH_DP = 360f
private val COACH_WIDTH = COACH_WIDTH_DP.dp
/** Glasses Home's left column ends here, from the view's left edge: its 64 dp padding and 347 dp width. */
private const val LEFT_COLUMN_END_DP = 64f + 347f
