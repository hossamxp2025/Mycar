package dev.mycaropen.obd.protocol

/**
 * A parameter read with UDS service 22, "read data by identifier".
 *
 * Service 01 covers what every car must report. Anything beyond it — fluid temperatures,
 * individual tyre pressures, state of charge — lives behind a manufacturer-defined
 * identifier, and the same number means different things on different makes.
 *
 * So these are data, not code: a definition is only valid together with the vehicles it was
 * verified on. [verifiedOn] records that, and an unverified definition should be shown to
 * the user as provisional rather than as a reading.
 *
 * @param did the 16-bit identifier
 * @param key binding key, in the same namespace as [Pid.key]
 * @param scale multiplier applied to the raw value
 * @param offset added after scaling
 * @param byteCount data bytes the value occupies
 * @param signed whether the raw value is two's complement
 * @param verifiedOn vehicles this definition has actually been confirmed on; empty means
 *   nobody has checked it yet
 */
data class UdsParam(
    val did: Int,
    val key: String,
    val nameEn: String,
    val nameAr: String,
    val unit: String,
    val byteCount: Int,
    val scale: Double,
    val offset: Double = 0.0,
    val signed: Boolean = false,
    val min: Double = Double.NEGATIVE_INFINITY,
    val max: Double = Double.POSITIVE_INFINITY,
    val header: String? = null,
    val verifiedOn: List<String> = emptyList(),
) {
    val isVerified: Boolean get() = verifiedOn.isNotEmpty()

    /** The request text, e.g. `221E1C`. */
    val requestHex: String get() = "22%04X".format(did)

    /**
     * Decode the data bytes that follow the `62 <did-hi> <did-lo>` echo.
     */
    fun decode(data: IntArray): Double? {
        if (data.size < byteCount) return null
        var raw = 0L
        for (i in 0 until byteCount) raw = (raw shl 8) or data[i].toLong()
        if (signed) {
            val bits = byteCount * 8
            val signBit = 1L shl (bits - 1)
            if (raw and signBit != 0L) raw -= (1L shl bits)
        }
        val v = raw * scale + offset
        if (v.isNaN() || v.isInfinite()) return null
        return if (v < min || v > max) null else v
    }
}

/**
 * Service 22 request and reply handling.
 */
object Uds {

    /** Negative response codes worth telling apart. */
    const val NRC_SERVICE_NOT_SUPPORTED = 0x11
    const val NRC_SUBFUNCTION_NOT_SUPPORTED = 0x12
    const val NRC_REQUEST_OUT_OF_RANGE = 0x31
    const val NRC_SECURITY_ACCESS_DENIED = 0x33
    const val NRC_RESPONSE_PENDING = 0x78

    /**
     * Whether a negative reply means "ask again later" rather than "never ask again".
     *
     * 0x78 is the ECU saying it is working on it. Everything else from a read request means
     * this identifier is not available on this vehicle, and the poller should stop asking.
     */
    fun isRetryable(nrc: Int): Boolean = nrc == NRC_RESPONSE_PENDING

    fun nrcText(nrc: Int): String = when (nrc) {
        NRC_SERVICE_NOT_SUPPORTED -> "service not supported"
        NRC_SUBFUNCTION_NOT_SUPPORTED -> "sub-function not supported"
        NRC_REQUEST_OUT_OF_RANGE -> "identifier not supported on this ECU"
        NRC_SECURITY_ACCESS_DENIED -> "security access required"
        NRC_RESPONSE_PENDING -> "response pending"
        else -> "negative response 0x%02X".format(nrc)
    }

    /**
     * The data bytes of a service 22 reply for [param], or null when the reply is for a
     * different identifier.
     */
    fun payload(reply: ElmReply, param: UdsParam): IntArray? {
        val b = reply.bytes
        if (!reply.isData || b.size < 3) return null
        if (b[0] != 0x62) return null
        val did = (b[1] shl 8) or b[2]
        if (did != param.did) return null
        return b.copyOfRange(3, b.size)
    }

    /** Decode a reply straight to a value, or null if it is not a usable answer. */
    fun decode(reply: ElmReply, param: UdsParam): Double? =
        payload(reply, param)?.let { param.decode(it) }
}
