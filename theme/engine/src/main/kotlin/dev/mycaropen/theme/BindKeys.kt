package dev.mycaropen.theme

import dev.mycaropen.obd.protocol.J1979
import dev.mycaropen.obd.protocol.Pid

/**
 * Every data key a theme layer may bind to.
 *
 * This is an allow-list, not documentation. A theme naming a key that is not here is
 * rejected at load time with the offending layer's id in the message, because the
 * alternative is a gauge that silently never moves and an author with no way to tell why.
 *
 * The `vehicle.*` keys are taken from [J1979] itself rather than retyped here, so the two
 * can never drift: adding a PID to the protocol module makes it bindable the same day.
 * The remaining keys are filled by the app — trip computer, TPMS, clock, weather — and
 * reach the binder through its extras map.
 */
object BindKeys {

    /** Keys backed directly by a service 01 PID, by key. */
    val VEHICLE_PIDS: Map<String, Pid> = J1979.all.associateBy { it.key }

    /**
     * Keys computed from the snapshot as a whole rather than read from one PID.
     *
     * `vehicle.gear` is estimated from speed and engine speed; it is not a PID, and on a
     * car whose ratios are unknown the binder reports no value rather than a guess.
     */
    val DERIVED: Set<String> = setOf("vehicle.gear", "vehicle.dtcCount")

    /**
     * Transmission fluid temperature.
     *
     * Named in the theme format because dashboards want it, but no service 01 PID in this
     * build carries it — it is manufacturer-specific, reachable only over UDS service 22
     * with a per-make identifier. A theme may bind it; it reads `--` until something
     * supplies it.
     */
    const val TRANSMISSION_FLUID_TEMP = "vehicle.tft"

    /** Supplied by the trip computer. */
    val TRIP: Set<String> = setOf("trip.distance", "trip.duration", "trip.avgSpeed")

    /** Supplied by a TPMS source, which no ELM327 adapter provides on its own. */
    val TPMS: Set<String> = setOf("tpms.fl", "tpms.fr", "tpms.rl", "tpms.rr")

    /** Supplied by the device: clock and weather. */
    val ENV: Set<String> = setOf("env.time", "env.date", "env.weatherTemp", "env.weatherCode")

    /** The whole allow-list — validation rule 6 checks against this. */
    val ALL: Set<String> =
        VEHICLE_PIDS.keys + DERIVED + setOf(TRANSMISSION_FLUID_TEMP) + TRIP + TPMS + ENV

    fun isKnown(key: String): Boolean = key in ALL

    /** The PID behind [bind], or null when it is derived or comes from outside OBD. */
    fun pidFor(bind: String): Pid? = VEHICLE_PIDS[bind]

    /**
     * Keys this build cannot fill from a plain ELM327.
     *
     * A theme binding them is still valid — a head unit may have a TPMS feed or a weather
     * service the OBD engine knows nothing about — but the editor should say so, since
     * otherwise the author ships a gauge that reads `--` on every car.
     */
    val NOT_FROM_OBD: Set<String> =
        TRIP + TPMS + ENV + setOf(TRANSMISSION_FLUID_TEMP, "vehicle.gear")

    /** The unit [bind] reports, taken from the PID where there is one. */
    fun unitFor(bind: String): String? = pidFor(bind)?.unit ?: when (bind) {
        TRANSMISSION_FLUID_TEMP, "env.weatherTemp" -> "°C"
        "trip.distance" -> "km"
        "trip.duration" -> "min"
        "trip.avgSpeed" -> "km/h"
        in TPMS -> "bar"
        else -> null
    }

    /**
     * The default number format for [bind].
     *
     * Per key rather than global: 2847 rpm with a decimal place is noise, while 13.9 V
     * without one hides the only digit that matters.
     */
    fun defaultFormat(bind: String): String = when (bind) {
        "vehicle.voltage", "tpms.fl", "tpms.fr", "tpms.rl", "tpms.rr" -> "%.2f"
        "vehicle.fuelRate", "vehicle.maf", "vehicle.o2B1S1", "vehicle.o2B1S2",
        "trip.distance",
        -> "%.1f"
        "vehicle.engineLoad", "vehicle.throttle", "vehicle.fuelLevel" -> "%.0f"
        else -> "%.0f"
    }

    /**
     * A gauge range for [bind], for the editor to pre-fill.
     *
     * The PID's own declared range where there is one, so the defaults track [J1979]
     * instead of drifting from it. A full-scale range is rarely what a dashboard wants —
     * a coolant gauge reading to 215 °C spends its life in the bottom fifth — so
     * [displayRange] narrows the common ones.
     */
    fun defaultRange(bind: String): ClosedFloatingPointRange<Double>? {
        pidFor(bind)?.let { return it.min..it.max }
        return when (bind) {
            "vehicle.dtcCount" -> 0.0..20.0
            "vehicle.gear" -> 0.0..8.0
            TRANSMISSION_FLUID_TEMP -> -40.0..150.0
            "trip.distance" -> 0.0..1000.0
            "trip.duration" -> 0.0..600.0
            "trip.avgSpeed" -> 0.0..200.0
            in TPMS -> 0.0..5.0
            "env.weatherTemp" -> -40.0..60.0
            else -> null
        }
    }

    /** A narrower range suited to a gauge face, falling back to [defaultRange]. */
    fun displayRange(bind: String): ClosedFloatingPointRange<Double>? = when (bind) {
        "vehicle.speed" -> 0.0..240.0
        "vehicle.rpm" -> 0.0..8000.0
        "vehicle.coolantTemp", "vehicle.oilTemp" -> 40.0..130.0
        "vehicle.intakeTemp", "vehicle.ambientTemp" -> -10.0..60.0
        "vehicle.voltage" -> 10.0..16.0
        else -> defaultRange(bind)
    }
}
