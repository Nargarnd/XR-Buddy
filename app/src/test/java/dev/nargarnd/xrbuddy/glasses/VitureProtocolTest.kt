package dev.nargarnd.xrbuddy.glasses

import dev.nargarnd.xrbuddy.space.GlassesKey
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** XR Buddy's VITURE protocol pieces that don't need glasses: V1 framing, the model table, display-mode mapping. */
class VitureProtocolTest {

    @Test fun crcIsXmodem() {
        val check = "123456789".toByteArray()
        assertEquals(0x31C3, HidLink.crc16Xmodem(check, 0, check.size))
    }

    @Test fun v1PacketRoundTrip() {
        val payload = byteArrayOf(5, 0)
        val p = HidLink.buildV1(0x0006, payload)
        assertEquals(64, p.size)
        assertEquals(0xFF.toByte(), p[0]); assertEquals(0xFE.toByte(), p[1])
        assertEquals(14, p[4].toInt())            // payload + 12
        assertEquals(0x06, p[14].toInt())
        val crc = (p[2].toInt() and 0xff) or ((p[3].toInt() and 0xff) shl 8)
        assertEquals(HidLink.crc16Xmodem(p, 4, 14 + 2), crc)
        // The glasses answer with the same layout under FF FD (or FF FC), with the request's id.
        val reply = p.copyOf().also { it[1] = 0xFD.toByte() }
        val back = HidLink.parseV1(reply, reply.size)
        assertNotNull(back)
        assertEquals(0x0006, back!!.msgId)
        assertArrayEquals(payload, back.payload)
    }

    /** #107: what Gen1 glasses send starts with FF FC or FF FD, as VITURE's library reads it. */
    @Test fun v1ReadsTheGlassesHeaders() {
        val status = byteArrayOf(0, 7) // status ok, then the value
        for (second in listOf(0xFC, 0xFD)) {
            val r = HidLink.buildV1(0x0005, status).also { it[1] = second.toByte() }
            val back = HidLink.parseV1(r, r.size)
            assertNotNull("FF %02X".format(second), back)
            assertEquals(0x0005, back!!.msgId)
            assertArrayEquals(status, back.payload)
        }
        // A request's own header, or another first byte, is not a packet from the glasses.
        assertNull(HidLink.parseV1(HidLink.buildV1(0x0005, status), 64))
        assertNull(HidLink.parseV1(HidLink.buildV1(0x0005, status).also { it[0] = 0x7F; it[1] = 0xFD.toByte() }, 64))
        // A checksum that does not match is kept, as the library does.
        val bad = HidLink.buildV1(0x0005, status).also { it[1] = 0xFD.toByte(); it[2] = (it[2] + 1).toByte() }
        assertNotNull(HidLink.parseV1(bad, bad.size))
    }

    @Test fun v1RejectsOtherFraming() {
        val v2 = ByteArray(64).also { it[0] = 0x10 }
        assertNull(HidLink.parseV1(v2, v2.size))
        // Too short, or a length that runs past the report.
        val r = HidLink.buildV1(0x0005, byteArrayOf(0, 7)).also { it[1] = 0xFD.toByte() }
        assertNull(HidLink.parseV1(r, 17))
        assertNull(HidLink.parseV1(r.copyOf().also { it[4] = 60 }, r.size))
    }

    @Test fun modelTable() {
        val beast = VitureModel.of(0x1201)!!
        assertTrue(beast.native && beast.verified)
        assertEquals(5, beast.hidInterface)
        assertEquals(VitureFamily.Gen1, VitureModel.of(0x101D)!!.family)
        assertEquals(1, VitureModel.of(0x1141)!!.hidInterface)
        assertEquals(0, VitureModel.of(0x1301)!!.hidInterface)
        assertNull("Luma Ultra needs libcarina_vio", VitureModel.of(0x1101))
        val pids = VitureModel.ALL.flatMap { it.pids }
        assertEquals(pids.size, pids.toSet().size)
    }

    /**
     * The ids XR Buddy drives, with the market name VITURE's SDK (libglasses 2.4.0) gives each (asked
     * for every id 0x1000-0x13FF). A new id in the table needs its SDK name added here.
     */
    @Test fun modelNamesAreTheSdks() {
        val sdk = mapOf(
            0x1011 to "One", 0x1013 to "One", 0x1017 to "One", 0x1015 to "Lite", 0x101B to "Lite",
            0x1019 to "Pro", 0x101D to "Pro", 0x1121 to "Luma Pro", 0x1131 to "Luma", 0x1141 to "Luma Pro",
            0x1151 to "Luma Cyber", 0x1201 to "Beast", 0x1211 to "Beast", 0x1301 to "Pro 2",
        )
        sdk.forEach { (pid, name) -> assertEquals("0x${pid.toString(16)}", name, VitureModel.of(pid)?.name) }
        assertEquals("every id in the table has its SDK name here", sdk.keys, VitureModel.ALL.flatMap { it.pids }.toSet())
    }

