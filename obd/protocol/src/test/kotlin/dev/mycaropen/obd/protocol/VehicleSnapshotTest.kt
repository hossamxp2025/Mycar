package dev.mycaropen.obd.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VehicleSnapshotTest {

    @Test
    fun `an empty snapshot knows nothing`() {
        val s = VehicleSnapshot.EMPTY
        assertNull(s["vehicle.rpm"])
        assertNull(s.fresh("vehicle.rpm", 0))
        assertTrue(s.dtcs.isEmpty())
        assertFalse(s.milOn)
    }

    @Test
    fun `adding a reading leaves the original untouched`() {
        val a = VehicleSnapshot.EMPTY
        val b = a.with(J1979.RPM, 1726.0, takenAt = 1_000)
        assertNull(a["vehicle.rpm"])
        assertEquals(1726.0, b["vehicle.rpm"]?.value)
        assertEquals("rpm", b["vehicle.rpm"]?.unit)
    }

    @Test
    fun `a newer reading replaces the older one`() {
        val s = VehicleSnapshot.EMPTY
            .with(J1979.SPEED, 40.0, takenAt = 1_000)
            .with(J1979.SPEED, 60.0, takenAt = 1_200)
        assertEquals(1, s.readings.size)
        assertEquals(60.0, s["vehicle.speed"]?.value)
    }

    @Test
    fun `a stale reading is not returned as current`() {
        val s = VehicleSnapshot.EMPTY.with(J1979.SPEED, 90.0, takenAt = 0)
        assertEquals(90.0, s.fresh("vehicle.speed", now = 2_000))
        assertNull(s.fresh("vehicle.speed", now = 10_000))
        // The value is still there; only its currency has lapsed.
        assertEquals(90.0, s["vehicle.speed"]?.value)
    }

    @Test
    fun `stale lists exactly the lapsed keys`() {
        val s = VehicleSnapshot.EMPTY
            .with(J1979.SPEED, 90.0, takenAt = 0)              // fresh for 3 s
            .with(J1979.COOLANT_TEMP, 88.0, takenAt = 0)       // fresh for 10 s
        assertEquals(emptySet(), s.stale(2_000))
        assertEquals(setOf("vehicle.speed"), s.stale(5_000))
        assertEquals(setOf("vehicle.speed", "vehicle.coolantTemp"), s.stale(20_000))
    }

    @Test
    fun `a reading carries its own freshness rule`() {
        val fast = Reading("vehicle.speed", 90.0, "km/h", 0, PollTier.FAST)
        val slow = Reading("vehicle.coolantTemp", 88.0, "°C", 0, PollTier.SLOW)
        assertFalse(fast.isFresh(5_000))
        assertTrue(slow.isFresh(5_000))
    }

    @Test
    fun `codes and protocol ride along`() {
        val s = VehicleSnapshot.EMPTY.copy(
            dtcs = listOf(Dtc("P0301", DtcKind.STORED)),
            milOn = true,
            protocol = Protocol.ISO_15765_4_CAN_11_500,
            vin = "1FAHP45S8L6133276",
        )
        assertEquals("P0301", s.dtcs.single().code)
        assertTrue(s.milOn)
        assertTrue(s.protocol!!.isCan)
        assertEquals(17, s.vin!!.length)
    }
}
