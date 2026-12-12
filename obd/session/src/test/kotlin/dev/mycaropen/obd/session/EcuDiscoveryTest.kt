package dev.mycaropen.obd.session

import dev.mycaropen.obd.protocol.ReplyStatus
import java.util.function.Consumer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class EcuDiscoveryTest {

    /** The supported-PID mask for PIDs 01-20, as a CAN bus prints it with headers on. */
    private val goodReply = "7E8 06 41 00 BE 3F A8 13\r\r>"

    private fun opened(
        replies: Map<String, String> = emptyMap(),
        sequence: Map<String, List<String>> = emptyMap(),
    ): Pair<Elm, FakeLink> {
        val link = FakeLink(Handshake.replies() + replies, sequence)
        val elm = Elm(link)
        elm.initialize()
        link.sent.clear()
        return elm to link
    }

    @Test
    fun `a car that answers the automatic search costs one request`() {
        val (elm, link) = opened(mapOf("0100" to goodReply))
        assertEquals(goodReply, EcuDiscovery.discover(elm))
        assertEquals(listOf("0100"), link.sent)
    }

    @Test
    fun `headers off is understood too`() {
        val (elm, _) = opened(mapOf("0100" to "41 00 BE 3F A8 13\r\r>"))
        assertEquals("41 00 BE 3F A8 13\r\r>", EcuDiscovery.discover(elm))
    }

    @Test
    fun `when the automatic search finds nothing each protocol is named`() {
        val (elm, link) = opened(
            replies = mapOf("ATTP6" to "OK\r>"),
            sequence = mapOf("0100" to listOf("NO DATA\r\r>", goodReply)),
        )
        assertEquals(goodReply, EcuDiscovery.discover(elm))
        assertEquals(listOf("0100", "ATTP6", "0100"), link.sent)
    }

    @Test
    fun `a protocol the adapter will not set is skipped without a request`() {
        // Asking 0100 on a protocol ATTP refused would spend the bus timeout proving what
        // the adapter has already said: this hardware cannot speak it.
        val (elm, link) = opened(
            replies = mapOf("ATTP6" to "?\r>", "ATTP7" to "OK\r>"),
            sequence = mapOf("0100" to listOf("NO DATA\r\r>", goodReply)),
        )
        assertEquals(goodReply, EcuDiscovery.discover(elm))
        assertEquals(listOf("0100", "ATTP6", "ATTP7", "0100"), link.sent)
    }

    @Test
    fun `CAN is tried before the older buses`() {
        val (elm, link) = opened(
            replies = mapOf(
                "ATTP6" to "OK\r>", "ATTP7" to "OK\r>", "ATTP8" to "OK\r>",
                "ATTP9" to "OK\r>", "ATTP5" to "OK\r>", "ATTP4" to "OK\r>",
                "ATTP3" to "OK\r>",
            ),
            sequence = mapOf("0100" to listOf("NO DATA\r>")),
        )
        assertFailsWith<EcuUnavailableException> { EcuDiscovery.discover(elm) }
        assertEquals(
            listOf("ATTP6", "ATTP7", "ATTP8", "ATTP9", "ATTP5", "ATTP4", "ATTP3"),
            link.sent.filter { it.startsWith("ATTP") },
        )
    }

    @Test
    fun `J1850 is left to the caller`() {
        // Protocols 1 and 2 are North-America-only and pre-2001; the caller falls back to
        // them itself, so trying them here would only lengthen every failed search.
        val (elm, link) = opened(sequence = mapOf("0100" to listOf("NO DATA\r>")))
        assertFailsWith<EcuUnavailableException> { EcuDiscovery.discover(elm) }
        assertTrue(link.sent.none { it == "ATTP1" || it == "ATTP2" })
    }

    @Test
    fun `the failure carries how the last attempt ended`() {
        val (elm, _) = opened(sequence = mapOf("0100" to listOf("NO DATA\r>")))
        val thrown = assertFailsWith<EcuUnavailableException> { EcuDiscovery.discover(elm) }
        assertEquals(ReplyStatus.NO_DATA, thrown.lastStatus)
    }

    @Test
    fun `an adapter that cannot reach a bus reports that, not missing data`() {
        val (elm, _) = opened(sequence = mapOf("0100" to listOf("UNABLE TO CONNECT\r>")))
        val thrown = assertFailsWith<EcuUnavailableException> { EcuDiscovery.discover(elm) }
        assertEquals(ReplyStatus.BUS_ERROR, thrown.lastStatus)
    }

    @Test
    fun `an answer to some other request is not mistaken for proof of life`() {
        // A reply left in the adapter's buffer from an earlier command parses as hex and
        // is long enough; only the 41 00 echo tells it apart from the mask we asked for.
        val (elm, _) = opened(sequence = mapOf("0100" to listOf("41 0C 1A F8 00 00\r>")))
        assertFailsWith<EcuUnavailableException> { EcuDiscovery.discover(elm) }
    }

    @Test
    fun `a truncated mask is not accepted`() {
        val (elm, _) = opened(sequence = mapOf("0100" to listOf("41 00 BE 3F\r>")))
        assertFailsWith<EcuUnavailableException> { EcuDiscovery.discover(elm) }
    }

    @Test
    fun `progress names each protocol and the caller may pause between them`() {
        val seen = mutableListOf<String>()
        var pauses = 0
        val (elm, _) = opened(
            replies = mapOf("ATTP6" to "OK\r>"),
            sequence = mapOf("0100" to listOf("NO DATA\r>", goodReply)),
        )
        EcuDiscovery.discover(elm, Consumer { seen += it }, Runnable { pauses++ })
        assertEquals(listOf("auto", "6"), seen)
        assertEquals(1, pauses)
    }

    @Test
    fun `an interrupted pause stops the search`() {
        // The pause is the caller's, so its failure is the caller's way out of a search
        // that can take half a minute per protocol.
        val (elm, link) = opened(sequence = mapOf("0100" to listOf("NO DATA\r>")))
        assertFailsWith<InterruptedException> {
            EcuDiscovery.discover(elm, null, Runnable { throw InterruptedException() })
        }
        assertEquals(listOf("0100"), link.sent)
    }
}
