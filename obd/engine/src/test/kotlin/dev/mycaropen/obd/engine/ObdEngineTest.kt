package dev.mycaropen.obd.engine

import dev.mycaropen.obd.protocol.Backoff
import dev.mycaropen.obd.protocol.J1979
import dev.mycaropen.obd.protocol.Protocol
import dev.mycaropen.obd.protocol.UdsParam
import dev.mycaropen.obd.protocol.VehicleSnapshot
import dev.mycaropen.obd.transport.ElmLink
import dev.mycaropen.obd.transport.ElmSession
import dev.mycaropen.obd.transport.SimTransport
import dev.mycaropen.obd.transport.VirtualClock
import dev.mycaropen.sim.AdapterFaults
import dev.mycaropen.sim.DriveProfile
import dev.mycaropen.sim.EcuProfile
import dev.mycaropen.sim.Elm327Sim
import dev.mycaropen.sim.VehicleState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The engine, driven over a simulated link with a simulated clock.
 *
 * A ten-minute drive, a dropped Bluetooth connection and six failed reconnects all run in
 * milliseconds here, and run the same way every time. None of it needs a car.
 */
class ObdEngineTest {

    private class Recorder : EngineListener {
        val snapshots = mutableListOf<VehicleSnapshot>()
        val states = mutableListOf<Pair<EngineState, String?>>()
        override fun onSnapshot(snapshot: VehicleSnapshot) { snapshots += snapshot }
        override fun onState(state: EngineState, detail: String?) { states += state to detail }
    }

    private class Rig(
        val ecu: EcuProfile = EcuProfile(),
        var faults: AdapterFaults = AdapterFaults.NONE,
        val vehicle: VehicleState = VehicleState(DriveProfile.CITY, seed = 9),
        reconnect: ReconnectPolicy = ReconnectPolicy(),
        extended: List<UdsParam> = emptyList(),
    ) {
        val clock = VirtualClock()
        var sim = Elm327Sim(vehicle = vehicle, ecu = ecu, faults = faults)
        var transport: SimTransport? = null
        var opens = 0
        val recorder = Recorder()

        val engine = ObdEngine(
            openSession = {
                opens++
                sim = Elm327Sim(vehicle = vehicle, ecu = ecu, faults = faults)
                val t = SimTransport(sim, clock).also { it.open() }
                transport = t
                ElmSession(
                    ElmLink(t, clock = { clock.now }),
                    Backoff(clock = { clock.now }),
                )
            },
            reconnect = reconnect,
            extended = extended,
            clock = { clock.now },
        ).also { it.addListener(recorder) }

        private var vehicleAt = 0L

        /** Drive the engine until the simulated clock passes [untilMs]. */
        fun pump(untilMs: Long) {
            while (clock.now < untilMs) {
                val wait = engine.tick()
                if (engine.state == EngineState.FAILED || engine.state == EngineState.STOPPED) break
                clock.advance(maxOf(wait, 1))
                vehicle.advance(clock.now - vehicleAt)
                vehicleAt = clock.now
            }
        }
    }

    // ── connecting ──────────────────────────────────────────────────────────

    @Test
    fun `connecting publishes a first snapshot with what was learned`() {
        val r = Rig()
        r.pump(100)
        assertEquals(EngineState.RUNNING, r.engine.state)
        assertNull(r.engine.detail)
        assertEquals(Protocol.ISO_15765_4_CAN_11_500, r.engine.snapshot.protocol)
        assertEquals("1FAHP45S8L6133276", r.engine.snapshot.vin)
        assertNotNull(r.engine.snapshot.connectedSince)
        assertTrue(r.recorder.snapshots.isNotEmpty())
    }

    @Test
    fun `the engine discovers the parameters rather than assuming them`() {
        val r = Rig()
        r.pump(100)
        assertEquals(
            EcuProfile.DEFAULT_SUPPORTED.filter { J1979[it] != null }.toSet(),
            r.engine.supported.map { it.id }.toSet(),
        )
    }

    @Test
    fun `a thin ECU still runs, with fewer gauges`() {
        val r = Rig(ecu = EcuProfile.MINIMAL)
        r.pump(5_000)
        assertEquals(EngineState.RUNNING, r.engine.state)
        assertEquals(setOf(0x05, 0x0C, 0x0D, 0x11), r.engine.supported.map { it.id }.toSet())
        assertNull(r.engine.snapshot.vin, "this ECU reports no VIN")
    }

    @Test
    fun `state changes are reported in order`() {
        val r = Rig()
        r.pump(100)
        val seen = r.recorder.states.map { it.first }
        assertEquals(listOf(EngineState.CONNECTING, EngineState.RUNNING), seen)
    }

