package dev.mycaropen.obd.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProtocolTest {

    @Test
    fun `a bare digit names a protocol`() {
        assertEquals(Protocol.ISO_15765_4_CAN_11_500, Protocol.fromDpn("6"))
        assertEquals(Protocol.ISO_9141_2, Protocol.fromDpn("3"))
        assertEquals(Protocol.SAE_J1939_CAN, Protocol.fromDpn("A"))
    }

    @Test
    fun `the automatic prefix is accepted`() {
        assertEquals(Protocol.ISO_15765_4_CAN_11_500, Protocol.fromDpn("A6"))
        assertEquals(Protocol.ISO_15765_4_CAN_29_250, Protocol.fromDpn("A9\r"))
    }

    @Test
    fun `unreadable answers give nothing`() {
        assertNull(Protocol.fromDpn(""))
        assertNull(Protocol.fromDpn("Z"))
        assertNull(Protocol.fromDpn("   "))
    }

    @Test
    fun `CAN variants are recognised`() {
        assertTrue(Protocol.ISO_15765_4_CAN_11_500.isCan)
        assertFalse(Protocol.ISO_9141_2.isCan)
        assertTrue(Protocol.ISO_15765_4_CAN_29_500.isExtendedId)
        assertFalse(Protocol.ISO_15765_4_CAN_11_500.isExtendedId)
    }

    @Test
    fun `every protocol has a distinct code and a label`() {
        assertEquals(Protocol.entries.size, Protocol.entries.map { it.dpn }.toSet().size)
        assertTrue(Protocol.entries.all { it.label.isNotBlank() })
    }

    @Test
    fun `the handshake turns echo off before anything that reads a reply`() {
        val echoOff = AtCommands.handshake.indexOfFirst { it.command == "ATE0" }
        val firstRead = AtCommands.handshake.indexOfFirst { it.command == "ATI" }
        assertTrue(echoOff in 0 until firstRead)
    }

    @Test
    fun `the handshake selects a protocol before the first request`() {
        val sp = AtCommands.handshake.indexOfFirst { it.command == "ATSP0" }
        val request = AtCommands.handshake.indexOfFirst { it.command == "0100" }
        assertTrue(sp in 0 until request)
    }

    @Test
    fun `every step explains itself`() {
        assertTrue(AtCommands.handshake.all { it.why.isNotBlank() })
        assertTrue(AtCommands.handshake.isNotEmpty())
    }
}
