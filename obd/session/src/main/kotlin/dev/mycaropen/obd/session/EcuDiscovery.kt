package dev.mycaropen.obd.session

import dev.mycaropen.obd.protocol.EcuFrames
import dev.mycaropen.obd.protocol.ElmParser
import dev.mycaropen.obd.protocol.ReplyStatus
import java.util.function.Consumer

/**
 * Finds a protocol the vehicle will actually answer on.
 *
 * An ELM327 can search for the protocol itself (`ATSP0`), and on a modern car it finds
 * CAN on the first try. It fails more often than its datasheet suggests: on a bus that
 * answers slowly the automatic search gives up before the vehicle replies, and on some
 * adapters a saved protocol from a previous session wins over the search. So automatic
 * is attempted first and then each protocol is named explicitly.
 *
 * Success is defined as the vehicle answering `0100` — service 01, "PIDs supported
 * 01–20" — with at least the four mask bytes the standard says that reply carries.
 * Nothing weaker counts: an adapter will happily report a protocol as connected when the
 * only thing on the bus is itself.
 *
 * The protocol numbers are the ELM327 datasheet's: 3 ISO 9141-2, 4 and 5 ISO 14230-4
 * KWP (slow and fast init), 6 to 9 ISO 15765-4 CAN (11- and 29-bit at 500 and 250
 * kbaud). CAN is tried first because it has been mandatory on light vehicles since the
 * 2008 model year.
 */
object EcuDiscovery {

    /**
     * Protocols to name explicitly, in the order worth trying.
     *
     * J1850 PWM (1) and VPW (2) are left out: they are North-America-only and
     * pre-2001, and the caller already falls back to them after this gives up, so
     * trying them here would only add seconds to every failed discovery.
     */
    private val PROTOCOLS = listOf("6", "7", "8", "9", "5", "4", "3")

    /** The request whose answer proves a vehicle is listening. */
    private const val PROBE = "0100"

    /** Service 01 replies echo 0x41; PID 0x00's answer carries four mask bytes. */
    private const val ECHO = 0x41
    private const val PID_SUPPORTED_01_20 = 0x00
    private const val MASK_BYTES = 4

    /**
     * Return the raw text of the `0100` reply from whichever protocol answered.
     *
     * The raw text is returned rather than anything parsed because the caller feeds it
     * straight back in to read which PIDs the vehicle supports; re-asking would cost a
     * round trip on a bus that has just proved it is slow.
     *
     * @param progress called with the protocol label about to be tried (`"auto"`, then
     *   `"6"`, `"7"` …), for a status line
     * @param pause called between attempts, so the caller decides how long to wait and
     *   can be interrupted; a slow-init protocol needs the bus to settle
     * @throws EcuUnavailableException when nothing answered on any protocol
     */
    @JvmStatic
    @JvmOverloads
    @Throws(Exception::class)
    fun discover(
        elm: Elm,
        progress: Consumer<String>? = null,
        pause: Runnable? = null,
    ): String {
        progress?.accept("auto")
        var status = ReplyStatus.EMPTY

        val automatic = elm.ask(PROBE)
        if (answered(automatic)) return automatic
        status = statusOf(automatic)

        for (protocol in PROTOCOLS) {
            pause?.run()
            progress?.accept(protocol)

            // ATTP sets the protocol to try without disabling the automatic search, so
            // a wrong guess here does not leave the adapter stuck on it.
            val set = elm.ask("ATTP$protocol")
            if (!set.replace(">", " ").trim().equals("OK", ignoreCase = true)) continue

            val reply = elm.ask(PROBE)
            if (answered(reply)) return reply
            status = statusOf(reply)
        }

        throw EcuUnavailableException(status)
    }

    /**
     * Whether a reply really carries the supported-PID mask.
     *
     * Checking the echo as well as the length is what keeps a leftover answer to an
     * earlier command from being read as proof that the bus is alive.
     */
    private fun answered(raw: String): Boolean {
        for (message in EcuFrames.split(raw)) {
            val data = message.data
            if (data.size >= 2 + MASK_BYTES &&
                data[0] == ECHO &&
                data[1] == PID_SUPPORTED_01_20
            ) {
                return true
            }
        }
        return false
    }

    private fun statusOf(raw: String): ReplyStatus = ElmParser.parse(raw).status
}
