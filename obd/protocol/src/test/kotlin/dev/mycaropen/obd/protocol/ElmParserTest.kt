package dev.mycaropen.obd.protocol

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ElmParserTest {

    @Test
    fun `a plain single frame yields its bytes`() {
        val r = ElmParser.parse("41 0C 1A F8\r\r>")
        assertEquals(ReplyStatus.DATA, r.status)
        assertContentEquals(intArrayOf(0x41, 0x0C, 0x1A, 0xF8), r.bytes)
    }

    @Test
    fun `spaces are optional`() {
        val r = ElmParser.parse("410C1AF8\r>")
        assertContentEquals(intArrayOf(0x41, 0x0C, 0x1A, 0xF8), r.bytes)
    }

    @Test
    fun `the search notice is not mistaken for data`() {
        val r = ElmParser.parse("SEARCHING...\r41 0C 1A F8\r\r>")
        assertEquals(ReplyStatus.DATA, r.status)
        assertContentEquals(intArrayOf(0x41, 0x0C, 0x1A, 0xF8), r.bytes)
    }

    @Test
    fun `a CAN header and its length byte are stripped`() {
        val r = ElmParser.parse("7E8 04 41 0C 1A F8\r\r>")
        assertContentEquals(intArrayOf(0x41, 0x0C, 0x1A, 0xF8), r.bytes)
    }

    @Test
    fun `padding after the declared length is dropped`() {
        val r = ElmParser.parse("7E8 04 41 0C 1A F8 00 00\r\r>")
        assertContentEquals(intArrayOf(0x41, 0x0C, 0x1A, 0xF8), r.bytes)
    }

    @Test
    fun `a twenty nine bit header is stripped too`() {
        val r = ElmParser.parse("18DAF110 04 41 0C 1A F8\r>")
        assertContentEquals(intArrayOf(0x41, 0x0C, 0x1A, 0xF8), r.bytes)
    }

    @Test
    fun `numbered lines are reassembled in order and truncated to the declared length`() {
        val text = """
            014
            0: 49 02 01 31 46 41
            1: 48 50 34 35 53 38 4C
            2: 36 31 33 33 32 37 36
            >
        """.trimIndent()
        val r = ElmParser.parse(text)
        assertEquals(ReplyStatus.DATA, r.status)
        assertEquals(0x14, r.bytes.size)
        assertEquals(0x49, r.bytes[0])
        assertEquals(0x02, r.bytes[1])
        assertEquals(0x36, r.bytes.last())
    }

    @Test
    fun `numbered lines out of order are sorted`() {
        val text = "014\r2: 36 31 33 33 32 37 36\r0: 49 02 01 31 46 41\r1: 48 50 34 35 53 38 4C\r>"
        val r = ElmParser.parse(text)
        assertEquals(0x49, r.bytes[0])
        assertEquals(0x48, r.bytes[6])
    }

    @Test
    fun `raw ISO-TP frames are reassembled`() {
        val text = """
            7E8 10 14 49 02 01 31 46 41
            7E8 21 48 50 34 35 53 38 4C
            7E8 22 36 31 33 33 32 37 36
            >
        """.trimIndent()
        val r = ElmParser.parse(text)
        assertEquals(ReplyStatus.DATA, r.status)
        assertEquals(0x14, r.bytes.size)
        assertEquals(0x49, r.bytes[0])
        assertEquals(0x36, r.bytes.last())
    }

    @Test
    fun `status words map to their own statuses`() {
        assertEquals(ReplyStatus.NO_DATA, ElmParser.parse("NO DATA\r\r>").status)
        assertEquals(ReplyStatus.BUS_ERROR, ElmParser.parse("UNABLE TO CONNECT\r>").status)
        assertEquals(ReplyStatus.BUS_ERROR, ElmParser.parse("CAN ERROR\r>").status)
        assertEquals(ReplyStatus.BUS_ERROR, ElmParser.parse("BUS INIT: ERROR\r>").status)
        assertEquals(ReplyStatus.ADAPTER_ERROR, ElmParser.parse("STOPPED\r>").status)
        assertEquals(ReplyStatus.ADAPTER_ERROR, ElmParser.parse("BUFFER FULL\r>").status)
        assertEquals(ReplyStatus.ADAPTER_ERROR, ElmParser.parse("?\r>").status)
    }

    @Test
    fun `a bare prompt is empty, not data`() {
        assertEquals(ReplyStatus.EMPTY, ElmParser.parse(">").status)
        assertEquals(ReplyStatus.EMPTY, ElmParser.parse("\r\r>").status)
    }

    @Test
    fun `a negative response carries its code`() {
        val r = ElmParser.parse("7F 22 31\r>")
        assertEquals(ReplyStatus.NEGATIVE, r.status)
        assertEquals(0x31, r.negativeCode)
    }

    @Test
    fun `raw text is kept for the log`() {
        assertEquals("NO DATA", ElmParser.parse("  NO DATA  \r\r").raw)
    }

    // ── payload extraction ─────────────────────────────────────────────────

    @Test
    fun `payload drops the service and pid echo`() {
        val r = ElmParser.parse("41 0C 1A F8\r>")
        assertContentEquals(intArrayOf(0x1A, 0xF8), r.payload01(0x0C))
    }

    @Test
    fun `a reply for another pid is refused`() {
        // A stale reply must never be attributed to the parameter now being read.
        val r = ElmParser.parse("41 0D 64\r>")
        assertNull(r.payload01(0x0C))
    }

    @Test
    fun `a non-data reply has no payload`() {
        assertNull(ElmParser.parse("NO DATA\r>").payload01(0x0C))
    }

    @Test
    fun `payload for another mode`() {
        val r = ElmParser.parse("43 02 01 43 01 71\r>")
        val p = r.payloadMode(0x03)
        assertNotNull(p)
        assertEquals(0x02, p[0])
        assertNull(r.payloadMode(0x01))
    }

    @Test
    fun `a decoded round trip gives the expected reading`() {
        val r = ElmParser.parse("41 0C 1A F8\r\r>")
        val data = r.payload01(0x0C)
        assertNotNull(data)
        assertEquals(1726.0, J1979.RPM.decode(data))
    }

    @Test
    fun `hex scanning ignores stray characters without merging digits`() {
        assertContentEquals(intArrayOf(0x41, 0x0C), ElmParser.hexBytes("41 0C"))
        assertContentEquals(intArrayOf(0x41, 0x0C), ElmParser.hexBytes("41xx0C"))
        assertContentEquals(intArrayOf(0x41), ElmParser.hexBytes("41 C"))
    }

    @Test
    fun `equality compares byte contents`() {
        val a = ElmParser.parse("41 0C 1A F8\r>")
        val b = ElmParser.parse("41 0C 1A F8\r>")
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertTrue(a != ElmParser.parse("41 0C 1A F9\r>"))
    }
}
