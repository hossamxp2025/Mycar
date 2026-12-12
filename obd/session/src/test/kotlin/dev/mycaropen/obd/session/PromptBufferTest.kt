package dev.mycaropen.obd.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PromptBufferTest {

    private fun bytes(s: String) = s.toByteArray(Charsets.US_ASCII)

    @Test
    fun `returns nothing until the prompt arrives`() {
        val buffer = PromptBuffer()
        assertNull(buffer.feed(bytes("41 0C 1A"), 8))
        assertFalse(buffer.isFinished())
        assertEquals("41 0C 1A", buffer.pending())
    }

    @Test
    fun `the prompt ends the message and is part of it`() {
        val buffer = PromptBuffer()
        val text = buffer.feed(bytes("41 0C 1A F8\r\r>"), 15)
        assertEquals("41 0C 1A F8\r\r>", text)
        assertTrue(buffer.isFinished())
    }

    @Test
    fun `a message split across reads is joined`() {
        val buffer = PromptBuffer()
        assertNull(buffer.feed(bytes("49 02 01 31"), 11))
        assertNull(buffer.feed(bytes(" 44 34"), 6))
        assertEquals("49 02 01 31 44 34\r>", buffer.feed(bytes("\r>"), 2))
    }

    @Test
    fun `only the bytes the read reported are taken`() {
        val buffer = PromptBuffer()
        // A read of 4 bytes into a buffer still holding the previous read's tail: the
        // stale bytes after the count must not reach the message.
        assertEquals("OK\r>", buffer.feed(bytes("OK\r>STALE"), 4))
    }

    @Test
    fun `the high bit is dropped`() {
        // A 7-bit serial line with the parity bit left set prints 'O' as 0xCF. Keeping the
        // eighth bit would turn every reply into mojibake and lose the prompt entirely.
        val buffer = PromptBuffer()
        val raw = byteArrayOf(0xCF.toByte(), 0xCB.toByte(), 0xBE.toByte())
        assertEquals("OK>", buffer.feed(raw, raw.size))
    }

    @Test
    fun `a flood is cut off rather than grown without limit`() {
        val buffer = PromptBuffer(maximum = 16)
        val text = buffer.feed(bytes("0123456789ABCDEFGHIJ"), 20)
        assertEquals("0123456789ABCDEFGHIJ", text)
        assertTrue(buffer.isFinished())
    }

    @Test
    fun `nothing more is taken once the message is complete`() {
        val buffer = PromptBuffer()
        assertEquals("OK>", buffer.feed(bytes("OK>"), 3))
        assertNull(buffer.feed(bytes("41 00>"), 6))
        assertEquals("OK>", buffer.pending())
    }

    @Test
    fun `a read of nothing is harmless`() {
        val buffer = PromptBuffer()
        assertNull(buffer.feed(ByteArray(0), 0))
        assertNull(buffer.feed(bytes("x"), 0))
        assertEquals("", buffer.pending())
    }
}
