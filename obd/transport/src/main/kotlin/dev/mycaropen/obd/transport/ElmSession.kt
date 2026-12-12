package dev.mycaropen.obd.transport

import dev.mycaropen.obd.protocol.AtCommands
import dev.mycaropen.obd.protocol.Backoff
import dev.mycaropen.obd.protocol.Dtc
import dev.mycaropen.obd.protocol.DtcKind
import dev.mycaropen.obd.protocol.Dtcs
import dev.mycaropen.obd.protocol.J1979
import dev.mycaropen.obd.protocol.Pid
import dev.mycaropen.obd.protocol.Protocol
import dev.mycaropen.obd.protocol.ReplyStatus
import dev.mycaropen.obd.protocol.UdsParam
import dev.mycaropen.obd.protocol.Uds

/**
 * One parameter read, with enough context to act on a failure.
 *
 * A bare null cannot be acted on: a parameter this car does not have and a link that has
 * gone away both read as "no value", and the right response differs completely. The first
 * means stop asking for that parameter; the second means stop asking for anything and
 * reconnect.
 */
data class ReadResult(
    val key: String,
    val value: Double?,
    val status: ReplyStatus?,
    /** True when the parameter was skipped because it is resting. Nothing was sent. */
    val skipped: Boolean = false,
) {
    /** True when the link itself failed, as opposed to the vehicle declining to answer. */
    val isLinkFailure: Boolean get() = status == ReplyStatus.TIMEOUT
}

/** Where a session is in its life. */
enum class LinkState {
    /** Nothing has been attempted, or the link was closed. */
    IDLE,

    /** The handshake is running. */
    CONNECTING,

    /** The adapter answered and the vehicle's parameter list is known. */
    READY,

    /** The handshake failed. [ElmSession.failure] says why. */
    FAILED,
}

/**
 * A connected conversation with one vehicle.
 *
 * Runs the handshake, finds out what the car actually supports, and reads parameters.
 *
 * The discovery step is the part worth insisting on. It is tempting to ask for a fixed
 * list of parameters and treat silence as a missing sensor, but most cars support well
 * under half of the standard list, and every unsupported request costs a full adapter
 * timeout — far more than a successful read. Asking the ECU what it has, once, is what
 * makes the gauges move smoothly afterwards.
 */
