package dev.mycaropen.obd.protocol

/**
 * Which list an ECU keeps a trouble code in.
 */
enum class DtcKind(val mode: Int, val requestHex: String) {
    /** Confirmed codes, with the MIL usually lit. Service 03. */
    STORED(0x03, "03"),

    /** Codes seen once, not yet confirmed. Service 07. */
    PENDING(0x07, "07"),

    /** Codes the ECU will not clear until its own drive-cycle test passes. Service 0A. */
    PERMANENT(0x0A, "0A"),
}

/**
 * A diagnostic trouble code, as encoded by SAE J2012.
 *
 * @param code the five-character text form, e.g. `P0301`
 * @param kind which list it came from
 */
data class Dtc(val code: String, val kind: DtcKind) {
    /** The letter: P powertrain, C chassis, B body, U network. */
    val system: Char get() = code[0]

    /** True for the standard-defined range (second digit 0), false for manufacturer codes. */
    val isGeneric: Boolean get() = code[1] == '0'

    override fun toString(): String = code
}

/**
 * Encoding and decoding of trouble codes.
 *
 * Two bytes carry one code. The top two bits pick the system letter, the next two the first
 * digit, and the remaining twelve bits are three hex digits.
 */
object Dtcs {

    private const val SYSTEMS = "PCBU"

    /**
     * Decode one two-byte code.
     *
     * Returns null for `0000`, which is the padding an ECU sends when it has fewer codes
     * than the frame has room for — treating it as a real code would invent a fault.
     */
    fun decodeOne(a: Int, b: Int, kind: DtcKind): Dtc? {
        if (a == 0 && b == 0) return null
        val letter = SYSTEMS[(a shr 6) and 0x03]
        val first = (a shr 4) and 0x03
        val second = a and 0x0F
        val rest = b and 0xFF
        return Dtc("%c%d%01X%02X".format(letter, first, second, rest), kind)
    }

    /**
     * Decode the payload of a service 03 / 07 / 0A reply into codes.
     *
     * @param data the bytes after the service echo. For CAN this starts with a count byte;
     *   pass [hasCountByte] false for the other protocols, which send pairs directly.
     */
    fun decode(data: IntArray, kind: DtcKind, hasCountByte: Boolean = true): List<Dtc> {
        var i = 0
        var limit = Int.MAX_VALUE
        if (hasCountByte && data.isNotEmpty()) {
            limit = data[0]
            i = 1
        }
        val out = ArrayList<Dtc>()
        while (i + 1 < data.size && out.size < limit) {
            decodeOne(data[i], data[i + 1], kind)?.let { out += it }
            i += 2
        }
        return out
    }

    /** The two bytes that encode [code], for round-trip tests and for simulators. */
    fun encode(code: String): IntArray {
        require(code.length == 5) { "a DTC is five characters: $code" }
        val sys = SYSTEMS.indexOf(code[0].uppercaseChar())
        require(sys >= 0) { "unknown system letter: ${code[0]}" }
        val first = code[1].digitToInt()
        require(first in 0..3) { "first digit must be 0..3: $code" }
        val second = code[2].digitToInt(16)
        val rest = code.substring(3).toInt(16)
        return intArrayOf((sys shl 6) or (first shl 4) or second, rest)
    }
}
