package dev.nargarnd.xrbuddy.ui.theme

import androidx.compose.ui.unit.Dp

/*
 * The part of the Wide canvas that the eyes see without a turn of the head (#148). Its own file, with
 * no Compose state, so that plain code (camera peek's layout) can use it.
 *
 * The Wide canvas (3840 × 1200, or 3840 × 1080) is more than twice as wide as it is tall, and the
 * glasses pan it with head tracking: looking ahead shows its centre half, as wide as the Standard
 * canvas. A screen no more than twice as wide as it is tall is seen whole. Callers apply this to the
 * Wide canvas only: the 3D SBS canvas is as wide, but it is two eyes side by side, not one view.
 */

/** The width seen looking ahead on a screen [width] × [height] pixels (Wide canvas: its centre half). */
fun glassesViewWidth(width: Int, height: Int): Int = if (width > height * 2) width / 2 else width

/** [glassesViewWidth] in dp, for a layout's constraints. */
fun glassesViewWidth(width: Dp, height: Dp): Dp = if (width > height * 2) width / 2 else width
