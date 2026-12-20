package dev.nargarnd.xrbuddy.ui

import android.content.Intent
import android.hardware.usb.UsbManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MainLaunchTest {
    private val main = Intent.ACTION_MAIN
    private val usb = UsbManager.ACTION_USB_DEVICE_ATTACHED

    @Test fun `the task's first activity is the main screen, whatever started it`() {
        assertEquals(MainLaunch.Main, mainLaunch(isTaskRoot = true, action = main, launcher = true, screen = null))
        assertEquals(MainLaunch.Main, mainLaunch(isTaskRoot = true, action = usb, launcher = false, screen = null))
        assertEquals(MainLaunch.Main, mainLaunch(isTaskRoot = true, action = null, launcher = false, screen = Screen.Sbs))
    }

    @Test fun `a screen asked from the trackpad opens above it`() {
        assertEquals(MainLaunch.Above(Screen.SpaceCalibrate), mainLaunch(false, null, false, Screen.SpaceCalibrate))
        assertEquals(MainLaunch.Above(Screen.Sbs), mainLaunch(false, null, false, Screen.Sbs))
    }

    @Test fun `the launcher icon or a USB attach into the running task closes the new instance`() {
        assertEquals(MainLaunch.Duplicate, mainLaunch(false, main, launcher = true, screen = null))
        assertEquals(MainLaunch.Duplicate, mainLaunch(false, usb, launcher = false, screen = null))
    }

    @Test fun `the XR Buddy app button opens the main screen above the trackpad`() {
        assertEquals(MainLaunch.Main, mainLaunch(false, null, false, null))
        assertEquals(MainLaunch.Main, mainLaunch(false, main, launcher = false, screen = null))
    }

    @Test fun `a screen above the trackpad takes a request for another screen, and keeps its pages for its own`() {
        // The calibration (the trackpad's suggestion) shows, and the settings are asked for (diag): they replace it.
        assertEquals(Screen.SpaceSettings, aboveSwap(Screen.SpaceCalibrate, Screen.SpaceSettings))
        // The settings show (or the calibration opened from them): asked again, nothing changes.
        assertNull(aboveSwap(Screen.SpaceSettings, Screen.SpaceSettings))
        // A launcher or USB intent asks for no screen.
        assertNull(aboveSwap(Screen.SpaceSettings, null))
        // The main instance has no first screen: its requests go the usual way.
        assertNull(aboveSwap(null, Screen.SpaceSettings))
    }

    @Test fun `the screen extras`() {
        assertEquals(Screen.Sbs, screenOf(MainActivity.SCREEN_SBS))
        assertEquals(Screen.SpaceCalibrate, screenOf(MainActivity.SCREEN_SPACE_CALIBRATE))
        // The XR Space trackpad's settings button (#133): the page opens above the trackpad, and Back returns to it.
        assertEquals(Screen.SpaceSettings, screenOf(MainActivity.SCREEN_SPACE_SETTINGS))
        assertEquals(MainLaunch.Above(Screen.SpaceSettings), mainLaunch(isTaskRoot = false, action = null, launcher = false, screen = screenOf(MainActivity.SCREEN_SPACE_SETTINGS)))
        assertNull(screenOf(null))
        assertNull(screenOf("nothing"))
    }
}
