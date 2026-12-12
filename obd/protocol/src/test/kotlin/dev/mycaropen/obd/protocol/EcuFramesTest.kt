package dev.mycaropen.obd.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EcuFramesTest {

    private fun hex(vararg v: Int) = v

    @Test
    fun `headerless single frame is one anonymous message`() {
        val m = EcuFrames.split("41 0C 1A F8\r\r>")
        assertEquals(1, m.size)
        assertEquals("", m[0].source)
        assertEquals(false, m[0].can)
        assertTrue(intArrayOf(0x41, 0x0C, 0x1A, 0xF8).contentEquals(m[0].data))
    }

    @Test
    fun `can header and pci are stripped`() {
        val m = EcuFrames.split("7E8 04 41 0C 1A F8\r\r>")
        assertEquals(1, m.size)
        assertEquals("7E8", m[0].source)
        assertEquals(true, m[0].can)
        assertTrue(intArrayOf(0x41, 0x0C, 0x1A, 0xF8).contentEquals(m[0].data))
    }

    @Test
    fun `two control units answering the same request stay apart`() {
        val m = EcuFrames.split("7E8 04 41 0C 1A F8\r7E9 04 41 0C 00 00\r\r>")
        assertEquals(2, m.size)
        assertEquals(listOf("7E8", "7E9"), m.map { it.source })
        assertTrue(intArrayOf(0x41, 0x0C, 0x1A, 0xF8).contentEquals(m[0].data))
        assertTrue(intArrayOf(0x41, 0x0C, 0x00, 0x00).contentEquals(m[1].data))
    }

    @Test
    fun `iso tp frames from one unit are reassembled to the declared length`() {
        val m = EcuFrames.split(
            "7E8 10 14 49 02 01 31 44 34\r" +
                "7E8 21 47 50 30 30 52 35 35\r" +
                "7E8 22 42 31 32 33 34 35 36\r\r>",
        )
        assertEquals(1, m.size)
        assertEquals("7E8", m[0].source)
        assertEquals(0x14, m[0].data.size)
        assertEquals(0x49, m[0].data[0])
        assertEquals(0x36, m[0].data.last())
    }

    @Test
    fun `interleaved multi frame answers from two units come apart`() {
        val m = EcuFrames.split(
            "7E8 10 14 49 02 01 31 44 34\r" +
                "7E9 03 7F 09 12\r" +
                "7E8 21 47 50 30 30 52 35 35\r" +
                "7E8 22 42 31 32 33 34 35 36\r\r>",
        )
        assertEquals(2, m.size)
        assertEquals("7E8", m[0].source)
        assertEquals(0x14, m[0].data.size)
        assertEquals("7E9", m[1].source)
        assertTrue(intArrayOf(0x7F, 0x09, 0x12).contentEquals(m[1].data))
    }

    @Test
    fun `numbered rows are one message cut to the declared length`() {
        val m = EcuFrames.split(
            "014\r0: 49 02 01 31 44 34 47\r1: 50 30 30 52 35 35 42\r2: 31 32 33 34 35 36 00\r\r>",
        )
        assertEquals(1, m.size)
        assertEquals("", m[0].source)
        assertEquals(true, m[0].can)
        assertEquals(0x14, m[0].data.size)
        assertEquals(0x36, m[0].data.last())
    }

    @Test
    fun `numbered rows out of order are sorted by their index`() {
        val m = EcuFrames.split("00A\r1: 47 50 30 30 52\r0: 49 02 01 31 44\r\r>")
        assertEquals(1, m.size)
        assertTrue(
            intArrayOf(0x49, 0x02, 0x01, 0x31, 0x44, 0x47, 0x50, 0x30, 0x30, 0x52)
                .contentEquals(m[0].data),
        )
    }

    @Test
    fun `a twenty nine bit header is recognised`() {
        val m = EcuFrames.split("18DAF110 03 41 0C 1A\r\r>")
        assertEquals(1, m.size)
        assertEquals("18DAF110", m[0].source)
        assertEquals(true, m[0].can)
        assertTrue(intArrayOf(0x41, 0x0C, 0x1A).contentEquals(m[0].data))
    }

    @Test
    fun `spaces off still yields a header and bytes`() {
        val m = EcuFrames.split("7E804410C1AF8\r\r>")
        assertEquals(1, m.size)
        assertEquals("7E8", m[0].source)
        assertTrue(intArrayOf(0x41, 0x0C, 0x1A, 0xF8).contentEquals(m[0].data))
    }

    @Test
    fun `an iso 9141 frame is split on its own checksum`() {
        // 48 6B 10 | 41 0C 1A F8 | checksum
        val sum = (0x48 + 0x6B + 0x10 + 0x41 + 0x0C + 0x1A + 0xF8) and 0xFF
        val m = EcuFrames.split("48 6B 10 41 0C 1A F8 %02X\r\r>".format(sum))
        assertEquals(1, m.size)
        assertEquals("10", m[0].source)
        assertEquals(false, m[0].can)
        assertTrue(intArrayOf(0x41, 0x0C, 0x1A, 0xF8).contentEquals(m[0].data))
    }

    @Test
    fun `a long headerless line whose checksum does not add up is left whole`() {
        val m = EcuFrames.split("48 6B 10 41 0C 1A F8 00\r\r>")
        assertEquals(1, m.size)
        assertEquals("", m[0].source)
        assertEquals(8, m[0].data.size)
        assertEquals(0x48, m[0].data[0])
    }

    @Test
    fun `status words produce no messages`() {
        for (word in listOf("NO DATA", "UNABLE TO CONNECT", "CAN ERROR", "STOPPED", "BUFFER FULL")) {
            assertEquals(emptyList(), EcuFrames.split("$word\r\r>"), word)
        }
    }

    @Test
    fun `an empty reply produces no messages`() {
        assertEquals(emptyList(), EcuFrames.split(""))
        assertEquals(emptyList(), EcuFrames.split("\r\r>"))
    }

    @Test
    fun `searching noise is not mistaken for data`() {
        val m = EcuFrames.split("SEARCHING...\r7E8 04 41 0C 1A F8\r\r>")
        assertEquals(1, m.size)
        assertTrue(intArrayOf(0x41, 0x0C, 0x1A, 0xF8).contentEquals(m[0].data))
    }

    @Test
    fun `a negative response is returned as data for the caller to read`() {
        val m = EcuFrames.split("7E8 03 7F 01 12\r\r>")
        assertEquals(1, m.size)
        assertTrue(intArrayOf(0x7F, 0x01, 0x12).contentEquals(m[0].data))
    }

    @Test
    fun `two single frames from one unit stay two messages`() {
        val m = EcuFrames.split("7E8 03 41 0C 1A\r7E8 03 41 0D 20\r\r>")
        assertEquals(2, m.size)
        assertTrue(m.all { it.source == "7E8" })
        assertTrue(intArrayOf(0x41, 0x0C, 0x1A).contentEquals(m[0].data))
        assertTrue(intArrayOf(0x41, 0x0D, 0x20).contentEquals(m[1].data))
    }
}
