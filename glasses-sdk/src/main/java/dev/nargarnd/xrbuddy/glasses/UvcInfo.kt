package dev.nargarnd.xrbuddy.glasses

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection

/**
 * What a UVC camera offers (formats, frame sizes, frame rates) and its exposure controls, read from
 * its descriptors and with UVC control requests. For the diag checks `camera:info` and `camera:set`:
 * the Beast's camera gives about 17 fps where 30 was agreed, and its exposure decides that.
 */
object UvcInfo {
    /** One frame size of a format; [intervals] in 100 ns units (333 333 = 30 fps), shortest first. */
    class FrameSize(val width: Int, val height: Int, val intervals: List<Int>, val continuous: Boolean) {
        override fun toString() = "${width}x$height @" + if (continuous) {
            "${fps(intervals.last())}-${fps(intervals.first())} fps"
        } else intervals.joinToString("/") { fps(it) } + " fps"
    }

    class Format(val kind: String, val frames: MutableList<FrameSize> = mutableListOf())

    /** Where the controls are: the VideoControl interface, the camera terminal and the processing unit, each with its bmControls. */
    class Entities(val vcInterface: Int, val camera: Int, val cameraControls: Int, val processing: Int, val processingControls: Int)

    class Description(val formats: List<Format>, val entities: Entities?)

    /**
     * A control this reads and writes. [onCamera]: on the camera terminal, else on the processing
     * unit; [bit]: its bit in that entity's bmControls; [length] in bytes, little endian.
     */
    enum class Control(val key: String, val onCamera: Boolean, val selector: Int, val length: Int, val bit: Int, val what: String) {
        AeMode("ae-mode", true, 0x02, 1, 1, "1 manual, 2 auto, 4 shutter priority, 8 aperture priority"),
        AePriority("ae-priority", true, 0x03, 1, 2, "0 keeps the frame rate, 1 may lower it for exposure"),
        Exposure("exposure", true, 0x04, 4, 3, "exposure time in 0.1 ms"),
        Gain("gain", false, 0x04, 2, 9, "gain"),
        PowerLine("power-line", false, 0x05, 1, 10, "0 off, 1 50 Hz, 2 60 Hz, 3 auto"),
        Brightness("brightness", false, 0x02, 2, 0, "brightness"),
        Backlight("backlight", false, 0x01, 2, 8, "backlight compensation"),
    }

    private fun fps(interval: Int) = if (interval <= 0) "?" else String.format(java.util.Locale.US, "%.2f", 10_000_000.0 / interval).removeSuffix(".00")

    /** The formats and the control entities in the configuration descriptors [raw]. Pure. */
    fun parse(raw: ByteArray): Description {
        val formats = ArrayList<Format>()
        var vc = -1; var camera = -1; var cameraControls = 0; var processing = -1; var processingControls = 0
        var curIf = -1; var curSub = -1
        var i = 0
        while (i + 2 <= raw.size) {
            val len = raw[i].u()
            if (len < 2 || i + len > raw.size) break
            val type = raw[i + 1].u()
            if (type == 0x04 && len >= 9) { curIf = raw[i + 2].u(); curSub = if (raw[i + 5].u() == 0x0E) raw[i + 6].u() else -1 }
            if (type == 0x24 && len >= 3) {
                val sub = raw[i + 2].u()
                if (curSub == 1) {
                    vc = curIf
                    // Input terminal of type camera (0x0201): bControlSize at 14, bmControls from 15.
                    if (sub == 0x02 && len >= 15 && raw.u16(i + 4) == 0x0201) {
                        camera = raw[i + 3].u()
                        cameraControls = bits(raw, i + 15, minOf(raw[i + 14].u(), len - 15))
                    }
                    // Processing unit: bControlSize at 7, bmControls from 8.
                    if (sub == 0x05 && len >= 8) {
                        processing = raw[i + 3].u()
                        processingControls = bits(raw, i + 8, minOf(raw[i + 7].u(), len - 8))
                    }
                }
                if (curSub == 2) when (sub) {
                    0x04 -> formats += Format("uncompressed " + fourcc(raw, i + 5, len))
                    0x06 -> formats += Format("MJPEG")
                    0x10 -> formats += Format("frame-based " + fourcc(raw, i + 5, len))
                    // Uncompressed and MJPEG frames share a layout; frame-based ones have no buffer size.
                    0x05, 0x07 -> if (len >= 26) formats.lastOrNull()?.frames?.add(frame(raw, i, len, 25))
                    0x11 -> if (len >= 26) formats.lastOrNull()?.frames?.add(frame(raw, i, len, 21))
                }
            }
            i += len
        }
        return Description(formats, if (vc >= 0 && (camera >= 0 || processing >= 0)) Entities(vc, camera, cameraControls, processing, processingControls) else null)
    }