    // ── driving ─────────────────────────────────────────────────────────────

    @Test
    fun `a ten minute drive keeps every gauge current`() {
        val r = Rig()
        r.pump(600_000)
        val now = r.clock.now
        for (key in listOf("vehicle.speed", "vehicle.rpm", "vehicle.coolantTemp",
                           "vehicle.fuelLevel", "vehicle.voltage")) {
            assertNotNull(r.engine.snapshot.fresh(key, now), "$key was stale or missing")
        }
        assertEquals(EngineState.RUNNING, r.engine.state)
        assertEquals(1, r.opens, "the link should not have been reopened")
    }

    @Test
    fun `the dashboard agrees with the car`() {
        val r = Rig()
        r.pump(300_000)
        val speed = r.engine.snapshot.fresh("vehicle.speed", r.clock.now)
        assertNotNull(speed)
        assertTrue(
            kotlin.math.abs(speed - r.vehicle.speedKmh) < 8.0,
            "showed $speed, car at ${r.vehicle.speedKmh}",
        )
    }

    @Test
    fun `snapshots are published as things change`() {
        val r = Rig()
        r.pump(60_000)
        assertTrue(r.recorder.snapshots.size > 50, "only ${r.recorder.snapshots.size} snapshots in a minute")
        // Each one is a separate immutable value, safe to hand to a UI thread.
        val first = r.recorder.snapshots.first()
        val last = r.recorder.snapshots.last()
        assertTrue(first !== last)
        assertTrue(first.readings.size <= last.readings.size)
    }

    @Test
    fun `statistics add up`() {
        val r = Rig()
        r.pump(60_000)
        val s = r.engine.stats
        assertEquals(1, s.connects)
        assertEquals(0, s.drops)
        assertTrue(s.requests > 0)
        assertEquals(s.requests, s.values + s.failures)
        assertTrue(s.successRate > 0.9, "success rate was only ${s.successRate}")
    }

    // ── losing and regaining the link ───────────────────────────────────────

    @Test
    fun `a dropped link is noticed and reconnected without help`() {
        val r = Rig()
        r.pump(10_000)
        assertEquals(EngineState.RUNNING, r.engine.state)

        r.transport!!.endOfStream = true          // the Bluetooth link goes away
        r.pump(60_000)

        assertEquals(EngineState.RUNNING, r.engine.state, "never came back: ${r.engine.detail}")
        assertEquals(2, r.opens, "a fresh link should have been opened")
        assertEquals(1, r.engine.stats.drops)
        assertTrue(r.recorder.states.any { it.first == EngineState.RECONNECTING })
    }

    @Test
    fun `readings do not survive a reconnect`() {
        // The next connection may be a different car. Carrying numbers across would show
        // one vehicle's readings under another's name.
        val r = Rig()
        r.pump(20_000)
        val firstConnect = r.engine.snapshot.connectedSince
        assertTrue(r.engine.snapshot.readings.isNotEmpty())

        r.transport!!.endOfStream = true
        r.pump(30_000)

        assertTrue(r.engine.snapshot.connectedSince != firstConnect, "the session was not reset")
    }

    @Test
    fun `a car that will not answer is retried with a growing delay`() {
        val r = Rig(faults = AdapterFaults.KEY_OFF)
        val waits = mutableListOf<Long>()
        repeat(6) {
            val w = r.engine.tick()
            if (w > 0) waits += w
            r.clock.advance(maxOf(w, 1))
        }
        assertEquals(EngineState.RECONNECTING, r.engine.state)
        assertTrue(r.engine.detail!!.contains("ignition"), r.engine.detail!!)
        assertTrue(waits.size >= 3, "expected several waits, got $waits")
        assertTrue(waits[1] > waits[0], "the delay did not grow: $waits")
        assertTrue(waits.last() <= ReconnectPolicy().maxDelayMs)
    }

    @Test
    fun `a limited policy eventually gives up and says why`() {
        val r = Rig(faults = AdapterFaults.KEY_OFF, reconnect = ReconnectPolicy(maxAttempts = 3))
        r.pump(120_000)
        assertEquals(EngineState.FAILED, r.engine.state)
        assertNotNull(r.engine.detail)
        assertEquals(3, r.opens)
    }

    @Test
    fun `a car that comes back to life is picked up`() {
        val r = Rig(faults = AdapterFaults.KEY_OFF)
        r.pump(10_000)
        assertEquals(EngineState.RECONNECTING, r.engine.state)

        r.faults = AdapterFaults.NONE            // the driver turns the key
        r.pump(90_000)

        assertEquals(EngineState.RUNNING, r.engine.state, r.engine.detail ?: "")
        assertNotNull(r.engine.snapshot.fresh("vehicle.speed", r.clock.now))
    }

