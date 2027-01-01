package dev.nargarnd.xrbuddy.session

import dev.nargarnd.xrbuddy.glasses.ImuAxes
import dev.nargarnd.xrbuddy.glasses.ImuSink
import dev.nargarnd.xrbuddy.space.tracking.HeadTracker
import java.net.Inet4Address
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** One local wired address. Retain it even if the route check ruled out all its peers. */
internal class OneXrLink<N>(
    val network: N,
    private val iface: String,
    private val local: InetAddress,
    private val prefix: Int,
    direct: (InetAddress) -> Boolean,
) {
    private val candidates: List<InetAddress> = OneXrStream.peers(local, prefix)
    private val peers: List<InetAddress> = candidates.filter { direct(it) }

    companion object {
        /** Only the confirmed 1S dual-CDC layout may resolve an ambiguous set of links. */
        fun <N> routes(links: List<OneXrLink<N>>, dual1s: () -> Boolean): List<Pair<N, InetAddress>> {
            val eligible = links.filter { it.candidates.isNotEmpty() }
            eligible.singleOrNull()?.let { link -> return link.peers.map { link.network to it } }
            if (eligible.size != 2 || eligible.any { it.prefix != 24 || it.peers.size != 1 }) return emptyList()
            val ncm = eligible.singleOrNull { it.local.hostAddress == "169.254.2.10" } ?: return emptyList()
            val ecm = eligible.singleOrNull { it.local.hostAddress == "169.254.1.10" } ?: return emptyList()
            if (ncm.network == ecm.network || ncm.iface == ecm.iface || !dual1s()) return emptyList()
            // The 1S exposes both at once. Use NCM only, even if it does not answer.
            return listOf(ncm.network to ncm.peers.single())
        }
    }
}

// Adapted from Skarian/one-xr (c7b0004), OneXrReportMessageParser.kt and Models.kt.
// Copyright (c) 2026 Neil Skaria, MIT. See assets/licenses/one-xr.txt.
// Fixed storage on the sensor thread. A frame may span reads or share a read with many others.
internal class OneXrStream(hz: Int, private val axes: ImuAxes, private val sink: ImuSink) {
    private val frame = ByteBuffer.allocate(134).order(ByteOrder.LITTLE_ENDIAN)
    private val bytes = frame.array()
    private var used = 0
    private val period = 1_000_000_000L / hz.coerceIn(1, 500)
    private var next = 0L
    private var last = 0L
    var samples = 0L
        private set
    var receivedBytes = 0L
        private set
    var frames = 0L
        private set
    var imuFrames = 0L
        private set

    fun append(chunk: ByteArray, size: Int, arrivedNs: Long) {
        require(size in 0..chunk.size)
        receivedBytes += size
        for (i in 0 until size) {
            val b = chunk[i]
            val magic = b == 0x28.toByte() || b == 0x27.toByte()
            // Both 28 36 and 27 36, then a big-endian length of 128. An invalid prefix
            // can overlap a new frame by one byte (including a split across TCP reads).
            val valid = when (used) {
                0 -> magic
                1 -> b == 0x36.toByte()
                in 2..4 -> b == 0.toByte()
                5 -> b == 0x80.toByte()
                else -> true
            }
            if (!valid) {
                used = if (magic) 1 else 0
                continue
            }
            bytes[used++] = b
            if (used == bytes.size) {
                used = 0
                frames++
                if (frame.getInt(6 + 0x18) == 0x0b) {
                    imuFrames++
                    emit(arrivedNs)
                }
            }
        }
    }

    private fun emit(arrivedNs: Long) {
        val t = frame.getLong(6 + 0x08)
        if (t <= 0 || t > Long.MAX_VALUE - period) return
        val gx = frame.getFloat(6 + 0x1c)
        val gy = frame.getFloat(6 + 0x20)
        val gz = frame.getFloat(6 + 0x24)
        val ax = frame.getFloat(6 + 0x28)
        val ay = frame.getFloat(6 + 0x2c)
        val az = frame.getFloat(6 + 0x30)
        val temp = frame.getFloat(6 + 0x40)
        if (!temp.isFinite() || !(abs(gx) <= 40 && abs(gy) <= 40 && abs(gz) <= 40 &&
                abs(ax) <= 200 && abs(ay) <= 200 && abs(az) <= 200)) return
        // The tracker resets its clock fit when a device reboots. Don't let the old
        // sampling phase suppress that first valid report on the new time base.
        if (t <= last) {
            if (last - t < HeadTracker.RESTART_NS) return
            next = 0L
        }
        // Keep a fixed phase: consecutive reports are about 1 ms apart with clock jitter.
        if (t < next) return
        next = if (next == 0L || t - next >= period) t + period else next + period
        last = t
        samples++
        // Raw gyro in rad/s and specific force in m/s². XR Buddy fuses both in the same
        // right-handed frame. Do not apply one-xr's Euler filter or its separate pitch remap.
        sink.onSample(t, axes.x(gx, gy, gz), axes.y(gx, gy, gz), axes.z(gx, gy, gz),
            axes.x(ax, ay, az), axes.y(ax, ay, az), axes.z(ax, ay, az), temp, 0L, arrivedNs)
    }

    companion object {
        val modelAxes = ImuAxes(1, -2, -3)
        private val name = Regex("""XREAL[ _-]*(?:1|One)[ _-]*S""", RegexOption.IGNORE_CASE)
        fun matches(product: String, display: String) = name.matches(product.trim()) || name.matches(display.trim())

        private val endpoints = listOf(2, 1).map {
            InetAddress.getByAddress(byteArrayOf(169.toByte(), 254.toByte(), it.toByte(), 1))
        }

        // A link-local /16 can assign the phone an address outside the glasses' /24.
        // Prefer the matching /24 if present, otherwise try the NCM endpoint first.
        fun peers(local: InetAddress, prefix: Int): List<InetAddress> {
            if (local !is Inet4Address || !local.isLinkLocalAddress || prefix !in 16..30) return emptyList()
            val ip = ByteBuffer.wrap(local.address).int
            val hostMask = (1 shl (32 - prefix)) - 1
            val host = ip and hostMask
            if (host == 0 || host == hostMask || local in endpoints) return emptyList()
            return endpoints.filter { (ip xor ByteBuffer.wrap(it.address).int) and hostMask.inv() == 0 }
                .sortedByDescending { it.address[2] == local.address[2] }
        }
    }
}
