package dev.mycaropen.sim

import dev.mycaropen.obd.protocol.AtCommands
import dev.mycaropen.obd.protocol.Backoff
import dev.mycaropen.obd.protocol.ElmParser
import dev.mycaropen.obd.protocol.J1979
import dev.mycaropen.obd.protocol.Pid
import dev.mycaropen.obd.protocol.PollPlan
import dev.mycaropen.obd.protocol.ReplyStatus
import dev.mycaropen.obd.protocol.VehicleSnapshot
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The whole read path, end to end, with no car and no adapter.
 *
 * `PollPlan` decides what to ask for, the simulator answers, `ElmParser` and the J1979
 * decoders turn the text back into numbers, `Backoff` handles what never answers, and the
 * result lands in a `VehicleSnapshot`. This is the test that would have to be a drive
 * around the block otherwise.
 *
 * Time is simulated, so a ten-minute drive runs in milliseconds and runs identically
 * every time.
 */
class DashboardLoopTest {

    /**
     * Run a drive and return the final snapshot plus how the loop behaved.
     *
     * @param durationMs simulated milliseconds to run
     * @param tickMs how long each loop iteration takes, as if the bus were that slow
     */
    private fun drive(
        vehicle: VehicleState,
        faults: AdapterFaults = AdapterFaults.NONE,
        durationMs: Long = 600_000,
        tickMs: Long = 20,
    ): Result {
        val sim = Elm327Sim(vehicle = vehicle, faults = faults)
        for (step in AtCommands.handshake) sim.send(step.command)

        // Discover what the car supports rather than assuming it.
        val supported = mutableSetOf<Int>()
        for (base in listOf(0x00, 0x20, 0x40)) {
            val data = ElmParser.parse(sim.send("01%02X".format(base))).payload01(base)
            if (data != null) supported += J1979.supportedFrom(base, data)
        }
        val params = J1979.all.filter { it.id in supported }

        var now = 0L
        val backoff = Backoff(clock = { now })
        val plan = PollPlan(params, backoff) { now }
        var snapshot = VehicleSnapshot.EMPTY
        var requests = 0
        var staleAtAnyPoint = 0
        // Whether a parameter happens to be resting when the loop stops depends on where
        // in its 30-second cooldown the clock lands, so record every key that was ever
        // put to rest instead of sampling the state at one arbitrary moment.
        val everRested = mutableSetOf<String>()

        while (now < durationMs) {
            for (pid in plan.next()) {
                requests++
                val reply = ElmParser.parse(sim.send(pid.requestHex))
                val value = if (reply.status == ReplyStatus.DATA) {
                    reply.payload01(pid.id)?.let { pid.decode(it) }
                } else {
                    null
                }
                if (value != null) {
                    backoff.onSuccess(pid.key)
                    snapshot = snapshot.with(pid, value, now, plan.freshnessFor(pid))
                } else {
                    backoff.onFailure(pid.key)
                }
            }
            // Once the gauges have had a chance to fill, speed must never go stale.
            if (now > 10_000 && "vehicle.speed" in snapshot.stale(now)) staleAtAnyPoint++
            everRested += backoff.resting()

            now += tickMs
            vehicle.advance(tickMs)
        }
        return Result(snapshot, requests, staleAtAnyPoint, backoff.resting(), everRested, now)
    }

    private data class Result(
        val snapshot: VehicleSnapshot,
        val requests: Int,
        val staleTicks: Int,
        val resting: Set<String>,
        val everRested: Set<String>,
        val endedAt: Long,
    )

    @Test
    fun `a ten minute city drive keeps every gauge current`() {
        val v = VehicleState(DriveProfile.CITY, seed = 11)
        val r = drive(v)

        assertTrue(r.requests > 3_000, "only ${r.requests} requests in ten minutes")
        assertEquals(0, r.staleTicks, "the speed gauge went stale ${r.staleTicks} times")
        assertTrue(r.everRested.isEmpty(), "nothing should rest on a healthy car: ${r.everRested}")

        for (key in listOf("vehicle.speed", "vehicle.rpm", "vehicle.coolantTemp",
                           "vehicle.fuelLevel", "vehicle.voltage")) {
            assertNotNull(r.snapshot.fresh(key, r.endedAt), "$key was never read")
        }
    }