    /** A frame descriptor at [i]: width at 5, height at 7, bFrameIntervalType at [typeAt], intervals from 26. */
    private fun frame(raw: ByteArray, i: Int, len: Int, typeAt: Int): FrameSize {
        val n = raw[i + typeAt].u()
        fun at(k: Int) = (i + 26 + 4 * k).takeIf { it + 4 <= i + len }?.let { raw.u32(it) }
        // 0: a range (min, max, step); else that many discrete intervals.
        val intervals = if (n == 0) listOfNotNull(at(0), at(1)) else (0 until n).mapNotNull { at(it) }
        return FrameSize(raw.u16(i + 5), raw.u16(i + 7), intervals.sorted(), continuous = n == 0)
    }

    private fun bits(raw: ByteArray, at: Int, size: Int): Int {
        var v = 0
        for (k in 0 until minOf(size, 4)) v = v or (raw[at + k].u() shl (8 * k))
        return v
    }

    /** The first four bytes of a format GUID as text (YUY2, NV12, H264...). */
    private fun fourcc(raw: ByteArray, at: Int, len: Int): String =
        if (len < 9) "?" else String(raw, at, 4, Charsets.US_ASCII).filter { it in ' '..'~' }

    /** Log lines: what the camera offers, and each control's current value with its range. */
    fun report(device: UsbDevice, conn: UsbDeviceConnection): List<String> {
        val raw = conn.rawDescriptors ?: return listOf("uvc info: no descriptors")
        val d = parse(raw)
        val lines = ArrayList<String>()
        for (f in d.formats) lines += "uvc info: ${f.kind}: " + f.frames.joinToString("; ")
        val e = d.entities ?: return lines + "uvc info: no camera terminal or processing unit"
        claim(device, conn, e.vcInterface)
        lines += "uvc info: controls on interface ${e.vcInterface}: camera terminal ${e.camera} (bmControls 0x%x), processing unit ${e.processing} (bmControls 0x%x)".format(e.cameraControls, e.processingControls)
        for (c in Control.entries) {
            val entity = if (c.onCamera) e.camera else e.processing
            val offered = entity >= 0 && ((if (c.onCamera) e.cameraControls else e.processingControls) shr c.bit) and 1 == 1
            if (!offered) { lines += "uvc info: ${c.key}: not offered"; continue }
            fun ask(request: Int) = get(conn, request, c, entity, e.vcInterface)?.toString() ?: "-"
            lines += "uvc info: ${c.key} = ${ask(GET_CUR)} (min ${ask(GET_MIN)}, max ${ask(GET_MAX)}, step ${ask(GET_RES)}, default ${ask(GET_DEF)}; ${c.what})"
        }
        return lines
    }

    /** Sets [control] to [value]; returns a log line with what the camera then reports. */
    fun set(device: UsbDevice, conn: UsbDeviceConnection, control: Control, value: Int): String {
        val e = conn.rawDescriptors?.let { parse(it).entities } ?: return "uvc set: no control entities"
        val entity = if (control.onCamera) e.camera else e.processing
        if (entity < 0) return "uvc set: ${control.key}: no such entity"
        claim(device, conn, e.vcInterface)
        val data = ByteArray(control.length) { (value shr (8 * it)).toByte() }
        val rc = conn.controlTransfer(0x21, SET_CUR, control.selector shl 8, (entity shl 8) or e.vcInterface, data, data.size, 500)
        return "uvc set: ${control.key} = $value -> ${if (rc == data.size) "ok" else "refused ($rc)"}, now ${get(conn, GET_CUR, control, entity, e.vcInterface) ?: "-"}"
    }

    /** usbfs sends a request to an interface only when it is claimed; a kernel driver on it is detached. */
    private fun claim(device: UsbDevice, conn: UsbDeviceConnection, vcInterface: Int) {
        (0 until device.interfaceCount).map { device.getInterface(it) }.firstOrNull { it.id == vcInterface }?.let { conn.claimInterface(it, true) }
    }

    private fun get(conn: UsbDeviceConnection, request: Int, c: Control, entity: Int, vcInterface: Int): Int? {
        val b = ByteArray(c.length)
        val n = conn.controlTransfer(0xA1, request, c.selector shl 8, (entity shl 8) or vcInterface, b, b.size, 500)
        if (n != b.size) return null
        var v = 0
        for (k in b.indices) v = v or (b[k].u() shl (8 * k))
        // Two-byte values are signed (brightness can be negative).
        return if (c.length == 2) v.toShort().toInt() else v
    }

    private const val SET_CUR = 0x01
    private const val GET_CUR = 0x81
    private const val GET_MIN = 0x82
    private const val GET_MAX = 0x83
    private const val GET_RES = 0x84
    private const val GET_DEF = 0x87

    private fun Byte.u() = toInt() and 0xff
    private fun ByteArray.u16(o: Int) = this[o].u() or (this[o + 1].u() shl 8)
    private fun ByteArray.u32(o: Int) = u16(o) or (u16(o + 2) shl 16)
}
