package dev.mycaropen.obd.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ElmTest {

    private val name = "ELM327 v1.5"

    private fun handshake(vararg extra: Pair<String, String>): Map<String, String> =
        buildMap {
            put("ATZ", "\r\rELM327 v1.5\r\r>")
            for (command in Handshake.SETUP) put(command, "OK\r\r>")
            put("ATI", "$name\r\r>")
            putAll(extra)
        }

    @Test
    fun `the handshake runs in order and reports the adapter`() {
        val link = FakeLink(handshake())
        val elm = Elm(link)
        assertEquals(name, elm.initialize())
        assertEquals(listOf("ATZ") + Handshake.SETUP + "ATI", link.sent)
        assertEquals(name, elm.identity)
        assertTrue(elm.warnings.isEmpty())
        assertTrue(elm.isOpen)
    }

    @Test
    fun `headers are left off`() {
        // TransmissionCanRead turns headers on around its own reads and puts them back,
        // so anything that starts the session with ATH1 would quietly break it.
        val link = FakeLink(handshake())
        Elm(link).initialize()
        assertTrue(link.sent.contains("ATH0"))
        assertFalse(link.sent.contains("ATH1"))
    }

    @Test
    fun `an adapter that will not name itself falls back to its reset banner`() {
        val link = FakeLink(handshake("ATI" to ">"))
        assertEquals("ELM327 v1.5", Elm(link).initialize())
    }

    @Test
    fun `silence from the adapter is a failure, not an empty name`() {
        val link = FakeLink(mapOf())
        val elm = Elm(link)
        assertFailsWith<IllegalStateException> { elm.initialize() }
        assertFalse(elm.isOpen)
    }

    @Test
    fun `an adapter that only prints an error is not accepted as identified`() {
        val link = FakeLink(handshake("ATZ" to "BUS INIT: ERROR\r>", "ATI" to "?\r>"))
        assertFailsWith<IllegalStateException> { Elm(link).initialize() }
    }

    @Test
    fun `a setup command the adapter refuses is noted, not fatal`() {
        // ATAT is absent from several clones. Adaptive timing is a speed optimisation, so
        // losing it costs latency rather than correctness, and the session continues.
        val link = FakeLink(handshake("ATAT1" to "?\r>"))
        val elm = Elm(link)
        assertEquals(name, elm.initialize())
        assertEquals(listOf("ATAT1 -> ?"), elm.warnings)
    }

    @Test
    fun `a refused protocol search is fatal`() {
        // Without ATSP0 the adapter is on whatever protocol it was left on, and a read
        // that fails cannot be told apart from a car that is not answering.
        val link = FakeLink(handshake("ATSP0" to "?\r>"))
        val elm = Elm(link)
        assertFailsWith<IllegalStateException> { elm.initialize() }
        assertFalse(elm.isOpen)
    }

    @Test
    fun `a command that would write to the car never reaches the link`() {
        // Service 04 clears stored codes and the freeze frame. This app reads.
        val link = FakeLink(handshake())
        val elm = Elm(link)
        elm.initialize()
        link.sent.clear()
        assertFailsWith<IllegalArgumentException> { elm.ask("04") }
        assertTrue(link.sent.isEmpty())
        assertTrue(elm.isOpen)
    }

    @Test
    fun `a link failure closes the session for good`() {
        val link = FakeLink(handshake())
        val elm = Elm(link)
        elm.initialize()
        link.failWith = java.io.IOException("the radio went away")
        assertFailsWith<java.io.IOException> { elm.ask("0100") }
        assertFalse(elm.isOpen)
        // The unread bytes of the half-finished exchange would be read as the answer to
        // the next command, so the link goes rather than being reused.
        assertEquals(1, link.closes)
        assertFailsWith<IllegalStateException> { elm.ask("0100") }
    }

    @Test
    fun `asking after close is refused and closing twice is harmless`() {
        val link = FakeLink(handshake())
        val elm = Elm(link)
        elm.initialize()
        elm.close()
        elm.close()
        assertEquals(1, link.closes)
        assertFailsWith<IllegalStateException> { elm.ask("0100") }
    }

    @Test
    fun `the time of the last reply is recorded`() {
        val link = FakeLink(handshake())
        val elm = Elm(link)
        assertEquals(0L, elm.lastReplyNanos)
        elm.initialize()
        assertTrue(elm.lastReplyNanos > 0L)
    }
}

/** The handshake these tests expect, kept in one place. */
internal object Handshake {
    val SETUP = listOf("ATE0", "ATH0", "ATL0", "ATS1", "ATAT1", "ATSP0")

    fun replies(name: String = "ELM327 v1.5"): Map<String, String> = buildMap {
        put("ATZ", "\r\r$name\r\r>")
        for (command in SETUP) put(command, "OK\r\r>")
        put("ATI", "$name\r\r>")
    }
}
