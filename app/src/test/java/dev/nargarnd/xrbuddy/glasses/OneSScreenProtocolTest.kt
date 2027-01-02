package dev.nargarnd.xrbuddy.glasses

import dev.nargarnd.xrbuddy.glasses.XrealProtocol.Reply
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class OneSScreenProtocolTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test fun readsAndRecenterHaveDifferentEmptyPayloads() {
        assertArrayEquals(
            bytes(0x28, 0x9D, 0, 0, 0, 6, 0x80, 0, 0, 1, 0x18, 0),
            XrealProtocol.request(XrealProtocol.GET_SCREEN_SIZE, 1, XrealProtocol.GET),
        )
        assertArrayEquals(
            bytes(0x28, 0xA0, 0, 0, 0, 6, 0x80, 0, 0, 2, 0x18, 0),
            XrealProtocol.request(XrealProtocol.GET_SCREEN_DISTANCE, 2, XrealProtocol.GET),
        )
        assertArrayEquals(
            bytes(0x28, 0xB9, 0, 0, 0, 6, 0x80, 0, 0, 3, 0x18, 0),
            XrealProtocol.request(XrealProtocol.GET_SCREEN_DIAGONAL, 3, XrealProtocol.GET),
        )
        assertArrayEquals(
            bytes(0x28, 0x27, 0, 0, 0, 6, 0x80, 0, 0, 4, 0x1A, 0),
            XrealProtocol.request(XrealProtocol.RECENTER, 4, XrealProtocol.RECENTER_BODY),
        )
    }

    @Test fun writesUseLittleEndianFloatsInsideBigEndianFrames() {
        assertArrayEquals(
            bytes(0x28, 0x9E, 0, 0, 0, 11, 0x80, 0, 1, 2, 0x1A, 5, 0x0D, 0x33, 0x33, 0x73, 0x3F),
            XrealProtocol.request(XrealProtocol.SET_SCREEN_SIZE, 0x102, XrealProtocol.setFloat(0.95f)),
        )
        assertArrayEquals(
            bytes(0x28, 0xA1, 0, 0, 0, 11, 0x80, 0, 1, 3, 0x1A, 5, 0x0D, 0, 0, 0x80, 0x40),
            XrealProtocol.request(XrealProtocol.SET_SCREEN_DISTANCE, 0x103, XrealProtocol.setFloat(4f)),
        )
    }

    @Test fun valuesMayHaveAnExplicitStatusAndRefusalTakesPrecedence() {
        val size = XrealProtocol.reply(bytes(0x22, 5, 0x15, 0x33, 0x33, 0x73, 0x3F))
        assertEquals(Reply.Decimal(0.95f), size)
        assertEquals("value 0.95", size.said)
        assertFalse(size.isVersion)
        val distance = bytes(0x15, 0, 0, 0x80, 0x40)
        assertEquals(Reply.Decimal(4f), XrealProtocol.reply(bytes(0x22, 7, 8, 0) + distance))
        assertEquals(Reply.Refused(1), XrealProtocol.reply(bytes(0x22, 7, 8, 1) + distance))
        assertEquals(Reply.Refused(1), XrealProtocol.reply(bytes(0x22, 7) + distance + bytes(8, 1)))
    }

    @Test fun missingValuesAreNotScreenMeasurements() {
        assertEquals(Reply.Ok, XrealProtocol.reply(bytes(0x22, 0)))
        assertEquals(Reply.Ok, XrealProtocol.reply(bytes(0x22, 2, 8, 0)))
        assertEquals(Reply.Number(4), XrealProtocol.reply(bytes(0x22, 2, 0x10, 4)))
        assertEquals(Reply.Decimal(0f), XrealProtocol.reply(bytes(0x22, 5, 0x15, 0, 0, 0, 0)))
    }

    @Test fun nonFiniteMeasurementsAreRejectedInBothDirections() {
        for (value in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) { XrealProtocol.setFloat(value) }
            val bits = value.toBits()
            val body = bytes(0x22, 5, 0x15, bits, bits ushr 8, bits ushr 16, bits ushr 24)
            assertEquals(Reply.Odd(body.size), XrealProtocol.reply(body))
        }
    }

    @Test fun damagedOrAmbiguousRepliesHaveNoUsableValue() {
        val value = bytes(0x15, 0, 0, 0x80, 0x40)
        val overflow = bytes(0x80, 0x80, 0x80, 0x80, 0x10)
        for (body in listOf(
            bytes(0x22, 4, 0x15, 0, 0, 0x80),
            bytes(0x22, 5) + value + bytes(0),
            bytes(0x22, 10) + value + value,
            bytes(0x22, 7, 0x10, 4) + value,
            bytes(0x22, 7) + value + bytes(0x12, 0),
            bytes(0x22, 9, 8, 1, 8, 0) + value,
            bytes(0x22, 11, 8) + overflow + value,
            bytes(0x22) + overflow,
        )) assertEquals(Reply.Odd(body.size), XrealProtocol.reply(body))
    }
}
