package dev.nargarnd.xrbuddy.glasses

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import androidx.annotation.Keep
import dev.nargarnd.xrbuddy.text.us
import java.util.concurrent.ConcurrentHashMap

/**
 * MJPEG from a UVC camera (the Beast's pass-through camera, 0C45:6368) with no third-party or
 * proprietary code. Negotiation runs here over Android's USB API: the descriptors pick the MJPEG
 * format and the frame size, probe/commit sets the frame rate, and the alternate setting gives
 * enough isochronous bandwidth. The isochronous transfers themselves, which Android's Java API
 * cannot do, run in libuvc_capture (usbfs on the connection's file descriptor).
 */
class UvcCapture(private val log: (String) -> Unit) {

    /**
     * One complete JPEG, its size, the host time it arrived (ns), and whether data was lost on USB
     * while it was put together ([lost]: some of those frames are whole all the same).
     */
    var onFrame: ((jpeg: ByteArray, width: Int, height: Int, timestamp: Long, lost: Boolean, lossAt: Int) -> Unit)? = null

    private var handle = 0L
    private var connection: UsbDeviceConnection? = null
    private var streaming: UsbInterface? = null
    private var zeroBandwidth: UsbInterface? = null
    private var width = 0
    private var height = 0

    private class Frame(val index: Int, val width: Int, val height: Int, val defaultInterval: Int, val intervals: List<Int>)
    private class Format(val index: Int, val frames: MutableList<Frame> = mutableListOf())

    /** Starts streaming [wantWidth]x[wantHeight] at [wantFps] (or the nearest the camera offers). Returns 0 or a negative error. */
    fun start(device: UsbDevice, conn: UsbDeviceConnection, wantWidth: Int = 1920, wantHeight: Int = 1080, wantFps: Int = 30): Int {
        if (!loaded) { log("uvc: native capture library missing"); return -1 }
        val raw = conn.rawDescriptors ?: return -2
        // ---- descriptors: UVC version, the streaming interface and its MJPEG format ----
        var bcdUvc = 0x0100
        var vsInterface = -1
        var mjpeg: Format? = null
        var curIf = -1
        var curSub = -1
        var i = 0
        while (i + 2 <= raw.size) {
            val len = raw[i].u()
            if (len < 2 || i + len > raw.size) break
            val type = raw[i + 1].u()
            if (type == 0x04 && len >= 9) { curIf = raw[i + 2].u(); curSub = raw[i + 6].u() }
            if (type == 0x24 && len >= 3) {
                val sub = raw[i + 2].u()
                if (curSub == 1 && sub == 0x01 && len >= 5) bcdUvc = raw.u16(i + 3)
                if (curSub == 2) {
                    vsInterface = curIf
                    if (sub == 0x06 && len >= 4) mjpeg = Format(raw[i + 3].u())
                    if (sub == 0x07 && len >= 26 && mjpeg != null) {
                        val n = raw[i + 25].u()
                        val intervals = if (n > 0) (0 until n).mapNotNull { k -> (i + 26 + 4 * k).takeIf { it + 4 <= i + len }?.let { raw.u32(it) } } else emptyList()
                        mjpeg.frames += Frame(raw[i + 3].u(), raw.u16(i + 5), raw.u16(i + 7), raw.u32(i + 21), intervals)
                    }
                }
            }
            i += len
        }
        val format = mjpeg ?: run { log("uvc: no MJPEG format"); return -3 }
        val frame = format.frames.firstOrNull { it.width == wantWidth && it.height == wantHeight }
            ?: format.frames.maxByOrNull { it.width * it.height } ?: return -3
        val wanted = 10_000_000 / wantFps
        val interval = frame.intervals.minByOrNull { kotlin.math.abs(it - wanted) } ?: frame.defaultInterval

        // ---- interfaces: claim streaming (kernel driver detached), keep alt 0 for the stop ----
        val alts = (0 until device.interfaceCount).map { device.getInterface(it) }.filter { it.id == vsInterface }
        val alt0 = alts.firstOrNull { it.alternateSetting == 0 } ?: return -4
        if (!conn.claimInterface(alt0, true)) { log("uvc: claimInterface($vsInterface) failed"); return -4 }
        conn.setInterface(alt0)
        connection = conn; zeroBandwidth = alt0

        // ---- probe / commit ----
        val probeLen = when { bcdUvc >= 0x0150 -> 48; bcdUvc >= 0x0110 -> 34; else -> 26 }
        val probe = ByteArray(probeLen)
        probe.put16(0, 1) // bmHint: keep the frame interval
        probe[2] = format.index.toByte()
        probe[3] = frame.index.toByte()
        probe.put32(4, interval)
        if (ctrl(conn, SET_CUR, PROBE, vsInterface, probe) < 0) { log("uvc: probe SET_CUR failed"); stop(); return -5 }
        val agreed = ByteArray(probeLen)
        if (ctrl(conn, GET_CUR, PROBE, vsInterface, agreed) < 0) { log("uvc: probe GET_CUR failed"); stop(); return -5 }
        if (ctrl(conn, SET_CUR, COMMIT, vsInterface, agreed) < 0) { log("uvc: commit failed"); stop(); return -5 }
        val payload = agreed.u32(22)

        // ---- bandwidth: the smallest alternate setting that carries one payload per microframe ----
        fun ep(itf: UsbInterface): UsbEndpoint? = (0 until itf.endpointCount).map { itf.getEndpoint(it) }
            .firstOrNull { it.type == UsbConstants.USB_ENDPOINT_XFER_ISOC && it.direction == UsbConstants.USB_DIR_IN }
        val candidates = alts.mapNotNull { a -> ep(a)?.let { a to it } }.sortedBy { effective(it.second.maxPacketSize) }
        val (alt, endpoint) = candidates.firstOrNull { effective(it.second.maxPacketSize) >= payload }
            ?: candidates.lastOrNull() ?: run { log("uvc: no isochronous endpoint"); stop(); return -6 }
        if (!conn.setInterface(alt)) { log("uvc: setInterface(alt ${alt.alternateSetting}) failed"); stop(); return -6 }
        streaming = alt
        width = frame.width; height = frame.height
        val packet = effective(endpoint.maxPacketSize)

        handle = nativeStart(conn.fileDescriptor, endpoint.address, packet, PACKETS_PER_URB, URBS)
        if (handle == 0L) { log("uvc: native start failed"); stop(); return -7 }
        captures[handle] = this
        log("uvc: MJPEG ${frame.width}x${frame.height} @${10_000_000 / agreed.u32(4).coerceAtLeast(1)} fps, UVC %x.%02x, alt ${alt.alternateSetting} (${packet} B/µframe for ${payload} B)".us(bcdUvc shr 8, bcdUvc and 0xff))
        return 0
    }

