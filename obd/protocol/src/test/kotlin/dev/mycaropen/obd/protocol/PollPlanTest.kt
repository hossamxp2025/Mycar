package dev.mycaropen.obd.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PollPlanTest {

    private class FakeClock(var now: Long = 0) {
        operator fun invoke(): Long = now
        fun advance(ms: Long) { now += ms }
    }

    private val params = listOf(
        J1979.SPEED,                   // FAST
        J1979.RPM, J1979.THROTTLE,     // LIVE
        J1979.COOLANT_TEMP, J1979.FUEL_LEVEL, J1979.AMBIENT_TEMP, // SLOW
    )

    @Test
    fun `the first call asks for every tier`() {
        val c = FakeClock(10_000)
        val plan = PollPlan(params, Backoff { c() }) { c() }
        val first = plan.next()
        assertTrue(J1979.SPEED in first)
        assertTrue(J1979.RPM in first)
        assertEquals(1, first.count { it.tier == PollTier.SLOW })
    }

    @Test
    fun `speed comes round more often than the live tier`() {
        val c = FakeClock(10_000)
        val plan = PollPlan(params, Backoff { c() }) { c() }
        plan.next()
        var speedRounds = 0
        var liveRounds = 0
        repeat(100) {
            c.advance(50)
            val batch = plan.next()
            if (J1979.SPEED in batch) speedRounds++
            if (J1979.RPM in batch) liveRounds++
        }
        assertTrue(speedRounds > liveRounds, "speed $speedRounds should beat live $liveRounds")
    }

    @Test
    fun `nothing is due immediately after a round`() {
        val c = FakeClock(10_000)
        val plan = PollPlan(params, Backoff { c() }) { c() }
        plan.next()
        c.advance(10)
        assertTrue(plan.next().isEmpty())
    }

    @Test
    fun `the slow tier rotates one parameter at a time`() {
        val c = FakeClock(10_000)
        val plan = PollPlan(params, Backoff { c() }) { c() }
        val seen = mutableListOf<Pid>()
        repeat(4) {
            plan.next().filter { it.tier == PollTier.SLOW }.forEach { seen += it }
            c.advance(PollPlan.SLOW_MS)
        }
        assertEquals(4, seen.size)
        assertEquals(3, seen.take(3).toSet().size, "the first lap should not repeat")
        assertEquals(seen[0], seen[3], "the fourth should start the next lap")
    }

    @Test
    fun `a resting parameter is skipped`() {
        val c = FakeClock(10_000)
        val b = Backoff(clock = { c() })
        val plan = PollPlan(params, b) { c() }
        repeat(3) { b.onFailure(J1979.SPEED.key) }
        val batch = plan.next()
        assertFalse(J1979.SPEED in batch)
        assertTrue(J1979.RPM in batch)
    }

    @Test
    fun `a slow tier where everything rests yields nothing rather than looping`() {
        val c = FakeClock(10_000)
        val b = Backoff(clock = { c() })
        val plan = PollPlan(params, b) { c() }
        for (p in params.filter { it.tier == PollTier.SLOW }) b.onPermanentFailure(p.key)
        assertEquals(0, plan.next().count { it.tier == PollTier.SLOW })
    }

    @Test
    fun `the sleep hint never drops below the floor`() {
        val c = FakeClock(10_000)
        val plan = PollPlan(params, Backoff { c() }) { c() }
        plan.next()
        c.advance(PollPlan.SLOW_MS * 5)
        assertEquals(PollPlan.FLOOR_MS, plan.sleepMs())
    }

    @Test
    fun `the sleep hint is at most one slow round`() {
        val c = FakeClock(10_000)
        val plan = PollPlan(params, Backoff { c() }) { c() }
        plan.next()
        assertTrue(plan.sleepMs() <= PollPlan.SLOW_MS)
        assertTrue(plan.sleepMs() >= PollPlan.FLOOR_MS)
    }

    @Test
    fun `an empty parameter list is harmless`() {
        val c = FakeClock(10_000)
        val plan = PollPlan(emptyList(), Backoff { c() }) { c() }
        assertTrue(plan.next().isEmpty())
        assertTrue(plan.sleepMs() >= PollPlan.FLOOR_MS)
    }

    @Test
    fun `freshness follows the tier`() {
        assertEquals(3_000L, PollPlan.freshnessMs(PollTier.FAST))
        assertEquals(3_500L, PollPlan.freshnessMs(PollTier.LIVE))
        assertEquals(10_000L, PollPlan.freshnessMs(PollTier.SLOW))
        assertTrue(PollPlan.freshnessMs(PollTier.RARE) > PollPlan.freshnessMs(PollTier.SLOW))
    }

    @Test
    fun `every freshness window is longer than its polling interval`() {
        // Otherwise a reading would be declared stale before the next one could arrive.
        assertTrue(PollPlan.freshnessMs(PollTier.FAST) > PollPlan.FAST_MS)
        assertTrue(PollPlan.freshnessMs(PollTier.LIVE) > PollPlan.LIVE_MS)
        assertTrue(PollPlan.freshnessMs(PollTier.SLOW) > PollPlan.SLOW_MS)
    }

    @Test
    fun `a reading goes stale after its window`() {
        val c = FakeClock(0)
        val plan = PollPlan(params, Backoff { c() }) { c() }
        assertTrue(plan.isFresh(J1979.SPEED, takenAt = 0, now = 2_999))
        assertFalse(plan.isFresh(J1979.SPEED, takenAt = 0, now = 3_001))
    }

    // ── the rotation, and the freshness window that has to cover it ────────

    @Test
    fun `counters rotate separately from the slow tier`() {
        val c = FakeClock(10_000)
        val withCounters = params + listOf(J1979.RUN_TIME, J1979.DISTANCE_SINCE_CLEAR)
        val plan = PollPlan(withCounters, Backoff { c() }) { c() }
        // Adding two counters must not lengthen the slow lap: the coolant gauge should
        // still come round every three slow rounds, not every five.
        assertEquals(3 * PollPlan.SLOW_MS, plan.slowRotationMs)
        assertEquals(2 * PollPlan.RARE_MS, plan.rareRotationMs)
    }

    @Test
    fun `a slow parameter stays current for at least two laps of its rotation`() {
        val c = FakeClock(0)
        // Twelve slow parameters means a lap takes 13.2 s — longer than the ten-second
        // tier constant. A reading would expire before its turn came round again, and the
        // gauge would read stale permanently on a perfectly healthy car.
        val many = J1979.all.filter { it.tier == PollTier.SLOW }
        val plan = PollPlan(many, Backoff { c() }) { c() }
        assertTrue(many.size >= 10, "this test needs a long rotation, got ${many.size}")
        assertTrue(
            plan.freshnessFor(J1979.COOLANT_TEMP) >= 2 * plan.slowRotationMs,
            "window ${plan.freshnessFor(J1979.COOLANT_TEMP)} vs lap ${plan.slowRotationMs}",
        )
        assertTrue(plan.freshnessFor(J1979.COOLANT_TEMP) > PollPlan.freshnessMs(PollTier.SLOW))
    }

    @Test
    fun `a short rotation keeps the tier constant`() {
        val c = FakeClock(0)
        val plan = PollPlan(listOf(J1979.SPEED, J1979.RPM, J1979.COOLANT_TEMP), Backoff { c() }) { c() }
        assertEquals(PollPlan.freshnessMs(PollTier.FAST), plan.freshnessFor(J1979.SPEED))
        assertEquals(PollPlan.freshnessMs(PollTier.LIVE), plan.freshnessFor(J1979.RPM))
        // One slow parameter, so a lap is 1.1 s and the ten-second constant still governs.
        assertEquals(PollPlan.freshnessMs(PollTier.SLOW), plan.freshnessFor(J1979.COOLANT_TEMP))
    }

    @Test
    fun `every parameter in a plan outlives two laps of its own rotation`() {
        val c = FakeClock(0)
        val plan = PollPlan(J1979.all, Backoff { c() }) { c() }
        for (p in J1979.all) {
            val lap = when (p.tier) {
                PollTier.SLOW -> plan.slowRotationMs
                PollTier.RARE -> plan.rareRotationMs
                PollTier.FAST -> PollPlan.FAST_MS
                PollTier.LIVE -> PollPlan.LIVE_MS
            }
            assertTrue(
                plan.freshnessFor(p) >= 2 * lap,
                "${p.key}: window ${plan.freshnessFor(p)} does not cover two laps of $lap",
            )
        }
    }

    @Test
    fun `a reading carries the window the plan gave it`() {
        val c = FakeClock(0)
        val plan = PollPlan(J1979.all, Backoff { c() }) { c() }
        val window = plan.freshnessFor(J1979.COOLANT_TEMP)
        val snap = VehicleSnapshot.EMPTY.with(J1979.COOLANT_TEMP, 88.0, takenAt = 0, freshForMs = window)
        assertEquals(88.0, snap.fresh("vehicle.coolantTemp", now = window - 1))
        assertNull(snap.fresh("vehicle.coolantTemp", now = window + 1))
    }
}
