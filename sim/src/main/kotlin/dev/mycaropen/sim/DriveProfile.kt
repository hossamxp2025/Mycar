package dev.mycaropen.sim

import kotlin.math.max
import kotlin.math.min

/**
 * What the car is doing, as a function of how long the drive has been running.
 *
 * A profile only states the *intent* — the speed the driver is asking for.
 * [VehicleState] turns that into engine behaviour, because the relationship between a
 * driver's foot and a tachometer is the part worth modelling properly.
 */
fun interface DriveProfile {
    /** Target road speed in km/h at [elapsedMs] into the drive. */
    fun targetSpeedKmh(elapsedMs: Long): Double

    companion object {
        /** Engine running, car stationary. The state most dashboards are first seen in. */
        val IDLE = DriveProfile { 0.0 }

        /**
         * A two-minute loop of town driving: pull away, cruise, slow for a junction, stop.
         *
         * Repeating on a fixed period makes a long soak test reproducible — the same
         * second of the loop always asks for the same speed.
         */
        val CITY = DriveProfile { ms ->
            when (val t = (ms / 1000.0) % 120.0) {
                in 0.0..5.0 -> 0.0
                in 5.0..20.0 -> (t - 5.0) / 15.0 * 50.0
                in 20.0..50.0 -> 50.0
                in 50.0..60.0 -> 50.0 - (t - 50.0) / 10.0 * 20.0
                in 60.0..85.0 -> 30.0
                in 85.0..95.0 -> 30.0 + (t - 85.0) / 10.0 * 25.0
                in 95.0..110.0 -> 55.0
                else -> max(0.0, 55.0 - (t - 110.0) / 10.0 * 55.0)
            }
        }

        /** Join a motorway, settle at 110 km/h. */
        val HIGHWAY = DriveProfile { ms ->
            val t = ms / 1000.0
            min(110.0, t * 4.0)
        }

        /** A fixed speed, for tests that want one number and no drama. */
        fun constant(kmh: Double) = DriveProfile { kmh }
    }
}
