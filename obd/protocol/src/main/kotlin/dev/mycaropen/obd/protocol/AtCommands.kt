package dev.mycaropen.obd.protocol

/**
 * One step of adapter setup.
 *
 * @param command the text to send
 * @param why a short note for the connection log, so a failed handshake can be read back
 * @param required when false, a failure is noted and the handshake continues
 */
data class InitStep(val command: String, val why: String, val required: Boolean = true)

/**
 * The ELM327 setup sequence.
 *
 * Order matters: echo goes off before anything else, because leaving it on means every
 * reply arrives with its own request glued to the front and the parser has to guess.
 */
object AtCommands {

    /**
     * The handshake, in order.
     *
     * Protocol selection is left on automatic. A specific protocol can be forced later
     * once [Protocol.fromDpn] has reported what the adapter settled on, which is faster on
     * reconnect but must never be the first attempt on an unknown car.
     */
    val handshake: List<InitStep> = listOf(
        InitStep("ATZ", "reset the adapter to a known state"),
        InitStep("ATE0", "turn echo off so replies stand alone"),
        InitStep("ATL0", "no extra linefeeds"),
        InitStep("ATS1", "keep spaces: unambiguous parsing is worth more than the bytes"),
        InitStep("ATH0", "headers off until a reason to read them appears"),
        InitStep("ATAT1", "adaptive timing: as fast as the bus allows"),
        InitStep("ATI", "record the adapter's identification string", required = false),
        InitStep("ATRV", "read battery voltage: proves the adapter sees the car", required = false),
        InitStep("ATSP0", "automatic protocol search"),
        InitStep("0100", "first real request; this is what triggers the search"),
        InitStep("ATDPN", "ask which protocol the search settled on", required = false),
    )

    /** Turn headers on, for the one case that needs them: finding which ECUs answer. */
    const val HEADERS_ON = "ATH1"

    /** Turn headers off again. */
    const val HEADERS_OFF = "ATH0"
}

/**
 * The OBD-II link layers an ELM327 can select, as numbered by `AT DPN`.
 */
enum class Protocol(val dpn: Char, val label: String) {
    AUTOMATIC('0', "Automatic"),
    J1850_PWM('1', "SAE J1850 PWM (41.6 kbit/s)"),
    J1850_VPW('2', "SAE J1850 VPW (10.4 kbit/s)"),
    ISO_9141_2('3', "ISO 9141-2"),
    ISO_14230_4_KWP_SLOW('4', "ISO 14230-4 KWP (5 baud init)"),
    ISO_14230_4_KWP_FAST('5', "ISO 14230-4 KWP (fast init)"),
    ISO_15765_4_CAN_11_500('6', "ISO 15765-4 CAN (11 bit, 500 kbit/s)"),
    ISO_15765_4_CAN_29_500('7', "ISO 15765-4 CAN (29 bit, 500 kbit/s)"),
    ISO_15765_4_CAN_11_250('8', "ISO 15765-4 CAN (11 bit, 250 kbit/s)"),
    ISO_15765_4_CAN_29_250('9', "ISO 15765-4 CAN (29 bit, 250 kbit/s)"),
    SAE_J1939_CAN('A', "SAE J1939 CAN (29 bit, 250 kbit/s)"),
    ;

    /** True when this link layer carries 29-bit identifiers. */
    val isExtendedId: Boolean
        get() = this == ISO_15765_4_CAN_29_500 ||
            this == ISO_15765_4_CAN_29_250 ||
            this == SAE_J1939_CAN

    /** True for any CAN variant, where ISO-TP framing applies. */
    val isCan: Boolean get() = dpn in "6789A"

    companion object {
        /**
         * Read an `AT DPN` answer.
         *
         * The adapter prefixes the digit with `A` when it chose the protocol itself, as in
         * `A6`. Both forms map to the same protocol.
         */
        fun fromDpn(reply: String): Protocol? {
            val t = reply.trim().uppercase()
            if (t.isEmpty()) return null
            // "A6" means the adapter chose protocol 6 itself. A bare "A" is protocol 10,
            // J1939 — so the prefix only comes off when something follows it.
            val c = if (t.length > 1 && t[0] == 'A') t[1] else t[0]
            return entries.firstOrNull { it.dpn == c }
        }
    }
}
