package dev.mycaropen.obd.protocol

/**
 * Why a command was refused.
 */
enum class Denial {
    /** The service number is one that writes to, resets or reprograms a module. */
    WRITES_TO_VEHICLE,

    /** Clearing codes erases freeze-frame evidence and readiness monitors. */
    CLEARS_DIAGNOSTIC_DATA,

    /** Security access, session control and tester-present handshakes. */
    UNLOCKS_ECU,

    /** Not hex, wrong length, or an unrecognised AT command. */
    MALFORMED,
}

/** A verdict on one outgoing command. */
sealed interface Verdict {
    data object Allowed : Verdict
    data class Denied(val reason: Denial, val explain: String) : Verdict
}

/**
 * Decides which commands may leave the application.
 *
 * The rule this enforces: the app reads, it does not write. Every OBD service that only
 * reports is allowed; every service that changes something in the vehicle is refused here,
 * before a byte reaches the adapter, rather than being guarded somewhere in the UI.
 *
 * This matters more than it looks. A diagnostic bus will accept a reset or a routine request
 * from anything that can speak to it, and a moving car is not a test bench. Refusing at the
 * one place every command passes through means a bug elsewhere in the app cannot turn into a
 * write. Code that genuinely needs to write — a workshop tool, say — should be a separate
 * build with its own deliberate policy and its own consent step, not a flag flipped here.
 */
object CommandPolicy {

    /** Service 01..0A, the legislated OBD-II services, minus the one that clears. */
    private val READ_ONLY_OBD = setOf(0x01, 0x02, 0x03, 0x06, 0x07, 0x08, 0x09, 0x0A)

    /** Service 04 clears codes and the freeze frame. */
    private const val CLEAR_CODES = 0x04

    /** UDS services that only report. 22 read-by-id, 19 read DTC info, 1A/09 read id. */
    private val READ_ONLY_UDS = setOf(0x22, 0x19, 0x1A, 0x23, 0x24)

    private val UNLOCK_UDS = setOf(0x27, 0x10, 0x3E, 0x28, 0x29)

    /**
     * AT commands the app may send: configuration and status only.
     *
     * Notably absent are the ones that program the adapter's own stored defaults (`AT PP`,
     * `AT @3`, `AT CP`/`AT SP` written to memory with `AT WS`-style persistence) — a user
     * who has set up their adapter should not find it altered by this app.
     */
    private val AT_ALLOWED = Regex(
        "^AT\\s*(" +
            "Z|WS|D|E[01]|L[01]|H[01]|S[01]|AT[012]|" +
            "I|@1|RV|DP|DPN|" +
            "SP\\s*[0-9A]|SP\\s*A?[0-9A]|TP\\s*[0-9A]|" +
            "ST\\s*[0-9A-F]{1,2}|" +
            "CRA\\s*[0-9A-F]{3,8}|CRA|CAF[01]|CFC[01]|" +
            "SH\\s*[0-9A-F]{3,8}|" +
            "DESC|IGN|" +
            "M[01]" +
            ")\\s*$",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Judge one command exactly as it would go on the wire.
     *
     * @param command the command text, e.g. `010C`, `ATZ`, `22 1E 1C`
     */
    fun judge(command: String): Verdict {
        val c = command.trim()
        if (c.isEmpty()) return Verdict.Denied(Denial.MALFORMED, "empty command")

        if (c.uppercase().startsWith("AT") || c.uppercase().startsWith("ST")) {
            return if (AT_ALLOWED.matches(c)) {
                Verdict.Allowed
            } else {
                Verdict.Denied(Denial.MALFORMED, "adapter command not on the allow list: $c")
            }
        }

        val hex = c.filter { !it.isWhitespace() }
        if (hex.length < 2 || hex.length % 2 != 0 || hex.any { it.digitToIntOrNull(16) == null }) {
            return Verdict.Denied(Denial.MALFORMED, "not a whole number of hex bytes: $c")
        }

        val service = hex.substring(0, 2).toInt(16)
        return when {
            service == CLEAR_CODES -> Verdict.Denied(
                Denial.CLEARS_DIAGNOSTIC_DATA,
                "service 04 erases stored codes, the freeze frame and readiness monitors",
            )
            service in READ_ONLY_OBD -> Verdict.Allowed
            service in READ_ONLY_UDS -> Verdict.Allowed
            service in UNLOCK_UDS -> Verdict.Denied(
                Denial.UNLOCKS_ECU,
                "service %02X opens a diagnostic session or security access".format(service),
            )
            else -> Verdict.Denied(
                Denial.WRITES_TO_VEHICLE,
                "service %02X is not a read service".format(service),
            )
        }
    }

    /** Convenience for call sites that only need yes or no. */
    fun isAllowed(command: String): Boolean = judge(command) is Verdict.Allowed
}
