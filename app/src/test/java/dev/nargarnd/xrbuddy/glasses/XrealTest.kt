package dev.nargarnd.xrbuddy.glasses

import dev.nargarnd.xrbuddy.glasses.XrealProtocol.Reply
import dev.nargarnd.xrbuddy.space.tracking.HeadCheck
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

    @Test fun onlyASuccessfulVersionReplyIdentifiesTheController() {
        val refused = XrealProtocol.reply(bytes(0x22, 5, 0x08, 1, 0x12, 1, 49))
        assertEquals(Reply.Refused(1), refused)
        for (reply in listOf(refused, Reply.Ok, Reply.Odd(2), Reply.None, Reply.Number(1), Reply.Text(" "))) {
            assertFalse(reply.isVersion)
        }
        assertTrue(Reply.Text("1.2").isVersion)
    }

    @Test fun damagedRepliesAreOdd() {
        listOf(bytes(), bytes(0x22), bytes(0x22, 5, 0x12), bytes(0x22, 2, 0x12, 9), bytes(0x23, 0), bytes(0x22, 0, 1), bytes(0x22, 1, 0x08), bytes(0x22, 0xFF, 0xFF, 0xFF, 0xFF, 0x0F, 1))
            .forEach { assertEquals(Reply.Odd(it.size), XrealProtocol.reply(it)) }
    }

    @Test fun textIsNeverSaid() = assertFalse(Reply.Text("SERIAL").said.contains("SERIAL"))

    @Test fun theAppsStepsCoverTheGlassesRange() {
        assertEquals(listOf(0, 1, 2, 3, 5, 6, 7, 8, 9), (0..8).map(XrealProtocol::brightness))
        assertEquals(listOf(0, 1, 1, 1, 1, 2, 2, 2, 2), (0..8).map(XrealProtocol::dimmer))
        // Each level round-trips through the common preset scale.
        (0..2).forEach { assertEquals(it, XrealProtocol.dimmer(XrealProtocol.tintStep(it))) }
    }

    @Test fun threeTintPositionsSendThreeDistinctLevelsAndRestoreOldPresets() {
        val scale = TintScale.ThreeLevels
        val steps = (0..scale.maxIndex).map(scale::stepAt)
        assertEquals(listOf(0, 4, 8), steps)
        assertEquals(listOf(0, 1, 2), steps.map(XrealProtocol::dimmer))
        assertEquals(listOf(0, 1, 2), steps.map(scale::indexOf))
        assertEquals(listOf(0, 1, 1, 1, 1, 2, 2, 2, 2), (0..8).map(scale::indexOf))
        assertEquals(-1, scale.indexOf(-1))
        assertEquals(0, scale.stepAt(-1))
        assertEquals(8, scale.stepAt(3))
    }

    @Test fun beastKeepsAllNineTintPositions() {
        val scale = GlassesCapabilities.VITURE_BEAST.tintScale
        assertEquals(8, scale.maxIndex)
        assertEquals(-1, scale.indexOf(-1))
        for (step in 0..8) {
            assertEquals(step, scale.indexOf(step))
            assertEquals(step, scale.stepAt(step))
        }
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
        assertEquals(XrealModel("XREAL 1S", 0x043E, 52f), XrealModel.of(0x3318, 0x043E, null, network))
        assertEquals("XREAL One Pro+", XrealModel.of(0x3318, 0x0443, null, network)?.name)
        assertEquals("XREAL One", XrealModel.of(0x3318, 0x0437, null, network)?.name)
        assertNull("the One in recovery mode", XrealModel.of(0x3318, 0x0437, null, listOf(3 to 0)))
        assertNull("the Aura", XrealModel.of(0x3318, 0x0439, "XREAL Aura", network))
        assertEquals("ROG XREAL R1", XrealModel.of(0x3318, 0x1D9C, null, network)?.name)
        assertEquals("ROG XREAL R1", XrealModel.of(0x0B05, 0x1E74, null, network)?.name)
        assertNull("another ASUS network adapter", XrealModel.of(0x0B05, 0x043D, "USB LAN", network))
    }

    @Test fun newProductIdsStillRecogniseExactOneSeriesNamesWithCdc() {
        val network = listOf(2 to 13)
        for (name in listOf("XREAL One", "XREAL One Pro", "XREAL One Pro+", "ROG XREAL R1")) {
            val model = XrealModel.of(0x3318, 0x0999, " ${name.lowercase()} ", network)
            assertEquals(XrealModel(name, 0x0999, null), model)
            assertNull(XrealModel.of(0x3318, 0x0999, name, listOf(3 to 0)))
            assertNull(XrealModel.of(0x0B05, 0x0999, name, network))
            assertNull(XrealModel.of(0x3318, 0x0999, "$name Dock", network))
        }
        assertNull(XrealModel.of(0x3318, 0x0439, "XREAL One", network))
        assertNull(XrealModel.of(0x3318, 0x0999, "XREAL", network))
        assertNull(XrealModel.of(0x3318, 0x0999, "XREAL Air Pro", network))
    }

    @Test fun oneSNeedsUsbIdentityAndAnEcmOrNcmControlLink() {
        val ecm = listOf(2 to 6)
        val ncm = listOf(2 to 13)
        for (pid in listOf(0x043D, 0x043E)) {
            assertEquals(52f, XrealModel.of(0x3318, pid, null, ecm)?.fovDiagonalDeg)
            assertTrue(XrealModel.of(0x3318, pid, null, ncm)!!.isOneS)
            assertNull(XrealModel.of(0x3318, pid, "XREAL 1S", listOf(3 to 0)))
            assertNull(XrealModel.of(0x3318, pid, "XREAL 1S Recovery", ncm))
            assertNull(XrealModel.of(0x3318, pid, "XREAL Air", ncm))
            assertNull(XrealModel.of(0x3318, pid, "XREAL One Pro", ecm))
            assertNull(XrealModel.of(0x0B05, pid, "XREAL 1S", ncm))
        }
        assertEquals(52f, XrealModel.of(0x3318, 0x0999, " Xreal One S ", ncm)?.fovDiagonalDeg)
        assertFalse(XrealModel.of(0x3318, 0x0436, "XREAL 1S", ncm)!!.isOneS)
        assertNull(XrealModel.of(0x3318, 0x0435, "XREAL One Pro", listOf(3 to 0)))
        for (product in listOf(null, "", "USB LAN", "XREAL Air", "XREAL 1S Dock")) {
            assertNull(XrealModel.of(0x3318, 0x0999, product, ecm))
        }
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

    @Test fun useOnlyAnOnLinkWiredPeer() {
        fun peer(local: String, prefix: Int = 24, wired: Boolean = true, oneS: Boolean = true, direct: Boolean = true) =
            XrealNetwork.peer(InetAddress.getByName(local), prefix, wired, oneS) { direct }?.hostAddress

        assertEquals("169.254.2.1", peer("169.254.2.10"))
        assertEquals("169.254.2.1", peer("169.254.77.3", 16))
        assertEquals("169.254.1.1", peer("169.254.1.8"))
        assertNull(peer("169.254.1.8", oneS = false))
        assertNull(peer("169.254.2.10", wired = false))
        assertNull(peer("169.254.2.10", direct = false))
        assertNull(peer("169.254.1.8", direct = false))
        assertNull(peer("169.254.77.3"))
        assertNull(peer("169.254.2.222", 25))
        assertNull(peer("192.168.1.7"))
        assertNull(peer("fe80::1", 64))
        assertNull(peer("169.254.2.1"))
        assertNull(peer("169.254.1.1"))
        assertNull(peer("169.254.2.0"))
        assertNull(peer("169.254.2.255"))
    }

    @Test fun aDirectRouteMustWinOnTheActualInterface() {
        val direct = XrealNetwork.Route(16, unicast = true, gateway = false, iface = "eth0")
        fun issue(vararg routes: XrealNetwork.Route) = XrealNetwork.routeIssue("eth0", routes.toList())
        assertEquals("no matching route", issue())
        assertEquals("default route only", issue(direct.copy(prefix = 0)))
        assertNull(issue(direct, direct.copy(prefix = 0, gateway = true)))
        assertNull(issue(direct.copy(prefix = 32), direct.copy(gateway = true)))
        assertEquals("route via gateway", issue(direct, direct.copy(prefix = 24, gateway = true)))
        assertEquals("route is not unicast", issue(direct, direct.copy(prefix = 32, unicast = false)))
        assertEquals("route on another interface", issue(direct.copy(iface = "wlan0")))
        assertEquals("route on another interface", issue(direct.copy(iface = null)))
        // Android can report two equal-length best routes. Neither order may mask a conflict.
        val gateway = direct.copy(gateway = true)
        assertEquals("route via gateway", issue(direct, gateway))
        assertEquals("route via gateway", issue(gateway, direct))
    }

    @Test fun diagnosticsOnlyShowLinkLocalIpv4WithItsPrefix() {
        fun shown(local: String, prefix: Int) = XrealNetwork.localPrefix(InetAddress.getByName(local), prefix)
        assertEquals("169.254.2.5/24", shown("169.254.2.5", 24))
        assertEquals("169.254.77.3/16", shown("169.254.77.3", 16))
        assertNull(shown("192.168.42.5", 24))
        assertNull(shown("10.22.33.44", 8))
        assertNull(shown("fe80::1", 64))
        assertNull(shown("2001:db8::1", 64))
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
        assertNotEquals(c.serialHash, XrealConfig.parse(config().replace("ABC123", "ABC456")).serialHash)
        assertEquals("", XrealConfig.parse("""{"FSN":false}""").serialHash)
        assertEquals("", XrealConfig.parse("""{"FSN":"   "}""").serialHash)
    }

    @Test fun legacyStabilizerRestoreOnlyMatchesTheOriginalPair() {
        val first = XrealConfig.parse(config())
        val second = XrealConfig.parse(config().replace("ABC123", "ABC456"))
        val unknown = XrealConfig.nominal("no serial")
        assertTrue(first.matchesSerialHash(first.serialHash))
        assertFalse(second.matchesSerialHash(first.serialHash))
        assertFalse(first.matchesSerialHash(null))
        assertFalse(unknown.matchesSerialHash(first.serialHash))
        assertFalse(unknown.matchesSerialHash(""))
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

    /** Known angular velocity and time on the wire, including a high-word timestamp
     * rollover. The driver's reduction to 500 Hz must preserve the area under the curve. */
    @Test fun knownAngleSurvivesFramingFactoryTransformAndAveraging() {
        val tilt = 0.3
        val c = XrealConfig.parse(config(tilt))
        val bias = FloatArray(3).also { c.gyroBiasAt(35f, it) }
        for (move in HeadCheck.Move.entries) {
            val wire = ByteArrayOutputStream()
            val still = felt(floatArrayOf(0f, 9.80665f, 0f), tilt)
            val motion = felt(FloatArray(3).also { it[move.axis] = (Math.PI / 2).toFloat() }, tilt)
            for (i in 1..2_000) {
                val gyro = FloatArray(3) { bias[it] + if (i in 501..1500) motion[it] else 0f }
                wire.write(report(i, gyro, still, timeNs = 4_000_000_000L + i * 1_000_000L))
            }
            for (every in listOf(1, 2, 4)) {
                val sink = Got()
                val sampler = XrealSampler(c, XrealSampler.AXES, every, sink)
                val decoder = XrealReports(Pieces(wire.toByteArray(), 1460)) { 0L }
                while (decoder.next()) sampler.add(decoder)
                val turn = HeadCheck.Turn(FloatArray(3))
                for ((i, v) in sink.v.withIndex()) turn.add(sink.t[i], v[0], v[1], v[2])
                assertEquals(2_000 / every, sink.t.size)
                assertArrayEquals(FloatArray(3).also { it[move.axis] = 90f }, turn.degrees(), 0.02f)
            }
        }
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

    @Test fun oneSUsesSeparateCountReadAndWriteRequestsForEachButtonPosition() {
        val server = server { socket ->
            val input = DataInputStream(socket.getInputStream())
            fun answer(expected: Int, payload: ByteArray, reply: ByteArray) {
                val (id, tx, body) = input.request()
                assertEquals(expected, id)
                assertArrayEquals(payload, body)
                socket.answer(id, tx and Int.MAX_VALUE, reply)
            }
            for (step in 13 downTo 0) {
                answer(0x271A, bytes(0x18, 0), bytes(0x22, 2, 0x10, 14))
                answer(0x271C, bytes(0x1A, 2, 8, step), bytes(0x22, 0))
                answer(0x271B, bytes(0x18, 0), if (step == 0) bytes(0x22, 0) else bytes(0x22, 2, 0x10, step))
            }
            input.read()
        }
        val link = XrealLink(Socket(server.inetAddress, server.localPort)) {}
        try {
            var state = OneSBrightness()
            for (level in 13 downTo 0) {
                state = state.exchange(level, { link.get(it) }) { link.set(XrealProtocol.SET_BRIGHTNESS, it) == Reply.Ok }
                assertEquals(13, state.maxIndex)
                assertEquals(level, state.level)
                assertTrue(state.confirmed)
            }
        } finally {
            link.close()
            server.close()
        }
    }

    @Test fun aReadIsPassiveAndTheRangeCanChangeWhenSwitchingModes() {
        val full = OneSBrightness().exchange(null, { if (it == 0x271A) Reply.Number(14) else Reply.Number(13) }) {
            error("Opening the sheet must never set brightness")
        }
        assertEquals(13, full.level)
        val limited = full.exchange(12, { if (it == 0x271A) Reply.Number(10) else Reply.Number(9) }) {
            error("A mode change must prevent a stale out-of-range write")
        }
        assertEquals(9, limited.maxIndex)
        assertEquals(9, limited.level)
        assertEquals(13, limited.exchange(null, { Reply.Number(14) }) { error("read only") }.maxIndex)
    }

    @Test fun savedBrightnessFitsTheCurrentModeWithoutChangingThePreset() {
        for (saved in 10..13) {
            val writes = mutableListOf<Int>()
            fun apply(count: Reply) = OneSBrightness(count = 14).exchange(saved, {
                if (it == XrealProtocol.GET_BRIGHTNESS_COUNT) count else Reply.None
            }, preset = true) { writes.add(it) }
            val limited = apply(Reply.Number(10))
            assertEquals(9, limited.level)
            assertFalse(limited.confirmed)
            assertEquals(limited.level, OneSBrightness.target(8, saved, limited.count))
            assertEquals(saved, apply(Reply.Number(14)).level)
            // Without a valid range only 0..9 is safe: the preset is fitted to it, not skipped (#288).
            for (unread in listOf(Reply.None, Reply.Refused(1), Reply.Number(99))) assertEquals(9, apply(unread).level)
            assertEquals(listOf(9, saved, 9, 9, 9), writes)
        }
    }

    @Test fun readbackBeatsAnAcknowledgementAndMissingReadbackIsVisible() {
        val initial = OneSBrightness()
        val limited = initial.exchange(13, { if (it == 0x271A) Reply.Number(14) else Reply.Number(9) }) { true }
        assertEquals(9, limited.level)
        assertTrue(limited.confirmed)
        val missed = limited.exchange(4, { Reply.None }) { true }
        assertEquals(4, missed.level)
        assertFalse(missed.confirmed)
        val refused = missed.exchange(7, { Reply.Refused(1) }) { false }
        assertEquals(4, refused.level)
        assertFalse(refused.confirmed)
        for (bad in listOf(Reply.None, Reply.Refused(1), Reply.Number(100), Reply.Number(-1), Reply.Odd(2))) {
            val unknown = initial.exchange(null, { bad }) { error("read only") }
            assertNull(unknown.count)
            assertEquals(-1, unknown.level)
            assertEquals(-1, unknown.commonStep)
            assertFalse(unknown.confirmed)
        }
    }

    @Test fun stabilizedFollowNeedsAFreshCountBeforeEnablingHigherWrites() {
        var state = OneSBrightness()
        assertEquals(9, state.maxIndex)
        val writes = mutableListOf<Int>()
        fun update(count: Reply, level: Int, request: Int? = null) {
            state = state.exchange(request, { if (it == 0x271A) count else Reply.Number(level) }) { writes.add(it) }
        }
        update(Reply.None, 5, 13)
        update(Reply.Number(10), 9, 10)
        assertEquals(9, state.maxIndex)
        assertTrue(writes.isEmpty())
        update(Reply.Number(14), 13, 13)
        assertEquals(13, state.maxIndex)
        update(Reply.None, 9, 12)
        update(Reply.Number(99), 9, 11)
        update(Reply.Number(10), 9, 13)
        assertEquals(9, state.maxIndex)
        assertEquals(listOf(13), writes)
        update(Reply.None, 12)
        assertEquals(12, state.level)
        assertEquals(13, state.maxIndex)
        update(Reply.Number(14), 10, 10)
        assertEquals(listOf(13, 10), writes)
    }

    @Test fun oneSModeSwitchAndStabilizerRoundTripUseSeparateGettersAndSetters() {
        val server = server { socket ->
            val input = DataInputStream(socket.getInputStream())
            fun exchange(wire: Int, payload: ByteArray, value: Int = 0) {
                val (id, tx, body) = input.request()
                assertEquals(wire, id)
                assertArrayEquals(payload, body)
                socket.answer(id, tx and Int.MAX_VALUE, if (value == 0) bytes(0x22, 0) else bytes(0x22, 2, 0x10, value))
            }
            val get = bytes(0x18, 0)
            val on = bytes(0x1A, 2, 8, 1)
            val off = bytes(0x1A, 2, 8, 0)
            exchange(0x28B5, get)
            exchange(0x282C, on)
            exchange(0x28B5, get, 1)
            exchange(0x28A6, get, 1)
            exchange(0x28A7, off)
            exchange(0x28B5, get, 1)
            exchange(0x28A6, get)
            exchange(0x28A7, on)
            exchange(0x28B5, get, 1)
            exchange(0x28A6, get, 1)
            exchange(0x282C, off)
            exchange(0x28B5, get)
            input.read()
        }
        val link = XrealLink(Socket(server.inetAddress, server.localPort)) {}
        try {
            var state = OneSSpatial.read { link.get(it) }
            assertEquals(OneSMode.Anchor, state.mode)
            for (change in listOf(OneSChange.Mode(OneSMode.Follow), OneSChange.Stabilizer(false),
                OneSChange.Stabilizer(true), OneSChange.Mode(OneSMode.Anchor))) {
                assertTrue(change.send(state) { id, value -> link.set(id, value) == Reply.Ok })
                state = OneSSpatial.read { link.get(it) }
                assertTrue(state.complete && change.matches(state))
            }
        } finally {
            link.close()
            server.close()
        }
    }

    @Test fun readTintOnButtonChangesUsesOnlyTheGetterAndPreservesThreePositions() {
        val levels = listOf(2, 1, 0, 1, 2)
        val server = server { socket ->
            val input = DataInputStream(socket.getInputStream())
            for (level in levels) {
                val (id, tx, body) = input.request()
                assertEquals(0x2726, id)
                assertArrayEquals(bytes(0x18, 0), body)
                socket.answer(id, tx and Int.MAX_VALUE, if (level == 0) bytes(0x22, 0) else bytes(0x22, 2, 0x10, level))
            }
            input.read()
        }
        val link = XrealLink(Socket(server.inetAddress, server.localPort)) {}
        try {
            val steps = levels.map {
                val level = checkNotNull(XrealProtocol.tintLevel(link.get(XrealProtocol.GET_DIMMER)))
                XrealProtocol.tintStep(level)
            }
            assertEquals(listOf(8, 4, 0, 4, 8), steps)
            assertEquals(levels, steps.map(TintScale.ThreeLevels::indexOf))
        } finally {
            link.close()
            server.close()
        }
    }

    @Test fun invalidTintRepliesAreNeverInterpretedAsClear() {
        assertEquals(0, XrealProtocol.tintLevel(Reply.Number(0)))
        for (reply in listOf(Reply.None, Reply.Odd(1), Reply.Refused(1), Reply.Number(-1), Reply.Number(3), Reply.Text("x"))) {
            assertNull(XrealProtocol.tintLevel(reply))
        }
    }

    @Test fun exactBrightnessRetainsAllLevelsAndOldPresetsKeepTheirWireValues() {
        for (level in 0..13) assertEquals(level, OneSBrightness.target(5, level))
        for (step in 0..8) {
            val raw = XrealProtocol.brightness(step)
            assertEquals(raw, OneSBrightness.target(step, -1))
            assertEquals(step, OneSBrightness(level = raw).commonStep)
        }
        assertNull(OneSBrightness.target(-1, -1))
        assertNull(OneSBrightness.target(-1, 14))
        assertEquals(8, OneSBrightness(level = 13).commonStep)
    }

    @Test fun oneSScreenTicksRoundTripAndRejectValuesOutsideEachRange() {
        for (field in OneSDisplay.Field.entries) {
            for (value in field.stops) {
                val bytes = field.encode(value)
                val wire = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getFloat(3)
                assertEquals(value, field.decode(Reply.Decimal(wire)))
            }
            for (invalid in listOf(field.stops.first() - 1, field.stops.last() + 1)) {
                assertTrue(runCatching { field.encode(invalid) }.exceptionOrNull() is IllegalArgumentException)
            }
            for (invalid in listOf(Reply.None, Reply.Ok, Reply.Refused(1), Reply.Number(1),
                Reply.Decimal(Float.NaN), Reply.Decimal(0f), Reply.Decimal(13.01f))) {
                assertNull(field.decode(invalid))
            }
        }
        val measured = OneSDisplay(90, 3, pending = true).read {
            if (it == OneSDisplay.Field.Size) Reply.None else Reply.Decimal(4.26f)
        }
        assertEquals(OneSDisplay(null, 4), measured)
    }

    @Test fun oneSDistanceHasTenWholeMetreStopsAndSendsMetresOnTheWire() {
        val distance = OneSDisplay.Field.Distance
        assertEquals((1..10).toList(), distance.stops)
        for (metres in 1..10) {
            assertArrayEquals(XrealProtocol.setFloat(metres.toFloat()), distance.encode(metres))
            assertEquals(metres, distance.decode(Reply.Decimal(metres.toFloat())))
        }
        // Earlier builds could send fractional metres. Map legacy reads to the nearest stop.
        assertEquals(4, distance.decode(Reply.Decimal(3.75f)))
        assertNull(distance.decode(Reply.Decimal(0.99f)))
        assertNull(distance.decode(Reply.Decimal(10.01f)))
    }

    @Test fun oneSMenuRebuildsAllFiveInchLabelsForEveryDistance() {
        val sizes = OneSDisplay.Field.Size
        val factors = listOf(0.8f, 0.9f, 0.95f, 1f, 1.3f)
        assertEquals(listOf(80, 90, 95, 100, 130), sizes.stops)
        // Menu readings from the same 1S. The wearer double-checked the last label at 9 m.
        val expectedRows = listOf(
            listOf(26, 29, 31, 32, 42),
            listOf(52, 58, 61, 64, 84),
            listOf(77, 87, 92, 97, 126),
            listOf(103, 116, 122, 129, 167),
            listOf(129, 145, 153, 161, 209),
            listOf(155, 174, 184, 193, 251),
            listOf(180, 203, 214, 225, 293),
            listOf(206, 232, 245, 258, 335),
            listOf(232, 261, 275, 290, 377),
            listOf(258, 290, 306, 322, 419),
        )
        for (metres in 1..10) {
            val row = OneSDisplay(distanceMetres = metres).sizeOptions
            assertEquals(5, row.size)
            for ((i, factor) in factors.withIndex()) {
                val expected = expectedRows[metres - 1][i]
                val (percent, label) = row[i]
                assertEquals(expected, label)
                assertArrayEquals(XrealProtocol.setFloat(factor), sizes.encode(percent))
                val state = OneSDisplay(sizes.decode(Reply.Decimal(factor)), metres)
                assertEquals(expected, state.inches)
                assertEquals(percent, state.selectedPercent)
            }
        }
        for (bad in listOf(35, 81, 99, 110, 129, 131)) {
            assertTrue(runCatching { sizes.encode(bad) }.exceptionOrNull() is IllegalArgumentException)
        }
        assertTrue(OneSDisplay(95, null).sizeOptions.isEmpty())
        assertTrue(OneSDisplay(95, 11).sizeOptions.isEmpty())
    }

    @Test fun oneSPhoneMenuFollowsTheFiveObservedNineMetreStopsInBothModes() {
        val nine = listOf(277, 312, 329, 346, 450)
        for ((i, percent) in OneSDisplay.Field.Size.stops.withIndex()) {
            val d = OneSDisplay(percent, 9, nine[i])
            assertEquals(OneSDisplay.Menu.Max500, d.menu)
            assertEquals(nine, d.sizeOptions.map { it.second })
            assertEquals(nine[i], d.inches)
            assertEquals(percent, d.selectedPercent)
        }
        for ((percent, diagonal) in listOf(80 to 185, 100 to 231, 130 to 300)) {
            val d = OneSDisplay(percent, 6, diagonal)
            assertEquals(listOf(185, 208, 219, 231, 300), d.sizeOptions.map { it.second })
            assertEquals(percent, d.selectedPercent)
        }
        assertEquals(100, OneSDisplay(100, 4, 154).selectedPercent)
    }

    @Test fun oneSMenuSurvivesAMissingReadingAndCanSwitchBack() {
        val wide = OneSDisplay(130, 9, 450)
        val changed = wide.read { if (it == OneSDisplay.Field.Size) Reply.Decimal(1f) else Reply.Decimal(6f) }
        assertNull(changed.measuredInches)
        assertEquals(231, changed.inches)
        assertEquals(100, changed.selectedPercent)
        val small = changed.copy(measuredInches = 193)
        assertEquals(OneSDisplay.Menu.Max419, small.menu)
        assertEquals(listOf(155, 174, 184, 193, 251), small.sizeOptions.map { it.second })
        assertEquals(100, small.selectedPercent)
        assertEquals(377, OneSDisplay(130, 9).inches)
        assertNull(wide.read { Reply.None }.inches)
    }

    @Test fun oneSHeldDiagonalUsesRawScaleAndCannotPickANearbyPreset() {
        val six = OneSDisplay(100, 4, 154).read {
            if (it == OneSDisplay.Field.Size) Reply.Decimal(4f / 6) else Reply.Decimal(6f)
        }.copy(measuredInches = 154)
        assertEquals(67, six.sizePercent)
        assertEquals(154, six.inches)
        assertEquals(OneSDisplay.Menu.Max500, six.menu)
        assertNull(six.selectedPercent)
        val near = six.read {
            if (it == OneSDisplay.Field.Size) Reply.Decimal(0.999f) else Reply.Decimal(9f)
        }.copy(measuredInches = 346)
        assertEquals(100, near.sizePercent)
        assertEquals(346, near.inches)
        assertNull(near.selectedPercent)
        val held = OneSDisplay().read {
            if (it == OneSDisplay.Field.Size) Reply.Decimal(1.3f * 6 / 9) else Reply.Decimal(9f)
        }.copy(measuredInches = 300)
        assertEquals(OneSDisplay.Menu.Max500, held.menu)
        assertEquals(450, held.sizeOptions.last().second)
        assertNull(held.selectedPercent)
    }

    @Test fun oneSMeasuredMenuRoundingOnlyOverridesTheCurrentStop() {
        val read = OneSDisplay(90, 4, 139)
        assertEquals(OneSDisplay.Menu.Max500, read.menu)
        assertEquals(139, read.sizeOptions[1].second)
        assertEquals(90, read.selectedPercent)
        assertEquals(200, read.sizeOptions.last().second)
        val outlier = read.copy(measuredInches = 300)
        assertEquals(300, outlier.inches)
        assertNull(outlier.selectedPercent)
    }

    @Test fun oneSActualDiagonalWinsAndIsNeverCopiedAcrossRefreshes() {
        assertEquals(377, OneSDisplay.diagonal(Reply.Decimal(376.74f)))
        assertEquals(42, OneSDisplay.diagonal(Reply.Number(42)))
        for (r in listOf(Reply.Ok, Reply.None, Reply.Refused(1), Reply.Number(0),
            Reply.Decimal(Float.NaN), Reply.Decimal(Float.POSITIVE_INFINITY), Reply.Decimal(1001f))) {
            assertNull(OneSDisplay.diagonal(r))
        }
        val preset = OneSDisplay(130, 9, measuredInches = 377)
        assertEquals(377, preset.inches)
        assertEquals(130, preset.selectedPercent)
        val current = preset.copy(measuredInches = 375)
        assertEquals(375, current.inches)
        assertNull(current.selectedPercent)
        val changed = current.read { if (it == OneSDisplay.Field.Size) Reply.Decimal(1.3f) else Reply.Decimal(10f) }
        assertNull(changed.measuredInches)
        assertEquals(419, changed.inches)
        assertEquals(130, changed.selectedPercent)
        assertNull(changed.read { Reply.None }.inches)
    }

    @Test fun oneSReadsOffMenuFactorsWithoutOfferingToWriteThem() {
        for (factor in listOf(0.08f, 0.35f, 1.1f, 1.333f, 13f)) {
            val percent = OneSDisplay.Field.Size.decode(Reply.Decimal(factor))
            assertTrue(percent != null)
            val custom = OneSDisplay(percent, 3, measuredInches = 129)
            assertEquals(129, custom.inches)
            assertNull(custom.selectedPercent)
            assertNull(custom.copy(measuredInches = null).inches)
            assertTrue(percent !in OneSDisplay.Field.Size.stops)
        }
    }

    @Test fun oneSScreenUsesSeparateGettersAndNeverEchoesAButton() {
        val server = server { socket ->
            val input = DataInputStream(socket.getInputStream())
            val readings = listOf(0.95f, 4f, 1.1f, 3f, 1.0f, 5f)
            for ((i, value) in readings.withIndex()) {
                val (id, tx, body) = input.request()
                check(id == (if (i % 2 == 0) 0x289D else 0x28A0) && body.contentEquals(bytes(0x18, 0)))
                if (i == 2) {
                    for (state in 1..2) {
                        socket.answer(0x272E, 0x01000000, ByteBuffer.allocate(60)
                            .order(ByteOrder.LITTLE_ENDIAN).putInt(state).array())
                    }
                }
                socket.answer(id, tx, ByteBuffer.allocate(7).order(ByteOrder.LITTLE_ENDIAN)
                    .put(bytes(0x22, 5, 0x15)).putFloat(value).array())
                if (i == 3) {
                    for ((setter, target) in listOf(0x289E to 1f, 0x28A1 to 5f)) {
                        val (write, number, payload) = input.request()
                        check(write == setter && payload.contentEquals(XrealProtocol.setFloat(target)))
                        socket.answer(write, number, bytes(0x22, 0))
                    }
                }
            }
            val (reset, n, action) = input.request()
            check(reset == 0x2827 && action.contentEquals(bytes(0x1A, 0)))
            socket.answer(reset, n, bytes(0x22, 0))
            input.read()
        }
        val button = OneSButton()
        var time = 0L
        val held = CountDownLatch(1)
        val link = XrealLink(Socket(server.inetAddress, server.localPort), onKey = {
            if (button.longPress(it, time)) held.countDown()
            time += 850L
        }) {}
        try {
            fun sample() = OneSDisplay().read { link.get(it.getter) }
            assertEquals(OneSDisplay(95, 4), sample())
            assertEquals(OneSDisplay(110, 3), sample())
            assertTrue(held.await(1, TimeUnit.SECONDS))
            for ((field, tick) in listOf(OneSDisplay.Field.Size to 100, OneSDisplay.Field.Distance to 5)) {
                assertEquals(Reply.Ok, link.ask(field.setter, field.encode(tick)))
            }
            assertEquals(OneSDisplay(100, 5), sample())
            assertEquals(Reply.Ok, link.ask(XrealProtocol.RECENTER, XrealProtocol.RECENTER_BODY))
        } finally {
            link.close()
            server.close()
        }
    }

    @Test fun oneSLongPressRejectsRockerShortAndStalePresses() {
        val button = OneSButton()
        fun key(id: Int, state: Int, at: Long) = button.longPress(ByteBuffer.allocate(64)
            .order(ByteOrder.LITTLE_ENDIAN).putInt(id).putInt(state).array(), at)
        assertFalse(button.longPress(ByteArray(2), 0))
        assertFalse(key(1, 2, 10))
        assertFalse(key(2, 1, 20))
        assertFalse(key(2, 2, 900))
        assertFalse(key(1, 1, 950))
        assertFalse(key(1, 2, 1100))
        assertFalse(key(1, 1, 1200))
        assertFalse(key(1, 2, 25000))
        assertFalse(key(1, 1, 25100))
        assertTrue(key(1, 2, 26000))
        assertFalse(key(1, 2, 26005))
    }

    @Test fun unsolicitedKeyDuringAReadWakesTheMonitorAndPreservesTheReply() {
        val server = server { s ->
            val input = DataInputStream(s.getInputStream())
            val (id, tx, _) = input.request()
            s.answer(0x278A, 0, bytes(1)) // unrelated notification
            s.answer(0x272E, 0, ByteArray(60)) // key notification, 64 bytes in the body
            s.answer(id, tx, bytes(0x22, 2, 0x10, 11))
            input.read()
        }
        val keys = java.util.concurrent.atomic.AtomicInteger()
        val link = XrealLink(Socket(server.inetAddress, server.localPort), onKey = { keys.incrementAndGet() }) {}
        try {
            assertEquals(Reply.Number(11), link.get(XrealProtocol.GET_BRIGHTNESS))
            assertEquals(1, keys.get())
            assertEquals("0x272e x1, 0x278a x1", link.unasked())
        } finally {
            link.close()
            server.close()
        }
    }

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

    @Test fun theModeIsReadAgainInAnchorAndAFewTimesWithNoAnswer() {
        val watch = OneSModeWatch()
        assertFalse(watch.again(null)) // nothing read yet
        fun read(mode: OneSMode?): Boolean { watch.onRead(mode); return watch.again(mode) }
        repeat(5) { assertTrue(read(OneSMode.Anchor)) }
        assertFalse(read(OneSMode.Follow))
        assertFalse(read(OneSMode.SideView))
        assertEquals(listOf(true, true, true, false, false), List(5) { read(null) })
        assertTrue(read(OneSMode.Anchor)) // an answer, and the count starts again
        assertTrue(read(null))
        watch.reset()
        assertFalse(watch.again(null))
    }
}
