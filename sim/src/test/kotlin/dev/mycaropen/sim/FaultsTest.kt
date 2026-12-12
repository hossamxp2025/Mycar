package dev.mycaropen.sim

import dev.mycaropen.obd.protocol.AtCommands
import dev.mycaropen.obd.protocol.Backoff
import dev.mycaropen.obd.protocol.ElmParser
import dev.mycaropen.obd.protocol.ReplyStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FaultsTest {

    private fun connected(faults: AdapterFaults): Elm327Sim {
        val sim = Elm327Sim(faults = faults)
        for (step in AtCommands.handshake) sim.send(step.command)
        return sim
    }

    @Test
    fun `a car with the key off cannot be reached`() {
        val sim = connected(AdapterFaults.KEY_OFF)
        val reply = ElmParser.parse(sim.send("010C"))
        assertEquals(ReplyStatus.BUS_ERROR, reply.status)
    }

    @Test
    fun `a failing protocol search reports a bus error, then recovers`() {
        val sim = Elm327Sim(faults = AdapterFaults(searchFails = 2))
        sim.send("ATE0")
        assertEquals(ReplyStatus.BUS_ERROR, ElmParser.parse(sim.send("0100")).status)
        assertEquals(ReplyStatus.BUS_ERROR, ElmParser.parse(sim.send("0100")).status)
        assertEquals(ReplyStatus.DATA, ElmParser.parse(sim.send("0100")).status)
    }

    @Test
    fun `a parameter the ECU never answers looks like NO DATA, not like a crash`() {
        val sim = connected(AdapterFaults.LYING_SUPPORT)
        assertEquals(ReplyStatus.NO_DATA, ElmParser.parse(sim.send("015C")).status)
        assertEquals(ReplyStatus.NO_DATA, ElmParser.parse(sim.send("015E")).status)
        assertEquals(ReplyStatus.DATA, ElmParser.parse(sim.send("010C")).status)
    }

    @Test
    fun `backoff rests a parameter the ECU advertises but never sends`() {
        val sim = connected(AdapterFaults.LYING_SUPPORT)
        var now = 0L
        val backoff = Backoff(clock = { now })

        repeat(6) {
            now += 1_000
            if (backoff.isReady("vehicle.oilTemp")) {
                val reply = ElmParser.parse(sim.send("015C"))
                if (reply.status == ReplyStatus.DATA) {
                    backoff.onSuccess("vehicle.oilTemp")
                } else {
                    backoff.onFailure("vehicle.oilTemp")
                }
            }
        }

        assertFalse(backoff.isReady("vehicle.oilTemp"), "three NO DATAs should have rested it")
        assertTrue("vehicle.oilTemp" in backoff.resting())
        // Exactly three requests went out before it was rested, and none after.
        assertEquals(3, sim.log.count { it == "015C" })
    }

    @Test
    fun `a flaky link drops replies on a predictable cadence`() {
        val sim = connected(AdapterFaults(dropEveryNth = 3))
        val statuses = (1..9).map { ElmParser.parse(sim.send("010C")).status }
        assertEquals(3, statuses.count { it == ReplyStatus.NO_DATA })
        assertEquals(6, statuses.count { it == ReplyStatus.DATA })
    }

    @Test
    fun `a garbled reply never decodes into a wrong reading`() {
        val sim = connected(AdapterFaults(garbleEveryNth = 2))
        var wrong = 0
        repeat(10) {
            val reply = ElmParser.parse(sim.send("010C"))
            val value = reply.payload01(0x0C)?.let { dev.mycaropen.obd.protocol.J1979.RPM.decode(it) }
            // A truncated frame must decode to nothing. Anything else means the parser
            // filled in a gap it had no business filling.
            if (value != null && value !in 700.0..820.0) wrong++
        }
        assertEquals(0, wrong, "a truncated frame produced a reading")
    }

    @Test
    fun `nonsense fault settings are rejected`() {
        assertFailsWith<IllegalArgumentException> { AdapterFaults(dropEveryNth = -1) }
        assertFailsWith<IllegalArgumentException> { AdapterFaults(garbleEveryNth = -1) }
        assertFailsWith<IllegalArgumentException> { AdapterFaults(searchFails = -1) }
    }

    @Test
    fun `faults are reproducible`() {
        fun run(): List<ReplyStatus> {
            val sim = connected(AdapterFaults(dropEveryNth = 4))
            return (1..12).map { ElmParser.parse(sim.send("010C")).status }
        }
        assertEquals(run(), run())
    }
}
