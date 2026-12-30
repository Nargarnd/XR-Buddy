package dev.nargarnd.xrbuddy.glasses

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import dev.nargarnd.xrbuddy.text.us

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
        lines += "uvc info: controls on interface ${e.vcInterface}: camera terminal ${e.camera} (bmControls 0x%x), processing unit ${e.processing} (bmControls 0x%x)".us(e.cameraControls, e.processingControls)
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

    /** The camera's gain control: where it is, and its range. */
    class Gain(val entity: Int, val vcInterface: Int, val min: Int, val max: Int) {
        /** The control value for [share] of the range (0..1). */
        fun value(share: Float): Int = min + Math.round((max - min).coerceAtLeast(0) * share.coerceIn(0f, 1f))
    }

    /** What [applySmooth] did: a log line, and the gain control when the caller may drive it ([nextGainShare]). */
    class Smooth(val log: String, val gain: Gain?)

    /**
     * The share of the gain range to use next, from the picture's mean luma (0..255) at the share
     * in use [now]. While the camera keeps its frame rate, its exposure stops at one frame interval,
     * and the gain makes up for it: as much as brings the picture to [TARGET_LUMA], the brightness the
     * camera's own auto-exposure holds in good light, and never more than [SMOOTH_GAIN], which is what
     * its own longest exposure (60 ms) gives. In good light that is no gain at all: gain there only
     * makes the picture brighter than the camera's own, and brighter pictures lose more packets on
     * USB. A picture within 10 % of the target keeps its gain. Pure.
     */
    fun nextGainShare(luma: Float, now: Float): Float {
        if (luma <= 0f || Math.abs(luma - TARGET_LUMA) <= TARGET_LUMA * 0.1f) return now
        // The gain multiplies the picture: about 1 + GAIN_FACTOR x share (1.72 at 0.26, 2.5 at 0.5, 4.1 at 1).
        val withoutGain = luma / (1f + GAIN_FACTOR * now)
        return ((TARGET_LUMA / withoutGain - 1f) / GAIN_FACTOR).coerceIn(0f, SMOOTH_GAIN)
    }

    /**
     * [smooth]: the camera keeps the agreed frame rate (auto-exposure priority 0), and its gain
     * starts at [SMOOTH_GAIN] of its range; the caller then moves it with [nextGainShare] and
     * [setGain]. Else the camera is put back to its own behaviour (priority 1: it may lower the frame
     * rate to expose longer; default gain). The camera keeps these controls after the stream stops,
     * so both cases are written.
     *
     * Measured on the Beast's camera (0C45:6368). In a lit room: 17 fps on its own (frames a steady
     * 60 ms apart, mean luma 22.9 of 255); with priority 0, 30 fps and luma 12.9; with gain 26 of
     * 0-100 as well, 30 fps and luma 22.2. In a bright scene the camera gives 30 fps on its own at
     * luma 80, and a gain of 26 takes that to 104-114.
     */
    fun applySmooth(device: UsbDevice, conn: UsbDeviceConnection, smooth: Boolean): Smooth {
        val e = conn.rawDescriptors?.let { parse(it).entities }
        fun offers(c: Control) = e != null && (if (c.onCamera) e.camera else e.processing) >= 0 &&
            ((if (c.onCamera) e.cameraControls else e.processingControls) shr c.bit) and 1 == 1
        if (e == null || !offers(Control.AePriority)) return Smooth("Camera: no auto-exposure priority control; the camera sets its own frame rate", null)
        claim(device, conn, e.vcInterface)
        if (!put(conn, Control.AePriority, e.camera, e.vcInterface, if (smooth) 0 else 1)) {
            return Smooth("Camera: the auto-exposure priority was refused; the camera sets its own frame rate", null)
        }
        fun ask(request: Int) = get(conn, request, Control.Gain, e.processing, e.vcInterface)
        val min = if (offers(Control.Gain)) ask(GET_MIN) else null
        val max = if (offers(Control.Gain)) ask(GET_MAX) else null
        val gain = if (min != null && max != null && max > min) Gain(e.processing, e.vcInterface, min, max) else null
        if (!smooth) {
            val own = if (gain != null) ask(GET_DEF) ?: min else null
            val set = own != null && put(conn, Control.Gain, e.processing, e.vcInterface, own)
            return Smooth("Camera: the camera sets its own frame rate (it may lower it to expose longer)" + if (set) ", gain $own of $min-$max" else "", null)
        }
        val started = gain != null && setGain(conn, gain, SMOOTH_GAIN)
        return Smooth(
            "Camera: smoother picture: the camera keeps its frame rate" +
                if (started) ", gain ${gain!!.value(SMOOTH_GAIN)} of $min-$max to start with" else " (no gain control: the picture is darker in dim light)",
            gain.takeIf { started },
        )
    }

    /** Sets the gain to [share] of its range; false if the camera refused. */
    fun setGain(conn: UsbDeviceConnection, gain: Gain, share: Float): Boolean =
        put(conn, Control.Gain, gain.entity, gain.vcInterface, gain.value(share))

    private fun put(conn: UsbDeviceConnection, c: Control, entity: Int, vcInterface: Int, value: Int): Boolean {
        val data = ByteArray(c.length) { (value shr (8 * it)).toByte() }
        return conn.controlTransfer(0x21, SET_CUR, c.selector shl 8, (entity shl 8) or vcInterface, data, data.size, 500) == data.size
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

    /** Share of the gain range that brings the picture at 30 fps back to its brightness at the camera's own 17 fps: the most [nextGainShare] gives. */
    const val SMOOTH_GAIN = 0.26f
    /** Mean luma (0..255) the camera's auto-exposure holds in good light, with no gain. */
    const val TARGET_LUMA = 80f
    /** How much the whole gain range multiplies the picture's brightness, less one. */
    const val GAIN_FACTOR = 3.1f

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
