package dev.mycaropen.obd.protocol

/**
 * One reading, with the moment it was taken.
 *
 * The timestamp is not decoration. A dashboard that shows the last number it received, with
 * no indication of when, will happily display a frozen 90 km/h for a car standing still
 * after the adapter has stopped answering. Keeping the time alongside the value makes that
 * state representable, and [isFresh] makes it checkable.
 */
data class Reading(
    val key: String,
    val value: Double,
    val unit: String,
    val takenAt: Long,
    val tier: PollTier,
    /**
     * How long this reading stays current.
     *
     * It is carried on the reading rather than looked up from the tier, because the
     * answer depends on how many parameters share the rotation — something only the
     * [PollPlan] that produced the reading knows.
     */
    val freshForMs: Long = PollPlan.freshnessMs(tier),
) {
    fun isFresh(now: Long): Boolean = now - takenAt <= freshForMs
}

/**
 * Everything currently known about the vehicle.
 *
 * Immutable: each round produces a new snapshot, so a UI frame always renders one coherent
 * set of values rather than a map being mutated underneath it.
 */
data class VehicleSnapshot(
    val readings: Map<String, Reading> = emptyMap(),
    val dtcs: List<Dtc> = emptyList(),
    val milOn: Boolean = false,
    val protocol: Protocol? = null,
    val vin: String? = null,
    val connectedSince: Long? = null,
) {
    operator fun get(key: String): Reading? = readings[key]

    /** The value of [key] if it is present and still current, otherwise null. */
    fun fresh(key: String, now: Long): Double? =
        readings[key]?.takeIf { it.isFresh(now) }?.value

    /** This snapshot with [reading] added or replaced. */
    fun with(reading: Reading): VehicleSnapshot =
        copy(readings = readings + (reading.key to reading))

    /** This snapshot with a decoded parameter added. */
    fun with(
        pid: Pid,
        value: Double,
        takenAt: Long,
        freshForMs: Long = PollPlan.freshnessMs(pid.tier),
    ): VehicleSnapshot = with(Reading(pid.key, value, pid.unit, takenAt, pid.tier, freshForMs))

    /** Keys whose readings have gone stale as of [now]. */
    fun stale(now: Long): Set<String> =
        readings.filterValues { !it.isFresh(now) }.keys

    companion object {
        val EMPTY = VehicleSnapshot()
    }
}