    fun stop() {
        if (handle != 0L) {
            captures.remove(handle)
            nativeStop(handle)
            handle = 0L
        }
        val conn = connection ?: return
        zeroBandwidth?.let { conn.setInterface(it); conn.releaseInterface(it) }
        connection = null; streaming = null; zeroBandwidth = null
    }

    /**
     * Frames the capture dropped since the start, before they reached [onFrame]: the camera marked
     * them as broken, or they did not start as a JPEG (their first packet was lost).
     */
    @Volatile var dropped = 0
        private set

    private fun deliver(jpeg: ByteArray, lost: Boolean, droppedSoFar: Int, lossAt: Int) {
        dropped = droppedSoFar
        onFrame?.invoke(jpeg, width, height, System.nanoTime(), lost, lossAt)
    }

    companion object {
        private val loaded = runCatching { System.loadLibrary("uvc_capture") }.isSuccess
        private val captures = ConcurrentHashMap<Long, UvcCapture>()
        private const val SET_CUR = 0x01
        private const val GET_CUR = 0x81
        private const val PROBE = 0x0100
        private const val COMMIT = 0x0200
        private const val PACKETS_PER_URB = 8
        private const val URBS = 16

        /** Called by libuvc_capture's thread with one complete frame; [lost]: data was lost on USB meanwhile; [dropped]: frames it dropped so far. */
        @JvmStatic
        @Keep
        fun onNativeFrame(handle: Long, jpeg: ByteArray, lost: Boolean, dropped: Int, lossAt: Int) {
            captures[handle]?.deliver(jpeg, lost, dropped, lossAt)
        }

        @JvmStatic private external fun nativeStart(fd: Int, endpoint: Int, packetSize: Int, packetsPerUrb: Int, urbs: Int): Long
        @JvmStatic private external fun nativeStop(handle: Long)

        /** wMaxPacketSize with its high-bandwidth multiplier (bits 11-12) applied. */
        private fun effective(mps: Int) = (mps and 0x7ff) * (1 + ((mps shr 11) and 3))

        private fun ctrl(conn: UsbDeviceConnection, request: Int, selector: Int, itf: Int, data: ByteArray): Int {
            val type = if (request and 0x80 != 0) 0xA1 else 0x21
            return conn.controlTransfer(type, request, selector, itf, data, data.size, 1_000)
        }

        private fun Byte.u() = toInt() and 0xff
        private fun ByteArray.u16(o: Int) = this[o].u() or (this[o + 1].u() shl 8)
        private fun ByteArray.u32(o: Int) = u16(o) or (u16(o + 2) shl 16)
        private fun ByteArray.put16(o: Int, v: Int) { this[o] = v.toByte(); this[o + 1] = (v shr 8).toByte() }
        private fun ByteArray.put32(o: Int, v: Int) { put16(o, v); put16(o + 2, v shr 16) }
    }
}
