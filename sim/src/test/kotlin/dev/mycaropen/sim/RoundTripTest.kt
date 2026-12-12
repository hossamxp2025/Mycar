package dev.mycaropen.sim

import dev.mycaropen.obd.protocol.AtCommands
import dev.mycaropen.obd.protocol.Dtcs
import dev.mycaropen.obd.protocol.DtcKind
import dev.mycaropen.obd.protocol.ElmParser
import dev.mycaropen.obd.protocol.J1979
import dev.mycaropen.obd.protocol.ReplyStatus
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The simulator encodes, the protocol module decodes, and the two must meet in the middle.
 *
 * Encoder and decoder were written from the same published scaling rules but not from each
 * other, so agreement between them is evidence that both read the standard the same way.
 * It is not proof: a shared misreading would pass. That is why the tests below also pin a
 * few replies to literal bytes, which only agree with the standard if the standard was read
 * correctly once.
 */
class RoundTripTest {

    private fun connected(
        vehicle: VehicleState = VehicleState(),
        ecu: EcuProfile = EcuProfile(),
    ): Elm327Sim {
        val sim = Elm327Sim(vehicle = vehicle, ecu = ecu)
        for (step in AtCommands.handshake) sim.send(step.command)
        return sim
    }

    private fun read(sim: Elm327Sim, pid: Int): Double? {
        val p = J1979[pid] ?: return null
        val reply = ElmParser.parse(sim.send(p.requestHex))
        if (reply.status != ReplyStatus.DATA) return null
        return reply.payload01(pid)?.let { p.decode(it) }
    }

    @Test
    fun `every modelled parameter survives the round trip`() {
        val v = VehicleState(DriveProfile.constant(72.0), seed = 7)
        repeat(200) { v.advance(250) }   // 50 s of driving, warmed up and at speed
        val sim = connected(v)

        val expected: Map<Int, Pair<Double, Double>> = mapOf(
            // pid to (model value, tolerance from the standard's own quantisation)
            0x04 to (v.engineLoadPct to 0.4),
            0x05 to (v.coolantC to 0.5),
            0x06 to (v.shortTrimPct to 0.5),
            0x07 to (v.longTrimPct to 0.5),
            0x0B to (v.intakePressureKpa to 0.5),
            0x0C to (v.rpm to 0.25),
            0x0D to (v.speedKmh to 0.5),
            0x0E to (v.timingAdvanceDeg to 0.25),
            0x0F to (v.intakeC to 0.5),
            0x10 to (v.mafGs to 0.01),
            0x11 to (v.throttlePct to 0.4),
            0x1F to (v.runTimeS.toDouble() to 0.5),
            0x2F to (v.fuelLevelPct to 0.4),
            0x33 to (v.barometricKpa to 0.5),
            0x42 to (v.voltage to 0.001),
            0x46 to (v.ambientC to 0.5),
            0x5C to (v.oilTempC to 0.5),
            0x5E to (v.fuelRateLph to 0.05),
        )

        for ((pid, pair) in expected) {
            val (model, tol) = pair
            val got = read(sim, pid)
            assertNotNull(got, "PID 0x%02X returned nothing (%s)".format(pid, v.describe()))
            assertTrue(
                abs(got - model) <= tol,
                "PID 0x%02X: model %.4f, decoded %.4f, tolerance %.4f".format(pid, model, got, tol),
            )
        }
    }

    @Test
    fun `the fuel pressure scale survives its factor of three`() {
        val sim = connected()
        val got = read(sim, 0x0A)
        assertNotNull(got)
        // The model holds 315 kPa; the standard only transmits multiples of 3.
        assertTrue(abs(got - 315.0) <= 3.0, "decoded $got")
    }

    @Test
    fun `the oxygen sensor round trips and is never the not-available value`() {
        val v = VehicleState(DriveProfile.IDLE, seed = 3)
        val sim = connected(v)
        repeat(40) {
            v.advance(100)
            val reply = ElmParser.parse(sim.send("0114"))
            val data = reply.payload01(0x14)
            assertNotNull(data)
            assertTrue(data[0] != 0xFF, "the simulator must not emit the not-available code")
            val got = J1979.O2_B1S1.decode(data)
            assertNotNull(got, "a real reading must decode")
            assertTrue(abs(got - v.o2Volts) <= 0.01, "model ${v.o2Volts}, decoded $got")
        }
    }

