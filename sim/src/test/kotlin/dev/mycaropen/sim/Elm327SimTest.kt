package dev.mycaropen.sim

import dev.mycaropen.obd.protocol.AtCommands
import dev.mycaropen.obd.protocol.ElmParser
import dev.mycaropen.obd.protocol.Protocol
import dev.mycaropen.obd.protocol.ReplyStatus
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Elm327SimTest {

    /** Run the real handshake and return the adapter, ready for requests. */
    private fun connected(sim: Elm327Sim): Elm327Sim {
        for (step in AtCommands.handshake) sim.send(step.command)
        return sim
    }

    @Test
    fun `a reset reports the firmware and restores defaults`() {
        val sim = Elm327Sim()
        sim.send("ATE0")
        assertFalse(sim.echo)
        val reply = sim.send("ATZ")
        assertTrue(reply.contains("ELM327"))
        assertTrue(sim.echo, "a reset turns echo back on")
        assertTrue(sim.spaces)
        assertFalse(sim.headers)
    }

    @Test
    fun `echo puts the command back before the answer`() {
        val sim = Elm327Sim()
        val reply = sim.send("ATI")
        assertTrue(reply.startsWith("ATI"), "echo is on by default: $reply")
        sim.send("ATE0")
        assertFalse(sim.send("ATI").startsWith("ATI"))
    }

    @Test
    fun `every reply ends in the prompt`() {
        val sim = Elm327Sim()
        for (c in listOf("ATZ", "ATE0", "ATI", "0100", "010C", "9999")) {
            assertTrue(sim.send(c).endsWith(">"), "no prompt after $c")
        }
    }

    @Test
    fun `the handshake leaves the adapter ready`() {
        val sim = connected(Elm327Sim())
        assertFalse(sim.echo)
        assertTrue(sim.spaces)
        assertEquals(Protocol.ISO_15765_4_CAN_11_500, sim.selectedProtocol)
        assertEquals("A6", ElmParser.parse(sim.send("ATDPN")).raw.substringBefore('\r'))
    }

    @Test
    fun `the search notice appears once and only once`() {
        val sim = Elm327Sim()
        sim.send("ATE0")
        assertTrue(sim.send("0100").contains("SEARCHING"))
        assertFalse(sim.send("010C").contains("SEARCHING"))
    }

    @Test
    fun `the search notice does not corrupt the first reading`() {
        val sim = Elm327Sim()
        sim.send("ATE0")
        val reply = ElmParser.parse(sim.send("010D"))
        assertEquals(ReplyStatus.DATA, reply.status)
        assertContentEquals(intArrayOf(0x41, 0x0D, 0x00), reply.bytes)
    }

    @Test
    fun `an unsupported parameter gets NO DATA`() {
        val sim = connected(Elm327Sim())
        val reply = ElmParser.parse(sim.send("0152"))
        assertEquals(ReplyStatus.NO_DATA, reply.status)
    }

    @Test
    fun `an unknown adapter command is rejected`() {
        val sim = Elm327Sim()
        val reply = ElmParser.parse(sim.send("ATNONSENSE"))
        assertEquals(ReplyStatus.ADAPTER_ERROR, reply.status)
        assertTrue(sim.rejected.isNotEmpty())
    }

    @Test
    fun `malformed hex is rejected`() {
        val sim = connected(Elm327Sim())
        assertEquals(ReplyStatus.ADAPTER_ERROR, ElmParser.parse(sim.send("01Z")).status)
        assertEquals(ReplyStatus.ADAPTER_ERROR, ElmParser.parse(sim.send("010")).status)
    }

    @Test
    fun `spaces can be turned off and the parser still copes`() {
        val sim = connected(Elm327Sim())
        sim.send("ATS0")
        val reply = ElmParser.parse(sim.send("010D"))
        assertFalse(reply.raw.contains(' '), "spaces should be off: ${reply.raw}")
        assertEquals(ReplyStatus.DATA, reply.status)
        assertContentEquals(intArrayOf(0x41, 0x0D, 0x00), reply.bytes)
    }

    @Test
    fun `headers can be turned on and the parser strips them`() {
        val sim = connected(Elm327Sim())
        sim.send("ATH1")
        val raw = sim.send("010D")
        assertTrue(raw.contains("7E8"), "header missing: $raw")
        val reply = ElmParser.parse(raw)
        assertContentEquals(intArrayOf(0x41, 0x0D, 0x00), reply.bytes)
    }

    @Test
    fun `battery voltage is reported in the adapter's own format`() {
        val sim = Elm327Sim()
        sim.send("ATE0")
        assertTrue(Regex("""\d+\.\dV""").containsMatchIn(sim.send("ATRV")))
    }

    @Test
    fun `the command log records what was sent`() {
        val sim = connected(Elm327Sim())
        assertEquals(AtCommands.handshake.map { it.command }, sim.log)
    }

    @Test
    fun `an unknown extended identifier gets a negative response`() {
        val sim = connected(Elm327Sim())
        val reply = ElmParser.parse(sim.send("221E1C"))
        assertEquals(ReplyStatus.NEGATIVE, reply.status)
        assertEquals(0x31, reply.negativeCode)
    }

    @Test
    fun `a known extended identifier answers`() {
        val ecu = EcuProfile(extendedDids = mapOf(0x1E1C to 1600))
        val sim = connected(Elm327Sim(ecu = ecu))
        val reply = ElmParser.parse(sim.send("221E1C"))
        assertEquals(ReplyStatus.DATA, reply.status)
        assertContentEquals(intArrayOf(0x62, 0x1E, 0x1C, 0x06, 0x40), reply.bytes)
    }
}
