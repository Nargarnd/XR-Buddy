package dev.nargarnd.xrbuddy.ui

import android.app.Activity
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Bundle
import dev.nargarnd.xrbuddy.XrBuddyApp

/**
 * Where Android sends the USB attach of VITURE glasses. It has no window and a task of its own.
 * With no session it opens the main screen, as the attach always did ([MainActivity]). While a
 * session runs ([dev.nargarnd.xrbuddy.session.SessionManager.quietUsbAttach]) it only gives the
 * glasses to the controller: some phones enumerate the USB link again at each display re-plug, and
 * the main screen must not come over what the phone shows each time (#193).
 */
class UsbAttachActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = XrBuddyApp.from(this)
        val device = intent?.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED && app.session.quietUsbAttach()) {
            app.log.log("USB attached during a session: ${device?.productName} (pid 0x${device?.productId?.toString(16)}); main screen not opened")
            device?.let { app.viture?.connect(it) }
        } else {
            startActivity(Intent(intent).setClass(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        finish()
    }
}
