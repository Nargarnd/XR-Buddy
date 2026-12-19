package dev.nargarnd.xrbuddy.glasses

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Head tracking by the app on the VITURE models other than the Beast (#114, #116): the start
 * without native DoF, each family's commands and rates, and a sample report of each family, built
 * from the layout in docs/VITURE-PROTOCOL.md, decoded into the app's frame and units. No hardware
 * has confirmed these layouts or axes: the tests hold the code to the documented ones.
 */
class OtherModelsImuTest {
    private val link = HidLink {}
    private val beast = VitureModel.of(0x1201)!!
    private val pro2 = VitureModel.of(0x1301)!!
    private val pro = VitureModel.of(0x1019)!!
    private val luma = VitureModel.of(0x1131)!!
    private val others = VitureModel.ALL - beast

    // ---- #114 ----

    @Test fun `only glasses with native DoF get the DoF steps`() {
        assertEquals(DofStep.entries.toSet(), dofSteps(nativeDof = true))
        assertEquals(emptySet<DofStep>(), dofSteps(nativeDof = false))
        VitureModel.ALL.forEach { m ->
            val pid = m.pids.first()
            // The link's answer comes from the model table, not from a list of product ids.
            assertEquals(m.name, m.native, link.supportsNativeDof(pid))
            assertEquals(m.name, m.native, DofStep.Read in dofSteps(link.supportsNativeDof(pid)))
        }
        assertEquals(listOf("Beast"), VitureModel.ALL.filter { it.native }.map { it.name })
    }

    // ---- the model table ----

    @Test fun `every model streams, and only the Beast is verified`() {
        VitureModel.ALL.forEach { m ->
            assertNotNull(m.name, m.imu)
            assertNotNull(m.name, m.fovDiagonalDeg)
            val caps = m.capabilities(camera = false, imuStream = true)
            assertTrue(m.name, caps.hostImu)
            assertEquals(m.name, m === beast, caps.hostImuVerified)
        }
    }

    @Test fun `the formats and the published fields of view per model`() {
        fun of(name: String) = VitureModel.ALL.first { it.name == name }
        assertEquals(ImuFormat.Gen2, pro2.imu!!.format)
        listOf("One", "Lite", "Pro").forEach { assertEquals(it, ImuFormat.Gen1Seven, of(it).imu!!.format) }
        listOf("Luma", "Luma Pro", "Luma Cyber").forEach { assertEquals(it, ImuFormat.Gen1Nine, of(it).imu!!.format) }
        assertEquals(
            mapOf("Beast" to 50f, "Pro 2" to 50f, "One" to 43f, "Lite" to 43f, "Pro" to 46f, "Luma" to 50f, "Luma Pro" to 52f, "Luma Cyber" to 52f),
            VitureModel.ALL.associate { it.name to it.fovDiagonalDeg },
        )
    }

    @Test fun `the raw rates per model are the library's, and no model has a pose stream here`() {
        fun raw(m: VitureModel) = (0..6).filter { link.supportsImuFrequency(m.pids.first(), Viture.IMU_MODE_RAW, it) }
        assertEquals((0..4).toList(), raw(beast))  // the firmware refuses 1000 Hz
        assertEquals((0..5).toList(), raw(pro2))
        (others - pro2).forEach { assertEquals(it.name, (0..4).toList(), raw(it)) }
        VitureModel.ALL.forEach { m -> (0..5).forEach { assertFalse(link.supportsImuFrequency(m.pids.first(), Viture.IMU_MODE_POSE, it)) } }
        // The Luma Ultra is not in the table: no stream, and its own reason in the app.
        VitureModel.CARINA_PIDS.forEach { pid ->
            assertEquals(null, VitureModel.of(pid))
            assertFalse(link.supportsImuFrequency(pid, Viture.IMU_MODE_RAW, Viture.IMU_60HZ))
        }
    }

    // ---- the commands ----

    private fun cmds(l: List<Pair<Int, ByteArray>>) = l.map { (id, p) -> id to p.toList() }

    @Test fun `each family starts and stops its raw stream with its own commands`() {
        assertEquals(listOf(0x0301 to listOf<Byte>(2, 4)), cmds(HidLink.rawStart(ImuFormat.Gen2, Viture.IMU_500HZ)))
        assertEquals(listOf(0x0018 to listOf<Byte>(3), 0x0053 to listOf<Byte>(1)), cmds(HidLink.rawStart(ImuFormat.Gen1Seven, Viture.IMU_240HZ)))
        assertEquals(listOf(0x0018 to listOf<Byte>(3), 0x0015 to listOf<Byte>(2)), cmds(HidLink.rawStart(ImuFormat.Gen1Nine, Viture.IMU_240HZ)))
        fun stop(f: ImuFormat) = HidLink.rawStop(f).let { (id, p) -> id to p.toList() }
        assertEquals(0x0301 to listOf<Byte>(0, 0), stop(ImuFormat.Gen2))
        assertEquals(0x0053 to listOf<Byte>(0), stop(ImuFormat.Gen1Seven))
        assertEquals(0x0015 to listOf<Byte>(0), stop(ImuFormat.Gen1Nine))
    }

    // ---- the reports ----

    /** A 46-byte Gen1 payload: [floats] big endian from byte 0, then [tail] at its offset. */
    private fun v1Payload(floats: FloatArray, tailAt: Int, tail: ByteArray): ByteArray {
        val b = ByteBuffer.allocate(46).order(ByteOrder.BIG_ENDIAN)
        floats.forEach(b::putFloat)
        return b.array().also { tail.copyInto(it, tailAt) }
    }

    /** [payload] as the glasses send it: a V1 packet under FF FC. */
    private fun fromGlasses(msgId: Int, payload: ByteArray) = HidLink.buildV1(msgId, payload).also { it[1] = 0xFC.toByte() }

    private class Sample(val g: FloatArray, val a: FloatArray, val temp: Float, val tNs: Long)

    private fun deliver(m: VitureModel, d: FloatArray): Sample {
        var s: Sample? = null
        m.imu!!.deliver(d, 5L, 6L, 7L) { tNs, gx, gy, gz, ax, ay, az, tempC, _, _ -> s = Sample(floatArrayOf(gx, gy, gz), floatArrayOf(ax, ay, az), tempC, tNs) }
        return s!!
    }

    @Test fun `a One, Lite or Pro report (0x0307) decodes into the app's frame and units`() {
        // Gyro xyz, accel xyz (1 g on the sensor's +z), temperature; then the 48-bit value.
        val payload = v1Payload(floatArrayOf(0.1f, 0.2f, 0.3f, 0.01f, 0.02f, 1f, 31.5f), 40, byteArrayOf(1, 2, 3, 4, 5, 6))
        val packet = HidLink.parseV1(fromGlasses(0x0307, payload), 64)!!
        assertEquals(0x0307, packet.msgId)
        assertEquals(46, packet.payload.size) // a V1 report's whole room
        val out = FloatArray(HidLink.RAW_VALUES)
        assertTrue(HidLink.decodeV1Raw(packet.msgId, packet.payload, out))
        assertArrayEquals(floatArrayOf(0.1f, 0.2f, 0.3f, 0.01f, 0.02f, 1f, 0f, 0f, 0f, 31.5f), out, 0f) // no magnetometer
        // The candidate axes: the app's x is the sensor's -y, its y the sensor's z, its z the sensor's -x.
        val s = deliver(pro, out)
        assertArrayEquals(floatArrayOf(-0.2f, 0.3f, -0.1f), s.g, 1e-6f)                    // rad/s
        assertArrayEquals(floatArrayOf(-0.02f * G, G, -0.01f * G), s.a, 1e-5f)             // m/s², gravity up
        assertEquals(31.5f, s.temp, 0f)
        assertEquals(5L, s.tNs)
    }

    @Test fun `a Luma report (0x0309) decodes into the app's frame and units`() {
        // Gyro, accel, magnetometer; three 24-bit values at 36; the temperature in 0.2 °C at 45.
        val payload = v1Payload(floatArrayOf(-0.5f, 0.25f, 0.125f, 0f, -0.5f, 1f, 11f, 12f, 13f), 36, byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 180.toByte()))
        val packet = HidLink.parseV1(fromGlasses(0x0309, payload), 64)!!
        val out = FloatArray(HidLink.RAW_VALUES)
        assertTrue(HidLink.decodeV1Raw(packet.msgId, packet.payload, out))
        assertArrayEquals(floatArrayOf(-0.5f, 0.25f, 0.125f, 0f, -0.5f, 1f, 11f, 12f, 13f, 36f), out, 1e-5f)
        val s = deliver(luma, out)
        assertArrayEquals(floatArrayOf(-0.25f, 0.125f, 0.5f), s.g, 1e-6f)
        assertArrayEquals(floatArrayOf(0.5f * G, G, 0f), s.a, 1e-5f)
        assertEquals(36f, s.temp, 1e-5f)
    }

    @Test fun `a Pro 2 report is the Beast's (0x7309), with its own axes`() {
        // The Beast's report from ImuStreamTest: the Pro 2 is taken to send the same one.
        val report = ("10 00 09 73 38 00 99 12 b8 02 00 00 f8 52 80 00 bb 00 a0 12 7d bb 8a 2a da bb ed 59 2c 3c 00 00 " +
            "c0 bb 00 40 80 bf 00 80 18 3d 01 80 ee 42 67 66 1e 41 00 00 04 c1 88 09 00 88 1e 00 c0 11 00 00")
            .split(' ').map { it.toInt(16).toByte() }.toByteArray()
        val out = FloatArray(HidLink.RAW_VALUES)
        assertTrue(HidLink.decodeRaw(report, report.size, out, LongArray(2)))
        // The candidate axes: the app's x is the sensor's -x, its y the sensor's z, its z the sensor's y.
        val s = deliver(pro2, out)
        assertArrayEquals(floatArrayOf(-out[0], out[2], out[1]), s.g, 0f)
        assertArrayEquals(floatArrayOf(-out[3] * G, out[5] * G, out[4] * G), s.a, 1e-5f)
        assertEquals(37.4f, s.temp, 1e-3f)
    }

    @Test fun `a family's unit factors scale its samples`() {
        // Should an owner's report show deg/s and m/s² on a family, the table's factors correct them.
        val degrees = pro.copy(imu = pro.imu!!.copy(gyroScale = (Math.PI / 180).toFloat(), accelScale = 1f / G))
        val s = deliver(degrees, floatArrayOf(0f, 0f, 90f, 0f, 0f, G, 0f, 0f, 0f, 30f))
        assertEquals((Math.PI / 2).toFloat(), s.g[1], 1e-5f)
        assertEquals(G, s.a[1], 1e-4f)
    }

    @Test fun `only a whole raw report with real numbers decodes`() {
        val out = FloatArray(HidLink.RAW_VALUES)
        val good = v1Payload(floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f, 7f), 40, ByteArray(6))
        assertTrue(HidLink.decodeV1Raw(0x0307, good, out))
        assertFalse(HidLink.decodeV1Raw(0x0308, good, out))                 // the glasses' own fused pose: not used
        assertFalse(HidLink.decodeV1Raw(0x0301, good, out))                 // a brightness report
        assertFalse(HidLink.decodeV1Raw(0x0307, good.copyOf(45), out))      // cut short
        val nan = v1Payload(floatArrayOf(1f, Float.NaN, 3f, 4f, 5f, 6f, 7f), 40, ByteArray(6))
        assertFalse(HidLink.decodeV1Raw(0x0307, nan, out))
        val inf = v1Payload(floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f, 7f, Float.POSITIVE_INFINITY, 9f), 36, ByteArray(10))
        assertFalse(HidLink.decodeV1Raw(0x0309, inf, out))
    }

    @Test fun `the candidate axes are rotations`() {
        // ImuAxes refuses a mirror when it is built: the table loading is the check.
        assertEquals(ImuAxes(-2, 3, -1), pro.imu!!.axes)
        assertEquals(ImuAxes(-2, 3, -1), luma.imu!!.axes)
        assertEquals(ImuAxes(-1, 3, 2), pro2.imu!!.axes)
    }

    private companion object {
        const val G = ImuAxes.STANDARD_GRAVITY
    }
}
