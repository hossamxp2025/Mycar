package dev.mycaropen.obd.protocol

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DtcTest {

    @Test
    fun `the top two bits choose the system letter`() {
        assertEquals("P0301", Dtcs.decodeOne(0x03, 0x01, DtcKind.STORED)?.code)
        assertEquals("C0300", Dtcs.decodeOne(0x43, 0x00, DtcKind.STORED)?.code)
        assertEquals("B0300", Dtcs.decodeOne(0x83, 0x00, DtcKind.STORED)?.code)
        assertEquals("U0100", Dtcs.decodeOne(0xC1, 0x00, DtcKind.STORED)?.code)
    }

    @Test
    fun `known codes decode to their published text`() {
        assertEquals("P0420", Dtcs.decodeOne(0x04, 0x20, DtcKind.STORED)?.code)
        assertEquals("P0171", Dtcs.decodeOne(0x01, 0x71, DtcKind.STORED)?.code)
        assertEquals("P1234", Dtcs.decodeOne(0x12, 0x34, DtcKind.STORED)?.code)
        assertEquals("U1FFF", Dtcs.decodeOne(0xDF, 0xFF, DtcKind.STORED)?.code)
    }

    @Test
    fun `an all zero pair is padding, not a fault`() {
        assertNull(Dtcs.decodeOne(0x00, 0x00, DtcKind.STORED))
    }

    @Test
    fun `codes round trip through the encoder`() {
        for (code in listOf("P0301", "P0420", "P0171", "C0300", "B1234", "U0100", "P3FFF")) {
            val (a, b) = Dtcs.encode(code).let { it[0] to it[1] }
            assertEquals(code, Dtcs.decodeOne(a, b, DtcKind.STORED)?.code, "round trip of $code")
        }
    }

    @Test
    fun `encoding rejects nonsense`() {
        assertFailsWith<IllegalArgumentException> { Dtcs.encode("P030") }
        assertFailsWith<IllegalArgumentException> { Dtcs.encode("X0301") }
        assertFailsWith<IllegalArgumentException> { Dtcs.encode("P9301") }
    }

    @Test
    fun `a CAN reply starts with a count byte`() {
        // 43 says two codes follow: P0301 and P0420.
        val data = intArrayOf(0x02, 0x03, 0x01, 0x04, 0x20, 0x00, 0x00)
        val codes = Dtcs.decode(data, DtcKind.STORED)
        assertEquals(listOf("P0301", "P0420"), codes.map { it.code })
        assertTrue(codes.all { it.kind == DtcKind.STORED })
    }

    @Test
    fun `padding past the count is not reported`() {
        val data = intArrayOf(0x01, 0x03, 0x01, 0x04, 0x20)
        assertEquals(listOf("P0301"), Dtcs.decode(data, DtcKind.STORED).map { it.code })
    }

    @Test
    fun `a count of zero yields no codes`() {
        assertEquals(emptyList(), Dtcs.decode(intArrayOf(0x00, 0x00, 0x00), DtcKind.STORED))
    }

    @Test
    fun `protocols without a count byte send pairs directly`() {
        val data = intArrayOf(0x03, 0x01, 0x04, 0x20)
        val codes = Dtcs.decode(data, DtcKind.PENDING, hasCountByte = false)
        assertEquals(listOf("P0301", "P0420"), codes.map { it.code })
        assertTrue(codes.all { it.kind == DtcKind.PENDING })
    }

    @Test
    fun `a truncated pair at the end is ignored`() {
        val data = intArrayOf(0x02, 0x03, 0x01, 0x04)
        assertEquals(listOf("P0301"), Dtcs.decode(data, DtcKind.STORED).map { it.code })
    }

    @Test
    fun `generic and manufacturer codes are told apart`() {
        assertTrue(Dtc("P0301", DtcKind.STORED).isGeneric)
        assertFalse(Dtc("P1301", DtcKind.STORED).isGeneric)
        assertEquals('U', Dtc("U0100", DtcKind.STORED).system)
    }

    @Test
    fun `each list has its own service number`() {
        assertEquals("03", DtcKind.STORED.requestHex)
        assertEquals("07", DtcKind.PENDING.requestHex)
        assertEquals("0A", DtcKind.PERMANENT.requestHex)
        assertEquals(0x0A, DtcKind.PERMANENT.mode)
    }

    @Test
    fun `a parsed reply decodes end to end`() {
        val reply = ElmParser.parse("43 02 03 01 04 20 00\r>")
        val payload = reply.payloadMode(0x03)
        assertContentEquals(intArrayOf(0x02, 0x03, 0x01, 0x04, 0x20, 0x00), payload)
        assertEquals(
            listOf("P0301", "P0420"),
            Dtcs.decode(payload!!, DtcKind.STORED).map { it.code },
        )
    }
}
