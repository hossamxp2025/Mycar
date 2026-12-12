package dev.mycaropen.obd.transport

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ResponseAssemblerTest {

    private fun ResponseAssembler.feed(text: String): String? =
        append(text.toByteArray(Charsets.US_ASCII))

    @Test
    fun `a whole reply in one piece comes straight back`() {
        val a = ResponseAssembler()
        assertEquals("41 0C 1A F8\r\r>", a.feed("41 0C 1A F8\r\r>"))
    }

    @Test
    fun `nothing is returned before the prompt`() {
        val a = ResponseAssembler()
        assertNull(a.feed("41 0C "))
        assertNull(a.feed("1A F8\r\r"))
        assertEquals("41 0C 1A F8\r\r>", a.feed(">"))
    }

    @Test
    fun `a reply split mid byte is rejoined`() {
        // This is what BLE does: twenty-byte notifications that land anywhere.
        val a = ResponseAssembler()
        assertNull(a.feed("41 0"))
        assertNull(a.feed("C 1A F"))
        assertEquals("41 0C 1A F8\r>", a.feed("8\r>"))
    }

    @Test
    fun `byte at a time still works`() {
        val a = ResponseAssembler()
        val text = "41 0D 64\r\r>"
        var result: String? = null
        for (c in text) result = a.feed(c.toString())
        assertEquals(text, result)
    }

    @Test
    fun `two replies in one read are handed back one at a time`() {
        val a = ResponseAssembler()
        assertEquals("41 0D 64\r>", a.feed("41 0D 64\r>41 0C 1A F8\r>"))
        assertEquals("41 0C 1A F8\r>", a.take())
        assertNull(a.take())
    }

    @Test
    fun `stray nulls are dropped rather than landing inside a hex token`() {
        val a = ResponseAssembler()
        val bytes = byteArrayOf(0x34, 0x31, 0x00, 0x20, 0x30, 0x44, 0x3E) // "41\u0000 0D>"
        assertEquals("41 0D>", a.append(bytes))
    }

    @Test
    fun `only the requested number of bytes is read from the array`() {
        val a = ResponseAssembler()
        val buf = "41 0D 64\r>XXXXXXXX".toByteArray(Charsets.US_ASCII)
        assertEquals("41 0D 64\r>", a.append(buf, 10))
        assertEquals(0, a.pendingLength)
    }

    @Test
    fun `an endless stream is dropped instead of growing without limit`() {
        val a = ResponseAssembler(maxBytes = 64)
        repeat(10) { assertNull(a.feed("0123456789")) }
        assertTrue(a.overflowed)
        assertTrue(a.resyncing)
        assertEquals(0, a.pendingLength)
    }

    @Test
    fun `reset clears the buffer and the overflow flag`() {
        val a = ResponseAssembler(maxBytes = 64)
        repeat(10) { a.feed("0123456789") }
        a.reset()
        assertFalse(a.overflowed)
        assertEquals(0, a.pendingLength)
        assertEquals("41 0D 64\r>", a.feed("41 0D 64\r>"))
    }

    @Test
    fun `after an overflow the next whole reply is picked up again`() {
        val a = ResponseAssembler(maxBytes = 32)
        // A clone stuck in a loop: no prompt, just noise.
        repeat(5) { a.feed("NOISENOISENOISE") }
        assertTrue(a.overflowed)
        // The tail of the noise, then a prompt, then a clean reply.
        assertNull(a.feed("more noise>"))
        assertEquals("41 0D 64\r>", a.feed("41 0D 64\r>"))
    }

    @Test
    fun `pending shows what arrived but never finished`() {
        val a = ResponseAssembler()
        a.feed("41 0C 1A")
        assertEquals("41 0C 1A", a.pending())
        assertEquals(8, a.pendingLength)
    }
}