class ElmSession(
    private val link: ElmLink,
    private val backoff: Backoff = Backoff(),
) {
    var state: LinkState = LinkState.IDLE
        private set

    /** Why [connect] failed, when it did. */
    var failure: String? = null
        private set

    var protocol: Protocol? = null
        private set

    /** Adapter identification string, as reported by `AT I`. */
    var adapterId: String? = null
        private set

    /** The service 01 parameters this vehicle answers. Empty until [connect] succeeds. */
    var supported: List<Pid> = emptyList()
        private set

    /** Every PID number the ECU claimed, including ones this app does not decode. */
    var announced: Set<Int> = emptySet()
        private set

    /**
     * Run the handshake and discover the vehicle's parameters.
     *
     * @return true when the session reached [LinkState.READY]
     */
    fun connect(): Boolean {
        state = LinkState.CONNECTING
        failure = null

        for (step in AtCommands.handshake) {
            val reply = try {
                link.send(step.command)
            } catch (e: TransportException) {
                return fail("link failed during '${step.command}': ${e.message}")
            }

            if (step.command == "ATI") adapterId = reply.raw.lineSequence().firstOrNull()?.trim()
            if (step.command == "ATDPN") protocol = Protocol.fromDpn(reply.raw)

            if (!step.required) continue
            when (reply.status) {
                ReplyStatus.TIMEOUT ->
                    return fail("no answer to '${step.command}' — is the adapter connected?")
                ReplyStatus.BUS_ERROR ->
                    return fail("'${step.command}': no vehicle bus — is the ignition on?")
                ReplyStatus.ADAPTER_ERROR ->
                    return fail("adapter rejected '${step.command}'")
                else -> Unit
            }
        }

        announced = discover()
        if (announced.isEmpty()) return fail("the ECU reported no supported parameters")
        supported = J1979.all.filter { it.id in announced }
        if (supported.isEmpty()) {
            return fail("the ECU supports ${announced.size} parameters, none of them decodable here")
        }

        state = LinkState.READY
        return true
    }

    /**
     * Walk the support ranges.
     *
     * Each range's reply ends with a bit saying whether the next range exists, so the walk
     * stops where the car stops rather than asking for ranges that will time out.
     */
    private fun discover(): Set<Int> {
        val found = LinkedHashSet<Int>()
        var base = 0x00
        while (base <= 0xC0) {
            val reply = link.send("01%02X".format(base))
            val data = reply.payload01(base) ?: break
            val range = J1979.supportedFrom(base, data)
            if (range.isEmpty()) break
            found += range
            val next = base + 0x20
            if (next !in range) break
            found += next
            base = next
        }
        return found
    }

    private fun fail(why: String): Boolean {
        state = LinkState.FAILED
        failure = why
        return false
    }

    /** True while the link underneath is usable. */
    val linkAlive: Boolean get() = link.isOpen

    /**
     * Read one parameter.
     *
     * @return the value, or null when the vehicle did not answer, the answer was for
     *   something else, or the parameter is resting after repeated failures
     */
    fun read(pid: Pid): Double? = readDetailed(pid).value

    /** Read one parameter, keeping the reason a failure failed. */
    fun readDetailed(pid: Pid): ReadResult {
        check(state == LinkState.READY) { "the session is $state, not READY" }
        if (!backoff.isReady(pid.key)) return ReadResult(pid.key, null, null, skipped = true)

        val reply = link.send(pid.requestHex)
        val value = if (reply.status == ReplyStatus.DATA) {
            reply.payload01(pid.id)?.let { pid.decode(it) }
        } else {
            null
        }

        if (value == null) backoff.onFailure(pid.key) else backoff.onSuccess(pid.key)
        return ReadResult(pid.key, value, reply.status)
    }

    /** Read a manufacturer parameter with service 22. */
    fun read(param: UdsParam): Double? = readDetailed(param).value

    /** Read a manufacturer parameter, keeping the reason a failure failed. */
    fun readDetailed(param: UdsParam): ReadResult {
        check(state == LinkState.READY) { "the session is $state, not READY" }
        if (!backoff.isReady(param.key)) return ReadResult(param.key, null, null, skipped = true)

        val reply = link.send(param.requestHex)
        if (reply.status == ReplyStatus.NEGATIVE) {
            val nrc = reply.negativeCode
            // "Not supported on this ECU" will never become supported. Stop asking now
            // rather than paying for the round trip every lap.
            if (nrc != null && !Uds.isRetryable(nrc)) backoff.onPermanentFailure(param.key)
            else backoff.onFailure(param.key)
            return ReadResult(param.key, null, reply.status)
        }
        val value = Uds.decode(reply, param)
        if (value == null) backoff.onFailure(param.key) else backoff.onSuccess(param.key)
        return ReadResult(param.key, value, reply.status)
    }

    /** Read one of the three trouble-code lists. */
    fun readDtcs(kind: DtcKind): List<Dtc> {
        check(state == LinkState.READY) { "the session is $state, not READY" }
        val reply = link.send(kind.requestHex)
        val data = reply.payloadMode(kind.mode) ?: return emptyList()
        return Dtcs.decode(data, kind)
    }

    /** The vehicle identification number, or null if this ECU does not report one. */
    fun readVin(): String? {
        check(state == LinkState.READY) { "the session is $state, not READY" }
        val reply = link.send("0902")
        if (reply.status != ReplyStatus.DATA) return null
        val b = reply.bytes
        if (b.size < 20 || b[0] != 0x49 || b[1] != 0x02) return null
        val vin = b.drop(3).map { it.toChar() }.joinToString("").trim()
        return vin.takeIf { it.length == 17 && it.all { c -> c.isLetterOrDigit() } }
    }

    /** Parameters currently resting after repeated failures. */
    fun resting(): Set<String> = backoff.resting()

    fun close() {
        link.close()
        state = LinkState.IDLE
        supported = emptyList()
        announced = emptySet()
        backoff.reset()
    }
}
