package dev.mycaropen.obd.protocol

/**
 * A single OBD-II service 01 parameter, as defined by SAE J1979.
 *
 * The PID numbers, byte counts and scaling rules below come from the published standard.
 * Nothing here is derived from another application's code.
 *
 * [decode] receives only the data bytes of the parameter (service and PID echo already
 * stripped by [ElmReply.payload01]) and returns the engineering value, or `null` when the ECU
 * reported "not available" or the frame was too short to carry the parameter.
 */
data class Pid(
    /** PID number inside service 01, e.g. 0x0C for engine RPM. */
    val id: Int,
    /** Stable key used by themes and UI bindings, e.g. `vehicle.rpm`. */
    val key: String,
    val nameEn: String,
    val nameAr: String,
    val unit: String,
    /** Data bytes the parameter occupies. */
    val byteCount: Int,
    /** Lowest value the standard allows, for gauge scaling and sanity checks. */
    val min: Double,
    /** Highest value the standard allows. */
    val max: Double,
    /** How often this parameter is worth asking for. */
    val tier: PollTier,
    private val decoder: (IntArray) -> Double?,
) {
    /** Hex text as it goes on the wire, e.g. `010C`. */
    val requestHex: String get() = "01%02X".format(id)

    /**
     * Decode data bytes into an engineering value.
     *
     * Returns `null` when there are fewer bytes than [byteCount], when the decoder itself
     * rejects the reading, or when the result falls outside [min]..[max].
     */
    fun decode(data: IntArray): Double? {
        if (data.size < byteCount) return null
        val v = decoder(data) ?: return null
        if (v.isNaN() || v.isInfinite()) return null
        return if (v < min || v > max) null else v
    }

    override fun toString(): String = "Pid(0x%02X %s)".format(id, key)
}

/**
 * How fast a parameter changes, which decides how often the engine asks for it.
 *
 * Interval figures live in [PollPlan]; this enum only classifies.
 */
enum class PollTier {
    /** Road speed. Drives the largest number on screen, so it gets the shortest interval. */
    FAST,

    /** RPM and anything else the driver watches move. */
    LIVE,

    /** Temperatures, levels, voltages: real but slow. */
    SLOW,

    /** Counters and trip totals. Asked for rarely. */
    RARE,
}
