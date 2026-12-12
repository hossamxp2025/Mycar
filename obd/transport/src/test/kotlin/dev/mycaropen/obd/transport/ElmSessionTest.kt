package dev.mycaropen.obd.transport

import dev.mycaropen.obd.protocol.Backoff
import dev.mycaropen.obd.protocol.DtcKind
import dev.mycaropen.obd.protocol.J1979
import dev.mycaropen.obd.protocol.Protocol
import dev.mycaropen.obd.protocol.UdsParam
import dev.mycaropen.sim.AdapterFaults
import dev.mycaropen.sim.DriveProfile
import dev.mycaropen.sim.EcuProfile
import dev.mycaropen.sim.Elm327Sim
import dev.mycaropen.sim.VehicleState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ElmSessionTest {

    private class Rig(
        ecu: EcuProfile = EcuProfile(),
        faults: AdapterFaults = AdapterFaults.NONE,
        vehicle: VehicleState = VehicleState(),
        deaf: Boolean = false,
    ) {
        val clock = VirtualClock()
        val sim = Elm327Sim(vehicle = vehicle, ecu = ecu, faults = faults)
        val transport = SimTransport(sim, clock, deaf = deaf).also { it.open() }
        val link = ElmLink(transport, clock = { clock.now })
        val backoff = Backoff(clock = { clock.now })
        val session = ElmSession(link, backoff)
    }

    // ── connecting ──────────────────────────────────────────────────────────

    @Test
    fun `a healthy car connects and reports what it supports`() {
        val r = Rig()
        assertTrue(r.session.connect(), r.session.failure ?: "")
        assertEquals(LinkState.READY, r.session.state)
        assertNull(r.session.failure)
        assertEquals(Protocol.ISO_15765_4_CAN_11_500, r.session.protocol)
        assertTrue(r.session.adapterId!!.contains("ELM327"))
    }

    @Test
    fun `discovery finds exactly the parameters the ECU announced`() {
        val r = Rig()
        r.session.connect()
        val expected = EcuProfile.DEFAULT_SUPPORTED.filter { it != 0x00 }.toSet()
        assertEquals(expected, r.session.announced)
        assertEquals(
            expected.filter { J1979[it] != null }.toSet(),
            r.session.supported.map { it.id }.toSet(),
        )
    }

    @Test
    fun `discovery stops where the car stops instead of walking every range`() {
        val r = Rig()
        r.session.connect()
        // The ECU's last range is 0x40..0x60, so 0x60 must never be asked for: each
        // unsupported range costs a full adapter timeout.
        assertFalse(r.transport.written.any { it.startsWith("0160") })
        assertFalse(r.transport.written.any { it.startsWith("0180") })
        assertTrue(r.transport.written.any { it.startsWith("0140") })
    }

    @Test
    fun `an ECU with a thin parameter set still connects`() {
        val r = Rig(ecu = EcuProfile.MINIMAL)
        assertTrue(r.session.connect(), r.session.failure ?: "")
        assertEquals(setOf(0x01, 0x05, 0x0C, 0x0D, 0x11), r.session.announced)
        assertFalse(r.transport.written.any { it.startsWith("0120") })
    }

    @Test
    fun `a car with the ignition off fails with a reason a user could act on`() {
        val r = Rig(faults = AdapterFaults.KEY_OFF)
        assertFalse(r.session.connect())
        assertEquals(LinkState.FAILED, r.session.state)
        assertTrue(r.session.failure!!.contains("ignition"), r.session.failure!!)
    }

    @Test
    fun `an adapter that never answers fails rather than hanging`() {
        val r = Rig(deaf = true)
        assertFalse(r.session.connect())
        assertEquals(LinkState.FAILED, r.session.state)
        assertTrue(r.session.failure!!.contains("adapter"), r.session.failure!!)
    }

    @Test
    fun `a failing protocol search eventually gives up with a bus error`() {
        val r = Rig(faults = AdapterFaults(searchFails = 99))
        assertFalse(r.session.connect())
        assertTrue(r.session.failure!!.contains("bus"), r.session.failure!!)
    }

    @Test
    fun `reading before connecting is a programming error, not a silent null`() {
        val r = Rig()
        assertFailsWith<IllegalStateException> { r.session.read(J1979.SPEED) }
        assertFailsWith<IllegalStateException> { r.session.readDtcs(DtcKind.STORED) }
        assertFailsWith<IllegalStateException> { r.session.readVin() }
    }

    // ── reading ─────────────────────────────────────────────────────────────

    @Test
    fun `parameters read back the values the car is holding`() {
        val v = VehicleState(DriveProfile.constant(65.0), seed = 4)
        val r = Rig(vehicle = v)
        r.session.connect()
        repeat(240) { v.advance(250) }   // a minute of driving

        assertEquals(65.0, r.session.read(J1979.SPEED))
        val rpm = r.session.read(J1979.RPM)
        assertNotNull(rpm)
        assertTrue(rpm > 1_000, "engine turning at $rpm while doing 65 km/h")
        val coolant = r.session.read(J1979.COOLANT_TEMP)
        assertNotNull(coolant)
        assertTrue(coolant > 45.0, "coolant only $coolant after a minute from cold")
    }

    @Test
    fun `a parameter the ECU never sends is rested after three tries`() {
        val r = Rig(faults = AdapterFaults.LYING_SUPPORT)
        r.session.connect()
        val before = r.transport.written.size
        repeat(10) { r.session.read(J1979.OIL_TEMP) }
        assertTrue("vehicle.oilTemp" in r.session.resting())
        assertEquals(3, r.transport.written.size - before, "it kept asking after being rested")
    }

    @Test
    fun `trouble codes come back from each list`() {
        val r = Rig(ecu = EcuProfile.WITH_FAULTS)
        r.session.connect()
        assertEquals(
            listOf("P0301", "P0420"),
            r.session.readDtcs(DtcKind.STORED).map { it.code },
        )
        assertEquals(listOf("P0171"), r.session.readDtcs(DtcKind.PENDING).map { it.code })
        assertEquals(emptyList(), r.session.readDtcs(DtcKind.PERMANENT))
    }

    @Test
    fun `the VIN is read and validated`() {
        val r = Rig()
        r.session.connect()
        assertEquals("1FAHP45S8L6133276", r.session.readVin())
    }

    @Test
    fun `an ECU without a VIN returns null rather than a fragment`() {
        val r = Rig(ecu = EcuProfile.MINIMAL)
        r.session.connect()
        assertNull(r.session.readVin())
    }

    // ── manufacturer parameters ─────────────────────────────────────────────

    private val fluidTemp = UdsParam(
        did = 0x1E1C,
        key = "vehicle.transTemp",
        nameEn = "Transmission fluid temperature",
        nameAr = "حرارة زيت الجير",
        unit = "°C",
        byteCount = 2,
        scale = 0.0625,
        offset = -40.0,
        min = -50.0,
        max = 200.0,
    )

    @Test
    fun `a manufacturer parameter reads when the ECU has it`() {
        val r = Rig(ecu = EcuProfile(extendedDids = mapOf(0x1E1C to 1600)))
        r.session.connect()
        assertEquals(60.0, r.session.read(fluidTemp)!!, 1e-9)
    }

    @Test
    fun `an identifier the ECU refuses is never asked for twice`() {
        // "Out of range" means this ECU will never have it. Retrying every lap would
        // spend a round trip on a certainty.
        val r = Rig()
        r.session.connect()
        val before = r.transport.written.size
        repeat(10) { assertNull(r.session.read(fluidTemp)) }
        assertEquals(1, r.transport.written.size - before)
        assertTrue("vehicle.transTemp" in r.session.resting())
    }

    @Test
    fun `closing a session forgets the vehicle`() {
        val r = Rig()
        r.session.connect()
        r.session.close()
        assertEquals(LinkState.IDLE, r.session.state)
        assertTrue(r.session.supported.isEmpty())
        assertTrue(r.session.announced.isEmpty())
    }
}
