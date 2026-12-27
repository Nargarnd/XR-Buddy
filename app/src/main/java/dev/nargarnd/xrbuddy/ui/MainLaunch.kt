package dev.nargarnd.xrbuddy.ui

import android.content.Intent
import android.hardware.usb.UsbManager

/**
 * What a new `MainActivity` is (#121). The trackpad is in the main screen's task, above it, so
 * that Recents shows one XR Buddy card; `MainActivity` is `singleTop`, not `singleTask`, because
 * a `singleTask` start would close the trackpad above it.
 */
internal sealed interface MainLaunch {
    /** The main screen, as usual. */
    data object Main : MainLaunch

    /** A screen opened from the trackpad, above it: Back past [screen] closes this instance, and the trackpad shows. */
    data class Above(val screen: Screen) : MainLaunch

    /**
     * The launcher icon or a USB attach into the running task (whose first start was another
     * intent): this instance closes at once, and the task shows what was in front, the trackpad
     * for example. A USB attach is handled first.
     */
    data object Duplicate : MainLaunch
}

/**
 * [screen]: the screen an intent asks for ([MainActivity.EXTRA_SCREEN]), or null. [oursBelow]: the
 * task holds another XR Buddy activity under this one ([oursBelow] the function). With none, the
 * main screen shows: an instance that closed would close the app (#194). Some phones start an app
 * from the launcher with another app's activity at the root of its task.
 */
internal fun mainLaunch(isTaskRoot: Boolean, action: String?, launcher: Boolean, screen: Screen?, oursBelow: Boolean): MainLaunch = when {
    isTaskRoot -> MainLaunch.Main
    screen != null -> MainLaunch.Above(screen)
    !oursBelow -> MainLaunch.Main
    action == Intent.ACTION_MAIN && launcher -> MainLaunch.Duplicate
    action == UsbManager.ACTION_USB_DEVICE_ATTACHED -> MainLaunch.Duplicate
    // Above the trackpad with no screen asked: the trackpad's "XR Buddy app" button, or Back from a
    // trackpad that is the task's root. Back on the main screen closes this instance.
    else -> MainLaunch.Main
}

/**
 * The task of a main screen that is not its root holds another XR Buddy activity, under it: the
 * task's base activity ([basePackage], from `ActivityManager.AppTask`) is one of [ownPackage] and
 * the task has more than one activity. Android counts no activity that is finishing. Null
 * [basePackage]: the task was not found, so nothing is known to be under it.
 */
internal fun oursBelow(basePackage: String?, ownPackage: String, activities: Int): Boolean =
    basePackage == ownPackage && activities > 1

/**
 * An instance above the trackpad that starts from [current] is asked for [asked]: the screen it
 * starts from now, or null when nothing changes (no screen asked, or the one it has: its pages
 * stay as they are).
 */
internal fun aboveSwap(current: Screen?, asked: Screen?): Screen? = asked?.takeIf { current != null && it != current }

/** The screen [extra] ([MainActivity.EXTRA_SCREEN]) asks for, or null. */
internal fun screenOf(extra: String?): Screen? = when (extra) {
    MainActivity.SCREEN_SBS -> Screen.Sbs
    MainActivity.SCREEN_SPACE_CALIBRATE -> Screen.SpaceCalibrate
    MainActivity.SCREEN_SPACE_SETTINGS -> Screen.SpaceSettings
    // Diag `tour:show` opens a screen by its tour's key (#122).
    else -> extra?.let { key -> Screen.entries.firstOrNull { tourOf(it)?.key == key } }
}