    @Test fun bypassDisplayModes() {
        assertEquals(0x41, VitureModel.nativeToBypass(Viture.NATIVE_DISPLAY_1920_1200_60, 1200))
        assertEquals(0x31, VitureModel.nativeToBypass(Viture.NATIVE_DISPLAY_1920_1200_60, 1080))
        assertEquals(0x42, VitureModel.nativeToBypass(Viture.NATIVE_DISPLAY_3D_SBS_3840_1200_60, 1200))
        assertEquals(0x32, VitureModel.nativeToBypass(Viture.NATIVE_DISPLAY_3D_SBS_3840_1200_60, 1080))
        assertNull(VitureModel.nativeToBypass(Viture.NATIVE_DISPLAY_ULTRAWIDE_3840_1200_60, 1200))
        assertEquals(Canvas.Sbs3D, Canvas.of(VitureModel.bypassToNative(0x32)))
        assertEquals(Canvas.Standard, Canvas.of(VitureModel.bypassToNative(0x31)))
        assertEquals(Canvas.Standard, Canvas.of(VitureModel.bypassToNative(0x44)))
    }

    @Test fun capabilitiesFollowTheModel() {
        val pro = VitureModel.of(0x1019)!!.capabilities(camera = false)
        assertEquals(setOf(Canvas.Standard, Canvas.Sbs3D), pro.canvases)
        assertFalse(pro.dof || pro.displaySize || pro.wearSensor)
        assertTrue(pro.brightness && pro.dimming)
        assertFalse(VitureModel.of(0x1301)!!.capabilities(camera = false).dimming)
    }

    /** A mode read back is only doubted when the phone's display cannot be showing it. */
    @Test fun readBackIsCheckedAgainstTheDisplay() {
        assertEquals(1920, Viture.nativeDisplayWidth(Viture.NATIVE_DISPLAY_1920_1200_120))
        assertEquals(1920, Viture.nativeDisplayWidth(Viture.NATIVE_DISPLAY_1920_1080_60))
        assertEquals(3840, Viture.nativeDisplayWidth(Viture.NATIVE_DISPLAY_3D_SBS_3840_1200_60))
        assertEquals(3840, Viture.nativeDisplayWidth(Viture.NATIVE_DISPLAY_ULTRAWIDE_3840_1080_60))
        assertEquals(-1, Viture.nativeDisplayWidth(0x30)); assertEquals(-1, Viture.nativeDisplayWidth(-3))
        val fits = { code: Int, w: Int, hz: Float -> GlassesController.fitsDisplay(code, GlassesController.Shown(w, hz)) }
        // The stale read-backs seen on the Beast: Standard @120 on a display 3840 wide, or 1920 wide at 60 Hz.
        assertFalse(fits(Viture.NATIVE_DISPLAY_1920_1200_120, 3840, 60f))
        assertFalse(fits(Viture.NATIVE_DISPLAY_1920_1200_120, 1920, 60.000004f))
        assertFalse(fits(Viture.NATIVE_DISPLAY_3D_SBS_3840_1200_60, 1920, 60f))
        assertTrue(fits(Viture.NATIVE_DISPLAY_1920_1200_120, 1920, 119.9f))
        assertTrue(fits(Viture.NATIVE_DISPLAY_1920_1200_60, 1920, 59.94f))
        assertTrue(fits(0x35, 1920, 90f))
        assertFalse(fits(0x35, 1920, 120f))
        assertTrue(fits(Viture.NATIVE_DISPLAY_3D_SBS_3840_1200_60, 3840, 60f))
        assertTrue(fits(Viture.NATIVE_DISPLAY_ULTRAWIDE_3840_1200_60, 3840, 60f))
        // Nothing to check against: no display, an odd width or rate, an error code from the glasses.
        assertTrue(GlassesController.fitsDisplay(Viture.NATIVE_DISPLAY_1920_1200_120, null))
        assertTrue(fits(Viture.NATIVE_DISPLAY_1920_1200_120, 0, 0f))
        assertTrue(fits(Viture.NATIVE_DISPLAY_1920_1200_120, 1920, 0f))
        assertFalse(fits(Viture.NATIVE_DISPLAY_1920_1200_120, 3840, 0f))
        assertTrue(fits(-1, 3840, 60f))
    }