    @Test
    fun `a flaky link keeps the dashboard alive`() {
        val r = Rig(faults = AdapterFaults(dropEveryNth = 4))
        r.pump(120_000)
        assertEquals(EngineState.RUNNING, r.engine.state)
        assertNotNull(r.engine.snapshot.fresh("vehicle.speed", r.clock.now))
        assertTrue(r.engine.stats.failures > 0, "the dropped replies were not counted")
        assertEquals(1, r.opens, "a lossy link is not a dead link; it must not be reopened")
    }

    // ── trouble codes ───────────────────────────────────────────────────────

    @Test
    fun `trouble codes and the lamp appear in the snapshot`() {
        val r = Rig(ecu = EcuProfile.WITH_FAULTS)
        r.pump(5_000)
        assertEquals(
            listOf("P0301", "P0420", "P0171"),
            r.engine.snapshot.dtcs.map { it.code },
        )
        assertTrue(r.engine.snapshot.milOn)
    }

    @Test
    fun `a healthy car shows no codes and no lamp`() {
        val r = Rig()
        r.pump(5_000)
        assertTrue(r.engine.snapshot.dtcs.isEmpty())
        assertTrue(!r.engine.snapshot.milOn)
    }

    @Test
    fun `codes are not re-read on every round`() {
        // Three extra requests per round would come straight out of the budget the live
        // gauges run on.
        val r = Rig(ecu = EcuProfile.WITH_FAULTS)
        r.pump(60_000)
        val checks = r.sim.log.count { it == "03" }
        assertTrue(checks in 1..4, "read the stored codes $checks times in a minute")
    }

    @Test
    fun `codes can be refreshed on demand`() {
        val r = Rig(ecu = EcuProfile.WITH_FAULTS)
        r.pump(5_000)
        val before = r.sim.log.count { it == "03" }
        val codes = r.engine.refreshDtcsNow()
        assertEquals(before + 1, r.sim.log.count { it == "03" })
        assertEquals(3, codes.size)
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
    fun `a manufacturer parameter the ECU has is polled and published`() {
        val r = Rig(
            ecu = EcuProfile(extendedDids = mapOf(0x1E1C to 1600)),
            extended = listOf(fluidTemp),
        )
        r.pump(30_000)
        val v = r.engine.snapshot.fresh("vehicle.transTemp", r.clock.now)
        assertNotNull(v, "the manufacturer parameter never arrived")
        assertEquals(60.0, v, 1e-9)
    }

    @Test
    fun `an identifier the ECU refuses is asked once and then left alone`() {
        val r = Rig(extended = listOf(fluidTemp))   // no extendedDids on this ECU
        r.pump(120_000)
        assertEquals(1, r.sim.log.count { it == "221E1C" }, "it kept asking for a certainty")
        assertNull(r.engine.snapshot["vehicle.transTemp"])
        assertEquals(EngineState.RUNNING, r.engine.state, "one bad DID must not stop the engine")
    }

    // ── lifecycle ───────────────────────────────────────────────────────────

    @Test
    fun `stopping releases the link and reports the state`() {
        val r = Rig()
        r.pump(10_000)
        r.engine.stop()
        assertEquals(EngineState.STOPPED, r.engine.state)
        assertTrue(r.recorder.states.last().first == EngineState.STOPPED)
        assertTrue(!r.transport!!.isOpen, "the transport was left open")
    }

    @Test
    fun `a stopped engine does no further work`() {
        val r = Rig()
        r.pump(10_000)
        r.engine.stop()
        val requests = r.engine.stats.requests
        repeat(20) { r.engine.tick() }
        assertEquals(requests, r.engine.stats.requests)
    }

    @Test
    fun `run loops until it is stopped`() {
        val r = Rig()
        var slept = 0
        r.engine.run { ms ->
            r.clock.advance(maxOf(ms, 1))
            r.vehicle.advance(maxOf(ms, 1))
            if (++slept >= 200) r.engine.stop()
        }
        assertEquals(EngineState.STOPPED, r.engine.state)
        assertTrue(r.engine.stats.requests > 0)
    }

    @Test
    fun `a listener can be removed`() {
        val r = Rig()
        r.pump(5_000)
        val count = r.recorder.snapshots.size
        r.engine.removeListener(r.recorder)
        r.pump(20_000)
        assertEquals(count, r.recorder.snapshots.size)
    }
}