    @Test
    fun `the dashboard agrees with the car at the end of the drive`() {
        val v = VehicleState(DriveProfile.CITY, seed = 11)
        val r = drive(v)

        val speed = r.snapshot.fresh("vehicle.speed", r.endedAt)
        val rpm = r.snapshot.fresh("vehicle.rpm", r.endedAt)
        assertNotNull(speed)
        assertNotNull(rpm)
        // The reading is at most one fast round old, so allow for the speed change in it.
        assertTrue(abs(speed - v.speedKmh) < 5.0, "showed $speed, car at ${v.speedKmh}")
        assertTrue(abs(rpm - v.rpm) < 400.0, "showed $rpm, car at ${v.rpm}")
    }

    @Test
    fun `the coolant gauge reaches operating temperature over the drive`() {
        val v = VehicleState(DriveProfile.CITY, ambientC = 8.0, startCoolantC = 8.0, seed = 5)
        val r = drive(v)
        val coolant = r.snapshot.fresh("vehicle.coolantTemp", r.endedAt)
        assertNotNull(coolant)
        assertTrue(coolant > 80.0, "coolant only reached $coolant after ten minutes")
    }

    @Test
    fun `speed is asked for more often than anything else`() {
        val v = VehicleState(DriveProfile.CITY, seed = 11)
        val sim = Elm327Sim(vehicle = v)
        for (step in AtCommands.handshake) sim.send(step.command)

        var now = 0L
        val plan = PollPlan(J1979.all.filter { it.id in EcuProfile.DEFAULT_SUPPORTED },
            Backoff(clock = { now })) { now }
        val counts = HashMap<String, Int>()
        while (now < 60_000) {
            for (pid: Pid in plan.next()) counts[pid.key] = (counts[pid.key] ?: 0) + 1
            now += 20
            v.advance(20)
        }
        val speed = counts["vehicle.speed"] ?: 0
        val rpm = counts["vehicle.rpm"] ?: 0
        val coolant = counts["vehicle.coolantTemp"] ?: 0
        assertTrue(speed > rpm, "speed $speed should beat rpm $rpm")
        assertTrue(rpm > coolant, "rpm $rpm should beat coolant $coolant")
    }

    @Test
    fun `a parameter that never answers is rested and stops costing requests`() {
        val v = VehicleState(DriveProfile.CITY, seed = 11)
        val r = drive(v, faults = AdapterFaults.LYING_SUPPORT, durationMs = 180_000)

        assertTrue("vehicle.oilTemp" in r.everRested, "oil temperature was never rested")
        assertTrue("vehicle.fuelRate" in r.everRested, "fuel rate was never rested")
        assertEquals(
            setOf("vehicle.oilTemp", "vehicle.fuelRate"), r.everRested,
            "only the two silent parameters should ever rest",
        )
        // The gauges that do work are unaffected.
        assertNotNull(r.snapshot.fresh("vehicle.speed", r.endedAt))
        assertNotNull(r.snapshot.fresh("vehicle.coolantTemp", r.endedAt))
    }

    @Test
    fun `a flaky link still keeps the speed gauge alive`() {
        val v = VehicleState(DriveProfile.CITY, seed = 11)
        val r = drive(v, faults = AdapterFaults(dropEveryNth = 4), durationMs = 120_000)
        assertEquals(0, r.staleTicks, "speed went stale on a link losing one reply in four")
        assertNotNull(r.snapshot.fresh("vehicle.speed", r.endedAt))
    }

    @Test
    fun `a key-off car produces no readings and polls nothing`() {
        val v = VehicleState(DriveProfile.IDLE)
        val r = drive(v, faults = AdapterFaults.KEY_OFF, durationMs = 60_000)
        assertTrue(r.snapshot.readings.isEmpty(), "readings appeared from a car that is off")
        // Discovery is the first thing that fails, so the parameter list comes back empty
        // and the loop never asks for anything. Worth stating plainly: an app built on
        // this must report the failed connection itself. Waiting for gauges that were
        // never requested would leave the user staring at an empty dashboard with no
        // explanation.
        assertEquals(0, r.requests, "a car that cannot be reached should not be polled")
    }

    @Test
    fun `the whole drive is reproducible`() {
        fun run(): String {
            val v = VehicleState(DriveProfile.CITY, seed = 11)
            val r = drive(v, durationMs = 60_000)
            return "${r.requests}|${r.snapshot.readings.keys.sorted()}|${v.describe()}"
        }
        assertEquals(run(), run())
    }
}
