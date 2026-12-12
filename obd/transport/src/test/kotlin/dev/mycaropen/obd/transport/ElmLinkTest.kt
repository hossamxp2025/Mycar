package dev.mycaropen.obd.transport

import dev.mycaropen.obd.protocol.AtCommands
import dev.mycaropen.obd.protocol.J1979
import dev.mycaropen.obd.protocol.ReplyStatus
import dev.mycaropen.sim.AdapterFaults
import dev.mycaropen.sim.DriveProfile
import dev.mycaropen.sim.Elm327Sim
import dev.mycaropen.sim.VehicleState
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ElmLinkTest {

    private class Rig(
        fragmentSize: Int = Int.MAX_VALUE,
        latencyMs: Long = 0,
        fragmentGapMs: Long = 0,
        deaf: Boolean = false,
        faults: AdapterFaults = AdapterFaults.NONE,
        vehicle: VehicleState = VehicleState(),
    ) {
        val sim = Elm327Sim(vehicle = vehicle, faults = faults)
        val clock = VirtualClock()
        val transport = SimTransport(sim, clock, fragmentSize, latencyMs, fragmentGapMs, deaf)
        val link = ElmLink(transport, clock = { clock.now })

        init {
            transport.open()
            for (step in AtCommands.handshake) link.send(step.command)
        }
    }

    @Test
    fun `a command goes out with a carriage return`() {
        val r = Rig()
        r.link.send("010C")
        assertEquals("010C\r", r.transport.written.last())
    }

    @Test
    fun `a reply is parsed and decoded`() {
        val r = Rig()
        val reply = r.link.send("010D")
        assertEquals(ReplyStatus.DATA, reply.status)
        assertContentEquals(intArrayOf(0x41, 0x0D, 0x00), reply.bytes)
    }

    @Test
    fun `a reply split into BLE sized notifications still arrives whole`() {
        val r = Rig(fragmentSize = 20)
        val reply = r.link.send("0902")
        assertEquals(ReplyStatus.DATA, reply.status)
        val vin = reply.bytes.drop(3).map { it.toChar() }.joinToString("")
        assertEquals("1FAHP45S8L6133276", vin)
    }

    @Test
    fun `a reply delivered one byte at a time still arrives whole`() {
        val r = Rig(fragmentSize = 1, fragmentGapMs = 1)
        val reply = r.link.send("010C")
        assertEquals(ReplyStatus.DATA, reply.status)
        assertNotNull(J1979.RPM.decode(reply.payload01(0x0C)!!))
    }

    @Test
    fun `an adapter that never answers times out instead of hanging`() {
        val r = Rig(deaf = true)
        val before = r.clock.now
        val timeoutsBefore = r.link.timeouts
        val reply = r.link.send("010C", timeoutMs = 2_000)
        assertEquals(ReplyStatus.TIMEOUT, reply.status)
        assertEquals(timeoutsBefore + 1, r.link.timeouts)
        assertTrue(r.clock.now - before >= 2_000, "the timeout did not take the full budget")
    }

    @Test
    fun `a reply that arrives after the deadline is not attributed to the next command`() {
        // The failure this guards against is the dangerous one: not a missing number on
        // the dashboard, but a wrong one. A late answer to the speed request must never
        // be decoded as the answer to the next request.
        val r = Rig(latencyMs = 3_000)
        val late = r.link.send("010D", timeoutMs = 500)
        assertEquals(ReplyStatus.TIMEOUT, late.status)

        r.clock.advance(5_000)
        val next = r.link.send("0105", timeoutMs = 4_000)
        // The coolant reply must echo 41 05, never the stale 41 0D.
        assertEquals(ReplyStatus.DATA, next.status)
        assertEquals(0x05, next.bytes[1])
        assertNotNull(next.payload01(0x05))
    }

    @Test
    fun `draining reports how many stray bytes were thrown away`() {
        val r = Rig()
        r.transport.write("010C\r".toByteArray())  // behind the link's back
        assertTrue(r.link.drain() > 0, "the stray reply should have been discarded")
        assertEquals(0, r.link.drain())
    }

    @Test
    fun `a blocked command never reaches the wire`() {
        val r = Rig()
        val before = r.transport.written.size
        val e = assertFailsWith<CommandRefused> { r.link.send("04") }
        assertTrue(e.explain.contains("04"))
        assertEquals(before, r.transport.written.size, "a refused command was still written")
    }

    @Test
    fun `policy can be turned off only by building a different link`() {
        val sim = Elm327Sim()
        val clock = VirtualClock()
        val transport = SimTransport(sim, clock).also { it.open() }
        val unchecked = ElmLink(transport, enforcePolicy = false, clock = { clock.now })
        for (step in AtCommands.handshake) unchecked.send(step.command)
        // The simulator honours it; a real car would have cleared its codes.
        assertEquals(ReplyStatus.DATA, unchecked.send("04").status)
    }

    @Test
    fun `latency is measured`() {
        val r = Rig(latencyMs = 40)
        r.link.send("010C")
        assertTrue(r.link.lastLatencyMs >= 40, "measured ${r.link.lastLatencyMs}")
        assertTrue(r.link.averageLatencyMs > 0)
    }

    @Test
    fun `counters add up`() {
        val r = Rig()
        val sentBefore = r.link.commandsSent
        val gotBefore = r.link.repliesReceived
        repeat(5) { r.link.send("010C") }
        assertEquals(sentBefore + 5, r.link.commandsSent)
        assertEquals(gotBefore + 5, r.link.repliesReceived)
        assertEquals(0, r.link.timeouts)
    }

    @Test
    fun `end of stream is reported as a dead link, not a slow one`() {
        val r = Rig()
        r.transport.endOfStream = true
        val reply = r.link.send("010C")
        assertEquals(ReplyStatus.TIMEOUT, reply.status)
        assertTrue(r.link.endOfStream)
        assertTrue(!r.link.isOpen, "a link at end of stream is not open")
    }

    @Test
    fun `a closed transport refuses to be used`() {
        val r = Rig()
        r.link.close()
        assertFailsWith<TransportException> { r.link.send("010C") }
    }

    @Test
    fun `a bus error from the car is not confused with a dead link`() {
        val r = Rig(faults = AdapterFaults.KEY_OFF)
        val reply = r.link.send("010C")
        assertEquals(ReplyStatus.BUS_ERROR, reply.status)
        assertEquals(0, r.link.timeouts)
        assertTrue(r.link.isOpen, "the adapter answered, so the link is fine")
    }

    @Test
    fun `values track the car across a drive`() {
        val v = VehicleState(DriveProfile.constant(90.0), seed = 2)
        val r = Rig(vehicle = v)
        repeat(60) {
            v.advance(500)
            val reply = r.link.send("010D")
            val speed = J1979.SPEED.decode(reply.payload01(0x0D)!!)
            assertNotNull(speed)
            assertTrue(speed <= 91.0, "read $speed while the car was at ${v.speedKmh}")
        }
        val last = J1979.SPEED.decode(r.link.send("010D").payload01(0x0D)!!)
        assertEquals(90.0, last)
    }
}
