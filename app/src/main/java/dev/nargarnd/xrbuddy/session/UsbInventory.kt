package dev.nargarnd.xrbuddy.session

import android.content.Context
import android.hardware.usb.UsbManager
import dev.nargarnd.xrbuddy.glasses.Viture
import dev.nargarnd.xrbuddy.text.us

/** Lists the USB devices Android sees; answers whether the Beast exposes its pass-through camera (UVC 0C45:6368). */
object UsbInventory {
    fun describe(context: Context): String {
        val usb = context.getSystemService(UsbManager::class.java)
        val devices = usb.deviceList.values
        if (devices.isEmpty()) return "USB devices: none"
        val lines = devices.map { d ->
            val ifaces = (0 until d.interfaceCount).joinToString(",") { i ->
                val itf = d.getInterface(i)
                "${itf.interfaceClass}/${itf.interfaceSubclass}"
            }
            val tag = when {
                d.vendorId == Viture.VENDOR_ID -> " [VITURE control]"
                d.vendorId == Viture.CAMERA_VID && d.productId == Viture.BEAST_CAMERA_PID -> " [BEAST CAMERA present]"
                else -> ""
            }
            "  %04x:%04x %s (%s) classes=%s%s".us(d.vendorId, d.productId, d.productName ?: "?", d.deviceName, ifaces, tag)
        }
        val camera = devices.any { it.vendorId == Viture.CAMERA_VID && it.productId == Viture.BEAST_CAMERA_PID }
        return "USB devices (${devices.size}); Beast camera ${if (camera) "PRESENT" else "absent"}:\n" + lines.joinToString("\n")
    }

    /** Every interface and alternate setting of one device with its endpoints (diag `usb:<vid>:<pid>`). */
    fun endpoints(context: Context, vid: Int, pid: Int): String {
        val d = context.getSystemService(UsbManager::class.java).deviceList.values
            .firstOrNull { it.vendorId == vid && it.productId == pid } ?: return "USB %04x:%04x not found".us(vid, pid)
        val types = mapOf(0 to "ctrl", 1 to "iso", 2 to "bulk", 3 to "int")
        return "USB %04x:%04x %s:\n".us(vid, pid, d.productName) + (0 until d.interfaceCount).joinToString("\n") { i ->
            val itf = d.getInterface(i)
            val eps = (0 until itf.endpointCount).joinToString(" ") { e ->
                val ep = itf.getEndpoint(e)
                "0x%02x/%s/%d/i%d".us(ep.address, types[ep.type], ep.maxPacketSize, ep.interval)
            }
            "  if${itf.id} alt${itf.alternateSetting} class ${itf.interfaceClass}/${itf.interfaceSubclass} $eps"
        }
    }
}
