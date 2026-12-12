package dev.mycaropen.obd.protocol

/**
 * Vehicle identification from SAE J1979 service 09.
 *
 * Service 09 carries free-form text rather than scaled numbers, so the work is in
 * recovering exactly the right bytes and refusing anything that is not a real
 * identifier. A VIN that is wrong by one character is worse than no VIN at all: it is
 * used to decide whether the car in front of the adapter is still the same car.
 */
object VehicleIdentity {

    /** Service 09 reply echo. */
    private const val ECHO = 0x49

    /** INFOTYPE 02: vehicle identification number. */
    private const val PID_VIN = 0x02

    /** ISO 3779: seventeen characters, and never I, O or Q. */
    private val VIN_CHARS = "ABCDEFGHJKLMNPRSTUVWXYZ0123456789".toSet()

    /**
     * The VIN in a reply to `0902`, or null when the reply does not carry one.
     *
     * Several modules can answer service 09; the first one that yields a
     * standard-conforming VIN wins, and a module that answers with padding or a truncated
     * string is skipped rather than allowed to produce a short "VIN".
     */
    fun vin(text: String): String? {
        for (message in EcuFrames.split(text)) {
            vinFrom(message.data)?.let { return it }
        }
        return null
    }

    /**
     * The VIN inside one message's bytes.
     *
     * The layout is `49 02 <count> <17 characters>`. The count byte states how many data
     * items follow and is 01 in every reply that carries a VIN, but it is not universally
     * present, so it is dropped only when dropping it is what makes the length right.
     */
    fun vinFrom(data: IntArray): String? {
        if (data.size < 3) return null
        if (data[0] != ECHO || data[1] != PID_VIN) return null

        var body = data.copyOfRange(2, data.size)
        if (body.size != 17 && body.isNotEmpty() && body[0] in 0x00..0x08) {
            body = body.copyOfRange(1, body.size)
        }

        // Pad bytes come in both flavours depending on the module: NUL before the text on
        // a CAN bus that right-aligns into eight-byte frames, spaces after it elsewhere.
        val text = body
            .filter { it != 0x00 }
            .map { (it and 0xFF).toChar() }
            .joinToString("")
            .trim()
            .uppercase()

        if (text.length != 17) return null
        if (!text.all { it in VIN_CHARS }) return null
        return text
    }
}
