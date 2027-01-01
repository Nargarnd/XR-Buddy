package dev.nargarnd.xrbuddy.session

import dev.nargarnd.xrbuddy.glasses.ImuSink
import dev.nargarnd.xrbuddy.space.render.SpaceCamera
import dev.nargarnd.xrbuddy.space.tracking.FusionAhrs
import dev.nargarnd.xrbuddy.space.tracking.HeadTracker
import dev.nargarnd.xrbuddy.space.tracking.StartCheck
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class OneXrStreamTest {
    private fun frame(t: Long, type: Int = 11, header: Int = 0x28, x: Float = 1f): ByteArray {
        val b = ByteBuffer.allocate(134)
        b.put(header.toByte()).put(0x36).putInt(128).order(ByteOrder.LITTLE_ENDIAN)
        b.putLong(14, t).putInt(30, type)
        b.position(34)
        b.putFloat(x).putFloat(2f).putFloat(3f).putFloat(0f).putFloat(-9.81f).putFloat(0f)
        b.putFloat(70, 32f)
        return b.array()
    }

    @Test fun only1s() {
        assertTrue(OneXrStream.matches("", "XREAL 1S"))
        assertTrue(OneXrStream.matches("xreal one s", "HDMI"))
        for (other in listOf("XREAL Air", "XREAL One Pro", "1S", "XREAL 1S monitor", "XREAL One"))
            assertFalse(OneXrStream.matches(other, "HDMI"))
    }

    @Test fun usbPeersMustBeOnTheAdvertisedLink() {
        fun peers(local: String, prefix: Int) =
            OneXrStream.peers(InetAddress.getByName(local), prefix).map { it.hostAddress }
        val ncm = "169.254.2.1"
        val ecm = "169.254.1.1"
        assertEquals(listOf(ncm), peers("169.254.2.10", 24))
        assertEquals(listOf(ecm), peers("169.254.1.10", 24))
        assertEquals(listOf(ncm, ecm), peers("169.254.88.3", 16))
        assertEquals(listOf(ecm, ncm), peers("169.254.1.10", 16))
        assertEquals(listOf(ncm), peers("169.254.3.10", 23))
        assertEquals(listOf(ncm), peers("169.254.2.2", 30))
        assertTrue(peers("169.254.2.130", 25).isEmpty())
        assertTrue(peers("169.254.2.3", 30).isEmpty())
        for (prefix in listOf(-1, 0, 15, 32, 33)) assertTrue(peers("169.254.2.2", prefix).isEmpty())
        for (bad in listOf("192.168.2.12", "169.254.2.1", "169.254.20.4", "::1", "169.254.2.255"))
            assertTrue(peers(bad, 24).isEmpty())
    }

    private fun link(network: Int, local: String, prefix: Int = 24, iface: String = "eth$network", direct: Boolean = true) =
        OneXrLink(network, iface, InetAddress.getByName(local), prefix) { direct }

    private val ncm = link(0, "169.254.2.10")
    private val ecm = link(1, "169.254.1.10")

    @Test fun theConfirmedDual1sUsesOnlyNcmInEitherOrder() {
        val expected = listOf(0 to InetAddress.getByName("169.254.2.1"))
        assertEquals(expected, OneXrLink.routes(listOf(ecm, ncm)) { true })
        assertEquals(expected, OneXrLink.routes(listOf(ncm, ecm)) { true })
        assertTrue(OneXrLink.routes(listOf(ecm, ncm)) { false }.isEmpty())
    }

    @Test fun twoAddressesMustBeOnDifferentNetworksAndDifferentInterfaces() {
        assertTrue(OneXrLink.routes(listOf(ncm, link(0, "169.254.1.10", iface = "eth1"))) { true }.isEmpty())
        assertTrue(OneXrLink.routes(listOf(ncm, link(1, "169.254.1.10", iface = "eth0"))) { true }.isEmpty())
        assertTrue(OneXrLink.routes(listOf(ncm, link(0, "169.254.2.11"))) { true }.isEmpty())
    }

    @Test fun extraLinksDifferentAddressesAndIndirectRoutesCannotChooseAPeer() {
        for (other in listOf(
            link(1, "169.254.1.11"), link(1, "169.254.1.10", prefix = 23),
            link(1, "169.254.2.10"), link(1, "169.254.1.10", direct = false),
        )) assertTrue(OneXrLink.routes(listOf(ncm, other)) { true }.isEmpty())
        assertTrue(OneXrLink.routes(listOf(ncm, ecm, link(2, "169.254.2.20"))) { true }.isEmpty())
        assertTrue(OneXrLink.routes(listOf(link(0, "169.254.2.10", direct = false), ecm)) { true }.isEmpty())
    }

    @Test fun aSingleLinkKeepsItsOwnPeerOrderWithoutUsbIdentification() {
        fun peers(link: OneXrLink<Int>) = OneXrLink.routes(listOf(link)) { error("not a dual link") }.map { it.second.hostAddress }
        assertEquals(listOf("169.254.2.1"), peers(ncm))
        assertEquals(listOf("169.254.1.1"), peers(ecm))
        assertEquals(listOf("169.254.1.1", "169.254.2.1"), peers(link(1, "169.254.1.10", prefix = 16)))
        assertTrue(peers(link(1, "169.254.1.10", direct = false)).isEmpty())
    }

    @Test fun retryingAnotherEndpointCannotExtendStartupOrWaitForever() {
        val start = OneXrStartup(10_000L)
        val deadline = 10_000L + start.remaining(10_000L)
        assertTrue(deadline < 13_000L - StartCheck.WINDOW_NS / 1_000_000L)
        assertEquals(400, start.connectTimeout(10_000L))
        assertEquals(10_900L, start.firstReadDeadline(10_400L))
        assertEquals(75, start.connectTimeout(deadline - 75))
        assertEquals(deadline, start.firstReadDeadline(deadline - 8))
        assertEquals(0, start.remaining(deadline + 1))
        assertThrows(SocketTimeoutException::class.java) { start.connectTimeout(deadline) }
    }

    @Test fun validClockRestartResetsRateLimitAndTrackerClock() {
        val tracker = HeadTracker(FusionAhrs())
        val decoder = OneXrStream(500, OneXrStream.modelAxes, tracker)
        var arrival = 20_000_000_000L
        fun send(t: Long, x: Float = 0f) {
            arrival += 1_000_000L
            val b = frame(t, x = x)
            decoder.append(b, b.size, arrival)
        }
        val old = 8_000_000_000L
        send(old)
        send(old)
        send(old - HeadTracker.RESTART_NS + 1)
        send(1_000_000L, Float.NaN)
        send(old + 1_000_000L)
        assertEquals(1L, tracker.samples)
        assertEquals(0L, tracker.restarts)
        send(1_000_000L)
        send(2_000_000L)
        send(3_000_000L)
        assertEquals(3L, decoder.samples)
        assertEquals(3L, tracker.samples)
        assertEquals(1L, tracker.restarts)
        assertEquals(0L, tracker.outOfOrder)
        assertEquals(arrival - 3_000_000L, tracker.clockOffsetNs)
    }

    @Test fun fragmentedAndCoalescedReports() {
        val times = mutableListOf<Long>()
        val decoder = OneXrStream(500, OneXrStream.modelAxes, ImuSink { t, gx, gy, gz, _, ay, _, temp, vsync, arrival ->
            times.add(t)
            assertEquals(listOf(1f, -2f, -3f, 9.81f, 32f), listOf(gx, gy, gz, ay, temp))
            assertEquals(0L, vsync)
            assertEquals(42L, arrival)
        })
        val bad = byteArrayOf(0, 0x28, 0x36, 0, 0, 0, 1, 0x27)
        val bytes = bad + frame(1) + frame(2, 4) + frame(3_000_001, x = Float.NaN) + frame(4_000_001, header = 0x27)
        for (b in bytes) decoder.append(byteArrayOf(b), 1, 42L)
        val more = frame(4_000_001) + frame(5_000_001) + frame(6_000_001)
        decoder.append(more, more.size, 42L)
        assertEquals(listOf(1L, 4_000_001L, 6_000_001L), times)
        assertEquals((bytes.size + more.size).toLong(), decoder.receivedBytes)
        assertEquals(7L, decoder.frames)
        assertEquals(6L, decoder.imuFrames)
    }

    @Test fun leftTurnMovesBothWindowsRightAndPreservesTheirOrder() {
        val tracker = HeadTracker(FusionAhrs())
        val decoder = OneXrStream(500, OneXrStream.modelAxes, tracker)
        val camera = SpaceCamera().apply { setLens(52f, 1920, 1200) }
        val q = FloatArray(4)
        fun center(yaw: Float): Float {
            assertTrue(tracker.pose(q, FloatArray(4)))
            camera.setPose(q)
            val m = FloatArray(16)
            camera.windowMatrix(yaw, 0f, 400f, 300f, m)
            return m[12] / m[15]
        }
        fun step(i: Int, rate: Float) {
            val t = i * 2_000_000L
            val b = frame(t)
            ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).putFloat(34, 0f).putFloat(38, -rate).putFloat(42, 0f)
            decoder.append(b, b.size, t + 500_000L)
        }
        for (i in 1..2000) step(i, 0f)
        val left = center(8f)
        val right = center(-8f)
        assertTrue(left < 0f && right > 0f)
        for (i in 2001..2100) step(i, 0.6f)
        assertTrue(center(8f) > left && center(-8f) > right && center(8f) < center(-8f))
        // Aim at the projected centre after head motion, then check that input hits
        // this window, not its neighbour. SpaceCamera takes view pixels from top left.
        val ray = FloatArray(3)
        val hit = FloatArray(2)
        for (yaw in listOf(8f, -8f)) {
            val px = (center(yaw) + 1f) * camera.width / 2f
            camera.ray(px, camera.height / 2f, ray)
            assertTrue(SpaceCamera.hitPlane(ray, yaw, 0f, camera.pxPerRad, hit))
            assertEquals(0f, hit[0], 0.01f)
            assertEquals(0f, hit[1], 0.01f)
            assertTrue(SpaceCamera.hitPlane(ray, -yaw, 0f, camera.pxPerRad, hit))
            assertTrue(kotlin.math.abs(hit[0]) > 200f)
        }
        tracker.recenter()
        step(2101, 0f)
        assertEquals(left, center(8f), 0.001f)
    }

    @Test fun capturedFormatFeedsRealSpaceStartCheck() {
        val tracker = HeadTracker(FusionAhrs())
        val decoder = OneXrStream(500, OneXrStream.modelAxes, tracker)
        for (i in 1..1200) {
            val t = i * 1_000_000L
            decoder.append(frame(t).apply { fill(0, 34, 46) }, 134, t + 345_000L)
        }
        assertEquals(600L, tracker.samples)
        assertTrue(tracker.startCheck.verdict() is StartCheck.Verdict.Passed)
    }
}
