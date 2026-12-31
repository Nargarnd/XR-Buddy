package dev.nargarnd.xrbuddy.glasses

import dev.nargarnd.xrbuddy.glasses.XrealProtocol.Reply
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The XREAL One layer (#210) without glasses: the layouts follow docs/XREAL-PROTOCOL.md. */
class XrealTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    // ---- control messages

    @Test fun requestsAreLaidOutAsDescribed() {
        assertArrayEquals(bytes(0x27, 0x1D, 0, 0, 0, 6, 0x80, 0, 0, 1, 0x18, 0), XrealProtocol.request(XrealProtocol.GET_FIRMWARE, 1, XrealProtocol.GET))
        assertArrayEquals(
            bytes(0x27, 0x1C, 0, 0, 0, 8, 0x80, 0, 1, 2, 0x1A, 2, 0x08, 9),
            XrealProtocol.request(XrealProtocol.SET_BRIGHTNESS, 0x102, XrealProtocol.set(9)),
        )
        assertArrayEquals(bytes(0x1A, 3, 0x08, 0xAC, 0x02), XrealProtocol.set(300))
    }

    @Test fun repliesAreRead() {
        assertEquals(Reply.Ok, XrealProtocol.reply(bytes(0x22, 0)))
        assertEquals(Reply.Number(1), XrealProtocol.reply(bytes(0x22, 2, 0x10, 1)))
        assertEquals(Reply.Refused(10001), XrealProtocol.reply(bytes(0x22, 3, 0x08, 0x91, 0x4E)))
        assertEquals(Reply.Text("1.2"), XrealProtocol.reply(bytes(0x22, 5, 0x12, 3) + "1.2".toByteArray()))
        val long = "x".repeat(70_000)
        assertEquals(Reply.Text(long), XrealProtocol.reply(bytes(0x22, 0xF4, 0xA2, 0x04, 0x12, 0xF0, 0xA2, 0x04) + long.toByteArray()))
    }

    @Test fun damagedRepliesAreOdd() {
        listOf(bytes(), bytes(0x22), bytes(0x22, 5, 0x12), bytes(0x22, 2, 0x12, 9), bytes(0x23, 0), bytes(0x22, 0, 1), bytes(0x22, 1, 0x08), bytes(0x22, 0xFF, 0xFF, 0xFF, 0xFF, 0x0F, 1))
            .forEach { assertEquals(Reply.Odd(it.size), XrealProtocol.reply(it)) }
    }

    @Test fun textIsNeverSaid() = assertFalse(Reply.Text("SERIAL").said.contains("SERIAL"))

    @Test fun theAppsStepsCoverTheGlassesRange() {
        assertEquals(listOf(0, 1, 2, 3, 5, 6, 7, 8, 9), (0..8).map(XrealProtocol::brightness))
        assertEquals(listOf(0, 1, 1, 1, 1, 2, 2, 2, 2), (0..8).map(XrealProtocol::dimmer))
        // The slider's place of a level gives that level again.
        (0..2).forEach { assertEquals(it, XrealProtocol.dimmer(XrealProtocol.tintStep(it))) }
    }

    // ---- which glasses

    @Test fun modelsAreKnownByUsb() {
        val hid = 3 to 0
        assertEquals("XREAL One", XrealModel.of(0x3318, 0x0438, null, emptyList())?.name)
        assertEquals("XREAL One Pro", XrealModel.of(0x3318, 0x0436, "x", listOf(hid))?.name)
        assertEquals("XREAL 1S", XrealModel.of(0x3318, 0x0999, " XREAL 1S ", listOf(hid, 2 to 13))?.name)
        assertNull("an Air has no network", XrealModel.of(0x3318, 0x0424, "XREAL Air", listOf(hid, 1 to 1)))
        assertNull(XrealModel.of(0x0BDA, 0x0438, "USB LAN", listOf(2 to 6)))
    }

    @Test fun unconfirmedIdsOnlyNameAPairWithTheNetwork() {
        val network = listOf(3 to 0, 2 to 13)
        assertEquals(XrealModel("XREAL 1S", 0x043E, null), XrealModel.of(0x3318, 0x043E, null, network))
        assertEquals("XREAL One Pro+", XrealModel.of(0x3318, 0x0443, null, network)?.name)
        assertEquals("XREAL One", XrealModel.of(0x3318, 0x0437, null, network)?.name)
        assertNull("the One in recovery mode", XrealModel.of(0x3318, 0x0437, null, listOf(3 to 0)))
        assertNull("the Aura", XrealModel.of(0x3318, 0x0439, "XREAL Aura", network))
        assertEquals("ROG XREAL R1", XrealModel.of(0x3318, 0x1D9C, null, network)?.name)
        assertEquals("ROG XREAL R1", XrealModel.of(0x0B05, 0x1E74, null, network)?.name)
        assertNull("another ASUS network adapter", XrealModel.of(0x0B05, 0x043D, "USB LAN", network))
    }

    /** A damaged value must not turn the head; a shock or a fast turn is a good sample. */
    @Test fun impossibleValuesAreLeftOut() {
        val still = floatArrayOf(0f, 0f, 0f)
        val one = floatArrayOf(0f, 9.8f, 0f)
        val (got, sampler) = sample(XrealConfig.nominal(""), listOf(
            report(1, still, one), report(2, floatArrayOf(0f, 1e6f, 0f), one), report(3, still, floatArrayOf(0f, 0f, -1e9f)),
            report(4, floatArrayOf(Float.POSITIVE_INFINITY, 0f, 0f), one),
            report(5, floatArrayOf(0f, 34f, 0f), one), report(6, still, floatArrayOf(0f, 150f, 0f)), report(7, still, still),
        ))
        assertEquals(3L, sampler.odd)
        assertTrue(sampler.firstOdd, sampler.firstOdd.contains("1000000"))
        assertEquals(4, got.t.size)
    }

    @Test fun theGlassesNetworkIsPreferred() {
        val glasses = XrealNetwork.rank(listOf("fe80::1", "169.254.2.10"), wired = true, routed = true)
        val dock = XrealNetwork.rank(listOf("192.168.1.7"), wired = true, routed = false)
        val wifi = XrealNetwork.rank(listOf("192.168.1.8"), wired = false, routed = false)
        assertTrue(glasses > dock)
        assertTrue(XrealNetwork.rank(listOf("169.254.77.3"), wired = true, routed = true) > dock)
        assertEquals(0, wifi)
    }

    // ---- the factory configuration

    private fun config(tiltDeg: Double = -35.6, extra: String = "", target: String = "IMU"): String {
        val h = Math.toRadians(tiltDeg / 2)
        val q = "[${sin(h)}, 0, 0, ${cos(h)}]"
        return """{"FSN":"ABC123","glasses_version":8,"IMU":{"device_1":{"accel_bias":[0.1,0.2,0.3],"gyro_bias_temp_data":[
            {"bias":[0.01,0.02,0.03],"temp":30},{"bias":[0.03,0.02,0.01],"temp":40}]}},
            "display":{"target_type":"$target","resolution":[1920,1080],"target_q_left_display":$q,"target_q_right_display":$q,
            "k_left_display":[2200,0,960,0,2200,540,0,0,1],"k_right_display":[2200,0,960,0,2200,540,0,0,1]}$extra}"""
    }

    @Test fun configurationIsRead() {
        val c = XrealConfig.parse(config())
        assertEquals(8, c.version)
        assertTrue(c.ownTilt)
        assertEquals(35.6, c.tiltDeg, 0.01)
        assertEquals(53.2f, c.fovDiagonalDeg!!, 0.1f)
        assertEquals(emptyList<String>(), c.notes)
        val b = FloatArray(3)
        c.gyroBiasAt(35f, b); assertArrayEquals(floatArrayOf(0.02f, 0.02f, 0.02f), b, 1e-6f)
        c.gyroBiasAt(10f, b); assertArrayEquals(floatArrayOf(0.01f, 0.02f, 0.03f), b, 1e-6f)
        c.gyroBiasAt(90f, b); assertArrayEquals(floatArrayOf(0.03f, 0.02f, 0.01f), b, 1e-6f)
    }

    @Test fun theSerialNumberStaysHidden() {
        val c = XrealConfig.parse(config())
        assertEquals(64, c.serialHash.length)
        assertFalse(c.describe().contains("ABC123"))
        assertFalse(c.describe().contains(c.serialHash))
    }

    @Test fun aConfigurationThatMakesNoSenseFallsBack() {
        listOf("", "not json", "[1]", "{}", """{"IMU":7,"display":{"resolution":"x"}}""", config(target = "slam")).forEach { json ->
            val c = XrealConfig.parse(json)
            assertFalse(json, c.ownTilt)
            assertEquals(json, 35.6, c.tiltDeg, 0.01)
            assertNotEquals(json, emptyList<String>(), c.notes)
            c.gyroBiasAt(30f, FloatArray(3))
        }
    }

    // ---- the sensor stream

    /** One report, as the sensor in the glasses gives it. */
    private fun report(n: Int, gyro: FloatArray, accel: FloatArray, type: Int = XrealReports.TYPE_IMU, id: Int = XrealReports.ID, timeNs: Long = n * 1_000_000L): ByteArray {
        val b = ByteBuffer.allocate(XrealReports.FRAME)
        b.putShort(id.toShort()).putInt(XrealReports.BODY)
        b.order(ByteOrder.LITTLE_ENDIAN)
        b.putLong(0).putLong(timeNs).putLong(0).putInt(type)
        gyro.forEach(b::putFloat); accel.forEach(b::putFloat); repeat(3) { b.putFloat(0f) }
        b.putFloat(35f).put(2).put(n.toByte()).put((n shr 8).toByte()).put((n shr 16).toByte())
        return b.array()
    }

    /** Gives at most [most] bytes a read, as a network does. */
    private class Pieces(b: ByteArray, private val most: Int) : InputStream() {
        private val s = ByteArrayInputStream(b)
        override fun read() = s.read()
        override fun read(b: ByteArray, off: Int, len: Int) = s.read(b, off, minOf(len, most))
    }

    @Test fun reportsAreFoundAmongOtherBytes() {
        val none = FloatArray(3)
        val stream = bytes(1, 2, 0x28, 0x36) + report(1, floatArrayOf(1f, 2f, 3f), floatArrayOf(4f, 5f, 6f)) + bytes(0x28, 0x36, 0, 0, 0, 7) +
            report(2, none, none, id = XrealReports.ID_OLD) + report(3, none, none, type = XrealReports.TYPE_MAGNETOMETER) + bytes(9)
        for (most in listOf(1, 7, 134, 5_000)) {
            val r = XrealReports(Pieces(stream, most)) { 77L }
            assertTrue(r.next())
            assertTrue(r.isImu)
            assertEquals(1_000_000L, r.timeNs)
            assertEquals(1, r.number)
            assertEquals(listOf(1f, 2f, 3f, 4f, 5f, 6f), (0..2).map(r::gyro) + (0..2).map(r::accel))
            assertEquals(35f, r.tempC)
            assertEquals(77L, r.arrivedNs)
            assertTrue(r.next()); assertEquals(2, r.number)
            assertTrue(r.next()); assertTrue(r.isMagnetometer)
            assertFalse(r.next())
            assertEquals(10L, r.skipped)
        }
    }

    @Test fun aLongStreamGoesThroughTheBuffer() {
        val out = ByteArrayOutputStream()
        repeat(2_000) { out.write(report(it, FloatArray(3), FloatArray(3))) }
        val r = XrealReports(Pieces(out.toByteArray(), 1_460)) { 0L }
        repeat(2_000) { assertTrue(r.next()); assertEquals(it, r.number) }
        assertFalse(r.next())
    }

    private class Got : ImuSink {
        val v = ArrayList<FloatArray>()
        val t = ArrayList<Long>()
        override fun onSample(tNs: Long, gx: Float, gy: Float, gz: Float, ax: Float, ay: Float, az: Float, tempC: Float, vsyncNs: Long, arrivedNs: Long) {
            v += floatArrayOf(gx, gy, gz, ax, ay, az); t += tNs
        }
    }

    private fun sample(config: XrealConfig, reports: List<ByteArray>, every: Int = 1, got: Got = Got()): Pair<Got, XrealSampler> {
        val s = XrealSampler(config, XrealSampler.AXES, every, got)
        val r = XrealReports(ByteArrayInputStream(reports.fold(ByteArray(0)) { a, b -> a + b })) { 0L }
        while (r.next()) s.add(r)
        return got to s
    }

    /** [v] in the app's frame (x right, y up, z back) as a sensor that leans [tiltDeg] about x feels it. */
    private fun felt(v: FloatArray, tiltDeg: Double = -35.6): FloatArray {
        val a = Math.toRadians(tiltDeg)
        val y = -v[1]; val z = -v[2]
        return floatArrayOf(v[0], (cos(a) * y - sin(a) * z).toFloat(), (sin(a) * y + cos(a) * z).toFloat())
    }

    @Test fun samplesAreInTheAppsFrame() {
        val c = XrealConfig.parse(config())
        val turn = floatArrayOf(0.1f, 0.5f, -0.2f)
        val g = felt(turn)
        val a = felt(floatArrayOf(0f, 9.80665f, 0f))
        val bias = FloatArray(3).also { c.gyroBiasAt(35f, it) }
        for (i in 0..2) { g[i] += bias[i]; a[i] += c.accelBias[i] }
        val (got, _) = sample(c, listOf(report(1, g, a)))
        assertArrayEquals(turn + floatArrayOf(0f, 9.80665f, 0f), got.v.single(), 1e-4f)
    }

    /**
     * The mean accelerometer reading of a worn One, from a public recording: gravity must point up
     * in the app's frame, but for how the head was held.
     */
    @Test fun gravityOfARealPairPointsUp() {
        val (got, _) = sample(XrealConfig.nominal(""), listOf(report(1, FloatArray(3), floatArrayOf(-0.08f, -8.57f, 4.35f))))
        val v = got.v.single()
        assertTrue("${v.toList()}", v[4] / 9.61f > cos(Math.toRadians(12.0)))
    }

    @Test fun twoReportsMakeOneSample() {
        val g = { x: Float -> floatArrayOf(x, 0f, 0f) }
        val a = FloatArray(3)
        val (got, s) = sample(XrealConfig.nominal(""), listOf(report(1, g(1f), a), report(2, g(3f), a), report(3, g(5f), a), report(6, g(7f), a)), every = 2)
        assertEquals(listOf(2f, 6f), got.v.map { it[0] })
        assertEquals(listOf(2_000_000L, 6_000_000L), got.t)
        assertEquals(2L, s.lost)
        assertEquals(2, XrealSampler.every(500))
        assertEquals(1, XrealSampler.every(1000))
        assertEquals(4, XrealSampler.every(300)) // 250 a second: not above what was asked
    }

    @Test fun badValuesAndJumpsStayOut() {
        val g = { x: Float -> floatArrayOf(x, 0f, 0f) }
        val a = FloatArray(3)
        val (got, s) = sample(
            XrealConfig.nominal(""),
            listOf(report(1, g(Float.NaN), a), report(2, g(1f), a), report(3, g(9f), a, timeNs = 1), report(4, g(9f), a, timeNs = 1_000_001)), every = 2,
        )
        assertEquals(1L, s.odd)
        assertEquals("the report before the clock's jump is not mixed in", listOf(9f), got.v.map { it[0] })
    }

    // ---- the connection

    private fun server(handler: (Socket) -> Unit): ServerSocket {
        val s = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) { runCatching { s.accept().use(handler) } }
        return s
    }

    private fun DataInputStream.request(): Triple<Int, Int, ByteArray> {
        val id = readUnsignedShort()
        val b = ByteArray(readInt()).also(::readFully)
        return Triple(id, ByteBuffer.wrap(b).int, b.copyOfRange(4, b.size))
    }

    private fun Socket.answer(id: Int, transaction: Int, body: ByteArray) =
        getOutputStream().write(ByteBuffer.allocate(10 + body.size).putShort(id.toShort()).putInt(4 + body.size).putInt(transaction).put(body).array())

    @Test fun answersFindTheirRequest() {
        val server = server { s ->
            val input = DataInputStream(s.getInputStream())
            val (id, t, body) = input.request()
            assertArrayEquals(XrealProtocol.GET, body)
            s.answer(0x278A, 1, bytes(1, 2, 3)) // unasked
            s.answer(id, 999, bytes(0x22, 0)) // another's
            s.answer(id, t and Int.MAX_VALUE, bytes(0x22, 5, 0x12, 3) + "1.0".toByteArray())
            val (id2, t2, _) = input.request()
            s.answer(id2, t2, bytes(0x22, 3, 0x08, 0x91, 0x4E)) // with the request's bit still set
            input.request() // never answered
            input.request().let { (i, x, _) -> s.answer(i, x, bytes(0x22, 0)) }
            input.read()
        }
        val link = XrealLink(Socket(server.inetAddress, server.localPort)) {}
        assertEquals(Reply.Text("1.0"), link.get(XrealProtocol.GET_FIRMWARE))
        assertEquals(Reply.Refused(10001), link.set(XrealProtocol.SET_BRIGHTNESS, 3))
        assertEquals(Reply.None, link.ask(XrealProtocol.SET_DIMMER, XrealProtocol.set(1), timeoutMs = 100))
        assertEquals("after a request without an answer", Reply.Ok, link.set(XrealProtocol.SET_DIMMER, 1))
        assertEquals("0x271d x1, 0x278a x1", link.unasked())
        link.close()
        server.close()
    }

    @Test fun aClosedConnectionIsTold() {
        val go = CountDownLatch(1)
        val server = server { it.getInputStream().read(); go.await() }
        val told = CountDownLatch(1)
        val link = XrealLink(Socket(server.inetAddress, server.localPort)) { told.countDown() }
        thread { Thread.sleep(50); go.countDown() }
        val t0 = System.nanoTime()
        assertEquals(Reply.None, link.ask(XrealProtocol.GET_CONFIG, XrealProtocol.GET, timeoutMs = 10_000))
        assertTrue("it does not wait for the time to run out", System.nanoTime() - t0 < 5_000_000_000L)
        assertTrue(told.await(2, TimeUnit.SECONDS))
        server.close()
    }

    @Test fun closingItOurselvesIsNotTold() {
        val server = server { it.getInputStream().read() }
        var told = false
        XrealLink(Socket(server.inetAddress, server.localPort)) { told = true }.close()
        Thread.sleep(100)
        assertFalse(told)
        server.close()
    }
}
