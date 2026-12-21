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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.nargarnd.xrbuddy.tour.Tours
import dev.nargarnd.xrbuddy.ui.theme.LocalHudLook
import dev.nargarnd.xrbuddy.ui.theme.Xr
import dev.nargarnd.xrbuddy.ui.theme.XrType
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
            .padding(horizontal = 22.dp, vertical = 18.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            "Move a finger on the phone to move this dot. Tap to click. Tap with three fingers to come back here.",
            color = Xr.Text, fontSize = XrType.BodyLarge,
        )
        Text("This note goes at your first click.", color = Xr.TextDim, fontSize = XrType.Small)
    }
}

/** Calls [onPress] at the first press anywhere under it, without taking the press from what is under the pointer. */
internal fun Modifier.closeOnFirstPress(onPress: () -> Unit): Modifier = pointerInput(onPress) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        onPress()
    }
}

private val COACH_WIDTH = 360.dp