    @Test
    fun `a known reply is pinned to its literal bytes`() {
        // Standing still, engine idling: speed must be exactly zero on the wire.
        val sim = connected()
        assertContentEquals(intArrayOf(0x41, 0x0D, 0x00), ElmParser.parse(sim.send("010D")).bytes)
        // 101 kPa barometric is 0x65 with no scaling at all.
        assertContentEquals(intArrayOf(0x41, 0x33, 0x65), ElmParser.parse(sim.send("0133")).bytes)
    }

    @Test
    fun `the supported mask the ECU sends is the set the ECU has`() {
        val sim = connected()
        val reply = ElmParser.parse(sim.send("0100"))
        val data = reply.payload01(0x00)
        assertNotNull(data)
        val announced = J1979.supportedFrom(0x00, data)
        val actual = EcuProfile.DEFAULT_SUPPORTED.filter { it in 0x01..0x20 }.toSet()
        assertEquals(actual, announced)
    }

    @Test
    fun `walking the support ranges finds every parameter the ECU claims`() {
        val sim = connected()
        val found = mutableSetOf<Int>()
        for (base in listOf(0x00, 0x20, 0x40)) {
            val data = ElmParser.parse(sim.send("01%02X".format(base))).payload01(base)
            assertNotNull(data, "range 0x%02X not answered".format(base))
            found += J1979.supportedFrom(base, data)
        }
        val expected = EcuProfile.DEFAULT_SUPPORTED.filter { it in 0x01..0x60 }.toSet()
        assertEquals(expected, found)
    }

    @Test
    fun `everything the ECU claims to support actually answers`() {
        val sim = connected()
        for (pid in EcuProfile.DEFAULT_SUPPORTED) {
            val reply = ElmParser.parse(sim.send("01%02X".format(pid)))
            assertEquals(
                ReplyStatus.DATA, reply.status,
                "PID 0x%02X is advertised but did not answer".format(pid),
            )
        }
    }

    @Test
    fun `stored and pending codes round trip`() {
        val sim = connected(ecu = EcuProfile.WITH_FAULTS)

        val stored = ElmParser.parse(sim.send("03")).payloadMode(0x03)
        assertNotNull(stored)
        assertEquals(
            listOf("P0301", "P0420"),
            Dtcs.decode(stored, DtcKind.STORED).map { it.code },
        )

        val pending = ElmParser.parse(sim.send("07")).payloadMode(0x07)
        assertNotNull(pending)
        assertEquals(listOf("P0171"), Dtcs.decode(pending, DtcKind.PENDING).map { it.code })
    }

    @Test
    fun `a healthy car reports no codes and no lamp`() {
        val sim = connected()
        val stored = ElmParser.parse(sim.send("03")).payloadMode(0x03)
        assertNotNull(stored)
        assertTrue(Dtcs.decode(stored, DtcKind.STORED).isEmpty())

        val status = ElmParser.parse(sim.send("0101")).payload01(0x01)
        assertNotNull(status)
        assertEquals(0, status[0] and 0x80, "the lamp bit must be clear")
        assertEquals(0, status[0] and 0x7F, "the code count must be zero")
    }

    @Test
    fun `the lamp bit and the code count agree with the stored codes`() {
        val sim = connected(ecu = EcuProfile.WITH_FAULTS)
        val status = ElmParser.parse(sim.send("0101")).payload01(0x01)
        assertNotNull(status)
        assertEquals(0x80, status[0] and 0x80)
        assertEquals(2, status[0] and 0x7F)
    }

    @Test
    fun `the VIN survives multi-frame reassembly with headers off`() {
        val sim = connected()
        val reply = ElmParser.parse(sim.send("0902"))
        assertEquals(ReplyStatus.DATA, reply.status)
        val vin = reply.bytes.drop(3).map { it.toChar() }.joinToString("")
        assertEquals("1FAHP45S8L6133276", vin)
    }

    @Test
    fun `the VIN survives multi-frame reassembly with headers on`() {
        val sim = connected()
        sim.send("ATH1")
        val reply = ElmParser.parse(sim.send("0902"))
        assertEquals(ReplyStatus.DATA, reply.status)
        val vin = reply.bytes.drop(3).map { it.toChar() }.joinToString("")
        assertEquals("1FAHP45S8L6133276", vin)
    }

    @Test
    fun `an ECU with no VIN says NO DATA rather than inventing one`() {
        val sim = connected(ecu = EcuProfile.MINIMAL)
        assertEquals(ReplyStatus.NO_DATA, ElmParser.parse(sim.send("0902")).status)
    }
}
