package dev.mycaropen.sim

import dev.mycaropen.obd.protocol.Protocol

/**
 * An ELM327 adapter with a car behind it, speaking text.
 *
 * Give it a command string, get back exactly what the adapter would print, prompt
 * included. Nothing is sent anywhere and no hardware is involved, so the polling engine,
 * the parser and the dashboard can all be driven at full speed, in a unit test, with a
 * vehicle that behaves the same way every run.
 *
 * This is the piece that should exist before any code talks to a real car. A bug found
 * against a simulator costs a test run; the same bug found against a vehicle costs a trip
 * to the car park, and that is the optimistic case.
 *
 * Not thread-safe: one session, one caller.
 */
class Elm327Sim(
    val vehicle: VehicleState = VehicleState(),
    val ecu: EcuProfile = EcuProfile(),
    val faults: AdapterFaults = AdapterFaults.NONE,
    val firmware: String = "ELM327 v1.5",
) {
    // ── adapter settings, as AT commands leave them ─────────────────────────
    var echo: Boolean = true; private set
    var headers: Boolean = false; private set
    var spaces: Boolean = true; private set
    var linefeeds: Boolean = false; private set
    var selectedProtocol: Protocol? = null; private set

    private var searching = true
    private var searchAttempts = 0
    private var requestCount = 0

    /** Every command received, in order. Useful for asserting what an engine actually sent. */
    val log = mutableListOf<String>()

    /** Commands the adapter rejected outright. */
    val rejected = mutableListOf<String>()

    /**
     * Handle one command and return the adapter's complete reply, ending in the `>` prompt.
     */
    fun send(command: String): String {
        val c = command.trim()
        log += c
        if (c.isEmpty()) return prompt("")

        return if (c.uppercase().startsWith("AT")) {
            handleAt(c.uppercase().removePrefix("AT").replace(" ", ""))
        } else {
            handleObd(c)
        }
    }

    // ── adapter commands ────────────────────────────────────────────────────

    private fun handleAt(body: String): String = when {
        body == "Z" || body == "WS" -> {
            echo = true; headers = false; spaces = true; linefeeds = false
            selectedProtocol = null; searching = true; searchAttempts = 0
            prompt(firmware)
        }
        body == "D" -> { headers = false; spaces = true; prompt("OK") }
        body == "I" -> prompt(firmware)
        body == "@1" -> prompt("SIMULATED OBD ADAPTER")
        body == "RV" -> prompt("%.1fV".format(vehicle.voltage))
        body == "E0" -> { echo = false; prompt("OK") }
        body == "E1" -> { echo = true; prompt("OK") }
        body == "H0" -> { headers = false; prompt("OK") }
        body == "H1" -> { headers = true; prompt("OK") }
        body == "S0" -> { spaces = false; prompt("OK") }
        body == "S1" -> { spaces = true; prompt("OK") }
        body == "L0" -> { linefeeds = false; prompt("OK") }
        body == "L1" -> { linefeeds = true; prompt("OK") }
        body.startsWith("AT") && body.length == 3 && body[2] in "012" -> prompt("OK")
        body.startsWith("ST") -> prompt("OK")
        body.startsWith("CRA") || body.startsWith("SH") -> prompt("OK")
        body.startsWith("CAF") || body.startsWith("CFC") || body.startsWith("M") -> prompt("OK")
        body == "DP" -> prompt(selectedProtocol?.label ?: "AUTO")
        body == "DPN" -> prompt(selectedProtocol?.let { "A${it.dpn}" } ?: "A0")
        body.startsWith("SP") -> {
            val d = body.removePrefix("SP").removePrefix("A").firstOrNull()
            if (d == '0' || d == null) {
                selectedProtocol = null
                searching = true
            } else {
                selectedProtocol = Protocol.entries.firstOrNull { it.dpn == d }
                searching = selectedProtocol == null
            }
            prompt("OK")
        }
        body.startsWith("TP") -> prompt("OK")
        else -> { rejected += body; prompt("?") }
    }

    // ── vehicle requests ────────────────────────────────────────────────────

    private fun handleObd(command: String): String {
        val hex = command.filter { !it.isWhitespace() }.uppercase()
        if (hex.length < 2 || hex.length % 2 != 0 || hex.any { it.digitToIntOrNull(16) == null }) {
            rejected += command
            return prompt("?")
        }
        requestCount++

        if (!faults.busUp) return prompt("UNABLE TO CONNECT")

        // The protocol search runs once, on the first request after a reset. It is visible
        // to the caller because the adapter prints SEARCHING... while it happens, and a
        // parser that mistakes that line for data will decode nonsense.
        var preamble = ""
        if (searching) {
            if (searchAttempts < faults.searchFails) {
                searchAttempts++
                return prompt("SEARCHING...\rUNABLE TO CONNECT")
            }
            searching = false
            selectedProtocol = ecu.protocol
            preamble = "SEARCHING...\r"
        }

        if (faults.dropEveryNth > 0 && requestCount % faults.dropEveryNth == 0) {
            return prompt(preamble + "NO DATA")
        }

        val service = hex.substring(0, 2).toInt(16)
        val args = hex.drop(2).chunked(2).map { it.toInt(16) }

        val body = when (service) {
            0x01 -> service01(args)
            0x03 -> frame(0x43, ecu.dtcBytes(ecu.storedDtcs))
            0x07 -> frame(0x47, ecu.dtcBytes(ecu.pendingDtcs))
            0x0A -> frame(0x4A, ecu.dtcBytes(ecu.permanentDtcs))
            0x09 -> service09(args)
            0x22 -> service22(args)
            // The simulator does honour service 04, because the whole point of a
            // simulator is that destructive operations can be exercised safely here.
            // `CommandPolicy` in :obd:protocol still refuses to send it.
            0x04 -> frame(0x44, intArrayOf())
            else -> null
        }

        if (body == null) return prompt(preamble + "NO DATA")

        if (faults.garbleEveryNth > 0 && requestCount % faults.garbleEveryNth == 0) {
            return prompt(preamble + body.take(body.length / 2))
        }
        return prompt(preamble + body)
    }

    private fun service01(args: List<Int>): String? {
        val pid = args.firstOrNull() ?: return null
        if (pid !in ecu.supported) return null
        if (pid in faults.silentPids) return null
        val data = PidEncoder.encode(pid, vehicle, ecu) ?: return null
        return frame(0x41, intArrayOf(pid) + data)
    }

    private fun service09(args: List<Int>): String? {
        val sub = args.firstOrNull() ?: return null
        return when (sub) {
            0x00 -> frame(0x49, intArrayOf(0x00, 0x55, 0x00, 0x00, 0x00))
            0x02 -> {
                val vin = ecu.vin ?: return null
                frame(0x49, intArrayOf(0x02, 0x01) + vin.map { it.code }.toIntArray())
            }
            else -> null
        }
    }

    private fun service22(args: List<Int>): String? {
        if (args.size < 2) return null
        val did = (args[0] shl 8) or args[1]
        val raw = ecu.extendedDids[did]
            ?: return frame(0x7F, intArrayOf(0x22, 0x31), negative = true)
        return frame(0x62, intArrayOf(args[0], args[1], (raw shr 8) and 0xFF, raw and 0xFF))
    }

    // ── wire formatting ─────────────────────────────────────────────────────

    /**
     * Render a reply as the adapter would print it.
     *
     * Short answers are one line. Anything over seven bytes needs more than one CAN frame,
     * and the adapter renders that in one of two ways depending on whether headers are on:
     * numbered lines when it is reassembling for us, raw ISO-TP frames when it is not.
     * Both forms come out of here so a parser can be tested against both.
     */
    private fun frame(first: Int, rest: IntArray, negative: Boolean = false): String {
        val all = if (negative) listOf(0x7F) + rest.toList() else listOf(first) + rest.toList()

        if (all.size <= 7) {
            val line = if (headers) {
                hex(listOf(all.size) + all)
            } else {
                hex(all)
            }
            return if (headers) "${ecu.responseHeader} $line" else line
        }

        val chunks = ArrayList<List<Int>>()
        chunks += all.take(6)
        var i = 6
        while (i < all.size) {
            chunks += all.subList(i, minOf(i + 7, all.size))
            i += 7
        }

        return if (headers) {
            buildString {
                append(ecu.responseHeader).append(' ')
                append(hex(listOf(0x10 or ((all.size shr 8) and 0x0F), all.size and 0xFF) + chunks[0]))
                for ((n, chunk) in chunks.drop(1).withIndex()) {
                    append('\r').append(ecu.responseHeader).append(' ')
                    append(hex(listOf(0x20 or ((n + 1) and 0x0F)) + chunk))
                }
            }
        } else {
            buildString {
                append("%03X".format(all.size))
                for ((n, chunk) in chunks.withIndex()) {
                    append('\r').append(n.toString(16).uppercase()).append(':').append(' ')
                    append(hex(chunk))
                }
            }
        }
    }

    private fun hex(bytes: List<Int>): String =
        bytes.joinToString(if (spaces) " " else "") { "%02X".format(it and 0xFF) }

    private fun prompt(body: String): String {
        val eol = if (linefeeds) "\r\n" else "\r"
        val prefix = if (echo) log.last() + eol else ""
        val text = body.replace("\r", eol)
        return if (text.isEmpty()) "$prefix$eol>" else "$prefix$text$eol$eol>"
    }
}
