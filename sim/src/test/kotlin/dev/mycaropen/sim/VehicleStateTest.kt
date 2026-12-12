package dev.mycaropen.sim

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class VehicleStateTest {

    @Test
    fun `a stationary engine idles instead of stopping`() {
        val v = VehicleState(DriveProfile.IDLE)
        repeat(100) { v.advance(100) }
        assertEquals(0.0, v.speedKmh)
        assertTrue(v.rpm in 700.0..820.0, "idle rpm was ${v.rpm}")
        assertEquals(0.0, v.throttlePct)
        assertTrue(v.engineLoadPct > 0, "an idling engine is still doing work")
    }

    @Test
    fun `the car reaches the speed it is asked for`() {
        val v = VehicleState(DriveProfile.constant(80.0))
        repeat(400) { v.advance(100) }
        assertTrue(abs(v.speedKmh - 80.0) < 0.5, "settled at ${v.speedKmh}")
    }

    @Test
    fun `acceleration is not instant`() {
        val v = VehicleState(DriveProfile.constant(100.0))
        v.advance(1000)
        assertTrue(v.speedKmh in 1.0..15.0, "one second gave ${v.speedKmh} km/h")
    }

    @Test
    fun `revs rise with speed and fall when the gearbox shifts up`() {
        val v = VehicleState(DriveProfile.HIGHWAY)
        var previousSpeed = 0.0
        var sawShiftDown = false
        var lastRpm = 0.0
        repeat(300) {
            v.advance(100)
            if (v.speedKmh > previousSpeed && v.rpm < lastRpm - 100) sawShiftDown = true
            previousSpeed = v.speedKmh
            lastRpm = v.rpm
        }
        assertTrue(sawShiftDown, "revs never dropped while speed rose: no shift modelled")
        assertTrue(v.rpm in 700.0..6500.0)
    }

    @Test
    fun `a cold engine warms towards the thermostat and stops there`() {
        val v = VehicleState(DriveProfile.IDLE, ambientC = 5.0, startCoolantC = 5.0)
        assertEquals(5.0, v.coolantC)
        repeat(60) { v.advance(1000) }
        val afterOneMinute = v.coolantC
        assertTrue(afterOneMinute > 25.0, "still $afterOneMinute C after a minute")
        repeat(1200) { v.advance(1000) }
        assertTrue(v.coolantC in 88.0..90.1, "settled at ${v.coolantC} C")
    }

    @Test
    fun `oil lags the coolant`() {
        val v = VehicleState(DriveProfile.IDLE, ambientC = 5.0, startCoolantC = 5.0)
        repeat(120) { v.advance(1000) }
        assertTrue(v.oilTempC < v.coolantC, "oil ${v.oilTempC} should lag coolant ${v.coolantC}")
        assertTrue(v.oilTempC > 5.0, "oil never warmed")
    }

    @Test
    fun `fuel is consumed, slowly`() {
        val v = VehicleState(DriveProfile.CITY)
        val start = v.fuelLevelPct
        repeat(600) { v.advance(1000) }   // ten minutes
        assertTrue(v.fuelLevelPct < start, "no fuel used in ten minutes")
        assertTrue(start - v.fuelLevelPct < 5.0, "used ${start - v.fuelLevelPct}% in ten minutes")
    }

    @Test
    fun `the fuel rate is a believable number of litres per hour`() {
        val idle = VehicleState(DriveProfile.IDLE)
        repeat(50) { idle.advance(200) }
        assertTrue(idle.fuelRateLph in 0.4..2.0, "idle consumption ${idle.fuelRateLph} L/h")

        val cruise = VehicleState(DriveProfile.constant(100.0))
        repeat(300) { cruise.advance(200) }
        assertTrue(cruise.fuelRateLph in 2.0..14.0, "cruise consumption ${cruise.fuelRateLph} L/h")
    }

    @Test
    fun `a running engine is charging`() {
        val v = VehicleState(DriveProfile.IDLE)
        v.advance(100)
        assertTrue(v.voltage > 13.5, "a running engine charges: ${v.voltage}")
    }

    @Test
    fun `distance accumulates at the speed being driven`() {
        val v = VehicleState(DriveProfile.constant(60.0))
        repeat(360) { v.advance(1000) }   // six minutes, most of it at 60 km/h
        assertTrue(v.tripKm in 5.0..6.1, "covered ${v.tripKm} km")
    }

    @Test
    fun `the oxygen sensor swings about stoichiometric`() {
        val v = VehicleState(DriveProfile.IDLE)
        var low = 1.0
        var high = 0.0
        repeat(200) {
            v.advance(50)
            low = minOf(low, v.o2Volts)
            high = maxOf(high, v.o2Volts)
        }
        assertTrue(low < 0.2, "never went lean: $low")
        assertTrue(high > 0.7, "never went rich: $high")
    }

    @Test
    fun `the city loop repeats exactly`() {
        val a = DriveProfile.CITY.targetSpeedKmh(30_000)
        val b = DriveProfile.CITY.targetSpeedKmh(150_000)
        assertEquals(a, b, "the loop should be two minutes long")
    }

    @Test
    fun `the same seed gives the same drive`() {
        fun run(): String {
            val v = VehicleState(DriveProfile.CITY, seed = 42)
            repeat(300) { v.advance(200) }
            return v.describe()
        }
        assertEquals(run(), run())
    }

    @Test
    fun `time does not run backwards`() {
        assertFailsWith<IllegalArgumentException> { VehicleState().advance(-1) }
    }

    @Test
    fun `a zero step changes nothing`() {
        val v = VehicleState(DriveProfile.CITY)
        repeat(10) { v.advance(100) }
        val before = v.describe()
        v.advance(0)
        assertEquals(before, v.describe())
    }
}