    /** Which mode counts when the read-back does not fit the display, and when it is stale. */
    @Test fun trustedModeAndStaleness() {
        val std120 = Viture.NATIVE_DISPLAY_1920_1200_120
        val std60 = Viture.NATIVE_DISPLAY_1920_1200_60
        val sbs = Viture.NATIVE_DISPLAY_3D_SBS_3840_1200_60
        val trusted = { read: Int, preferred: Int, shown: GlassesController.Shown? -> GlassesController.trustedMode(read, preferred, shown) }
        val wide60 = GlassesController.Shown(3840, 60f)
        val std60Shown = GlassesController.Shown(1920, 60f)
        val std120Shown = GlassesController.Shown(1920, 120f)
        // The read-back fits: it counts.
        assertEquals(std120, trusted(std120, std60, std120Shown))
        // It doesn't fit and the mode last sent does: the mode last sent counts.
        assertEquals(sbs, trusted(std120, sbs, wide60))
        // Neither fits: the read-back stays (the case that sends another code of the canvas first).
        assertEquals(std120, trusted(std120, std120, std60Shown))
        // No display to check against: the read-back.
        assertEquals(std120, trusted(std120, sbs, null))

        // Stale: the glasses report the mode to keep, the display shows another.
        assertTrue(GlassesController.isStale(std120, std120, std60Shown))
        assertTrue(GlassesController.isStale(std120, std120, wide60))
        assertFalse(GlassesController.isStale(std120, std120, std120Shown))
        assertFalse(GlassesController.isStale(std120, std120, null))
        // Another mode than the one to keep is sent anyway, without the detour.
        assertFalse(GlassesController.isStale(std60, std120, std120Shown))
        // A read-back replaced by trustedMode fits the display, so it is never stale.
        val current = trusted(std120, sbs, wide60)
        assertFalse(GlassesController.isStale(current, sbs, wide60))
    }

    /** The code sent first when the glasses ignore a mode they believe they are in. */
    @Test fun siblingIsAnotherCodeOfTheSameCanvas() {
        assertEquals(Viture.NATIVE_DISPLAY_1920_1200_60, Canvas.Standard.sibling(Viture.NATIVE_DISPLAY_1920_1200_120))
        assertEquals(Viture.NATIVE_DISPLAY_1920_1200_120, Canvas.Standard.sibling(Viture.NATIVE_DISPLAY_1920_1200_60))
        assertEquals(Viture.NATIVE_DISPLAY_3D_SBS_3840_1080_60, Canvas.Sbs3D.sibling(Viture.NATIVE_DISPLAY_3D_SBS_3840_1200_60))
        assertEquals(Viture.NATIVE_DISPLAY_ULTRAWIDE_3840_1080_60, Canvas.UltraWide.sibling(Viture.NATIVE_DISPLAY_ULTRAWIDE_3840_1200_60))
        for (c in Canvas.entries) for (code in listOf(c.code(false), c.code(true))) {
            val other = c.sibling(code)
            assertNotNull(other); assertTrue(other != code); assertEquals(c, Canvas.of(other!!))
        }
    }

    /** #103: the SDK's serial hash, SHA-256 of the reply's printable bytes, as lower-case hex. */
    @Test fun serialHashIsTheSdks() {
        val abc = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad" // SHA-256("abc")
        assertEquals(abc, HidLink.serialHash(byteArrayOf(0, 'a'.code.toByte(), 'b'.code.toByte(), 'c'.code.toByte(), 0, 0, 0)))
        assertEquals(abc, HidLink.serialHash("abc".toByteArray()))
        assertEquals("", HidLink.serialHash(byteArrayOf(0, 0, 0x7F, 0x1F)))
        assertEquals(0x3002, VitureModel.of(0x1201)!!.ids.serial)
        assertEquals(0x0010, VitureModel.of(0x1019)!!.ids.serial)
    }

    /** #103: the stores' key is the serial hash where there is one, else the model's name. */
    @Test fun storesAreKeptPerSerial() {
        assertEquals("ab12", GlassesKey.of("ab12", "Beast"))
        assertEquals("Beast", GlassesKey.of("", "Beast"))
        assertEquals("glasses", GlassesKey.of("", ""))
        assertEquals("Beast", GlassesKey.legacy("Beast"))
    }
}
