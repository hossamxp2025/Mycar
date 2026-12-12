package dev.mycaropen.obd.protocol

/**
 * How a reply from the adapter turned out.
 */
enum class ReplyStatus {
    /** Usable data bytes were recovered. */
    DATA,

    /** The ECU answered negatively (service 7F) — see [ElmReply.negativeCode]. */
    NEGATIVE,

    /** The adapter said NO DATA: the ECU did not answer in time. */
    NO_DATA,

    /** The adapter could not find a bus (UNABLE TO CONNECT, BUS INIT: ERROR, CAN ERROR …). */
    BUS_ERROR,

    /** STOPPED, BUFFER FULL, FB ERROR, "?" and friends. */
    ADAPTER_ERROR,

    /** Nothing but whitespace or a bare prompt. */
    EMPTY,

    /**
     * The adapter never finished its answer.
     *
     * Distinct from [ADAPTER_ERROR] on purpose: an error means the adapter spoke and said
     * no, a timeout means the link itself may be gone. The first is worth retrying on the
     * same connection; the second is a reason to question the connection.
     */
    TIMEOUT,
}

/**
 * One parsed reply to one request.
 *
 * @param status what kind of reply it was
 * @param bytes every data byte recovered, service echo included
 * @param raw the adapter text this was parsed from, trimmed, for logs and bug reports
 * @param negativeCode the NRC byte when [status] is [ReplyStatus.NEGATIVE]
 */
data class ElmReply(
    val status: ReplyStatus,
    val bytes: IntArray,
    val raw: String,
    val negativeCode: Int? = null,
) {
    val isData: Boolean get() = status == ReplyStatus.DATA

    /**
     * The data bytes of a service 01 parameter, with the `41` echo and the PID echo removed.
     *
     * Returns null when this reply is not data, does not echo service 01, or does not echo
     * [pid] — a stale reply left in the buffer from an earlier request must never be
     * attributed to the parameter now being read.
     */
    fun payload01(pid: Int): IntArray? {
        if (!isData || bytes.size < 2) return null
        if (bytes[0] != 0x41 || bytes[1] != pid) return null
        return bytes.copyOfRange(2, bytes.size)
    }

    /** The data bytes after a `mode + 0x40` echo, for services other than 01. */
    fun payloadMode(mode: Int): IntArray? {
        if (!isData || bytes.isEmpty()) return null
        if (bytes[0] != mode + 0x40) return null
        return bytes.copyOfRange(1, bytes.size)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ElmReply) return false
        return status == other.status &&
            bytes.contentEquals(other.bytes) &&
            raw == other.raw &&
            negativeCode == other.negativeCode
    }

    override fun hashCode(): Int {
        var r = status.hashCode()
        r = 31 * r + bytes.contentHashCode()
        r = 31 * r + raw.hashCode()
        r = 31 * r + (negativeCode ?: 0)
        return r
    }
}

/**
 * Turns the text an ELM327-style adapter prints into [ElmReply]s.
 *
 * The adapter's output is deliberately human-readable, which makes it loose: headers may or
 * may not be on, multi-frame answers arrive as numbered lines, several ECUs may answer the
 * same request, and status words are mixed in with the hex. Everything here is specified by
 * the ELM327 datasheet and ISO 15765-2; none of it is specific to any one application.
 */
object ElmParser {

    private val ERROR_WORDS = mapOf(
        "NO DATA" to ReplyStatus.NO_DATA,
        "UNABLE TO CONNECT" to ReplyStatus.BUS_ERROR,
        "BUS INIT: ERROR" to ReplyStatus.BUS_ERROR,
        "BUS INIT:ERROR" to ReplyStatus.BUS_ERROR,
        "BUS ERROR" to ReplyStatus.BUS_ERROR,
        "CAN ERROR" to ReplyStatus.BUS_ERROR,
        "BUS BUSY" to ReplyStatus.BUS_ERROR,
        "DATA ERROR" to ReplyStatus.ADAPTER_ERROR,
        "BUFFER FULL" to ReplyStatus.ADAPTER_ERROR,
        "FB ERROR" to ReplyStatus.ADAPTER_ERROR,
        "LV RESET" to ReplyStatus.ADAPTER_ERROR,
        "STOPPED" to ReplyStatus.ADAPTER_ERROR,
        "ACT ALERT" to ReplyStatus.ADAPTER_ERROR,
        "ERR" to ReplyStatus.ADAPTER_ERROR,
    )

    /** Text the adapter emits while it hunts for a protocol; not part of any answer. */
    private val NOISE = listOf("SEARCHING...", "SEARCHING", "BUS INIT:", "BUS INIT")

    /**
     * Parse one complete adapter response — everything received up to and including the
     * `>` prompt.
     */
    fun parse(text: String): ElmReply {
        val raw = text.trim()

        // Status words are matched on the untouched text. Stripping noise first would cut
        // "BUS INIT:" out of "BUS INIT: ERROR" and leave a bare "ERROR" behind, which reads
        // as an adapter fault when it is really the bus failing to come up.
        val rawUpper = raw.uppercase()
        for ((word, status) in ERROR_WORDS) {
            if (rawUpper.contains(word)) return ElmReply(status, IntArray(0), raw)
        }
        if (rawUpper.contains("UNABLE") || rawUpper.contains("?")) {
            return ElmReply(ReplyStatus.ADAPTER_ERROR, IntArray(0), raw)
        }

        var work = raw.replace(">", " ")
        for (n in NOISE) work = work.replace(n, " ", ignoreCase = true)

        val lines = work.split('\n', '\r')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (lines.isEmpty()) return ElmReply(ReplyStatus.EMPTY, IntArray(0), raw)

        val bytes = assemble(lines)
        if (bytes.isEmpty()) return ElmReply(ReplyStatus.EMPTY, IntArray(0), raw)

        if (bytes[0] == 0x7F) {
            val nrc = bytes.getOrNull(2)
            return ElmReply(ReplyStatus.NEGATIVE, bytes, raw, nrc)
        }
        return ElmReply(ReplyStatus.DATA, bytes, raw)
    }

    /**
     * Join the hex of one or more lines into a single byte sequence.
     *
     * An answer longer than one frame reaches us in one of two renderings, and the
     * difference is only how the adapter was configured:
     *
     *  - numbered lines, which is what the adapter prints when it reassembles for us:
     *    a bare total-length line such as `014`, then `0:`, `1:`, `2:` lines of data;
     *  - raw ISO-TP frames, which is what we see with headers on: `7E8 10 14 …` for the
     *    first frame and `7E8 21 …` onwards for the rest.
     *
     * Both are handled, because which one appears depends on settings that other parts of
     * the app may change, and a parser that only knows one of them fails in a way that
     * looks like a vehicle fault.
     */
    private fun assemble(lines: List<String>): IntArray {
        val numbered = lines.filter { it.length > 2 && it[1] == ':' }
        if (numbered.isNotEmpty()) {
            val declared = lines.firstOrNull { it.length in 1..4 && it.all { c -> isHex(c) } }
                ?.toIntOrNull(16)
            val out = ArrayList<Int>()
            for (line in numbered.sortedBy { hexDigit(it[0]) }) {
                out += hexBytes(line.substring(2)).toList()
            }
            val end = if (declared != null && declared in 1..out.size) declared else out.size
            return out.subList(0, end).toIntArray()
        }

        val frames = lines.map { hexBytes(stripHeader(it)) }.filter { it.isNotEmpty() }
        if (frames.isEmpty()) return IntArray(0)

        val first = frames[0]
        if (first.size >= 2 && (first[0] and 0xF0) == 0x10) {
            // ISO-TP first frame: the low nibble and the next byte give the total length.
            val total = ((first[0] and 0x0F) shl 8) or first[1]
            val out = ArrayList<Int>()
            out += first.drop(2)
            for (f in frames.drop(1)) {
                if (f.isNotEmpty() && (f[0] and 0xF0) == 0x20) out += f.drop(1) else out += f.toList()
            }
            val end = if (total in 1..out.size) total else out.size
            return out.subList(0, end).toIntArray()
        }

        // One or more single frames. Several ECUs may answer the same request; take the
        // first answer only, because merging two ECUs' bytes would invent a reading that
        // neither one sent.
        return first
    }

    private fun stripHeader(line: String): String {
        val tokens = line.split(' ', '	').filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return line

        // Spaces off (ATS0) collapses the whole frame into one token. An 11-bit header is
        // three hex digits, so the token length turns odd; that is the only reliable tell,
        // which is why the handshake asks for spaces.
        if (tokens.size == 1) {
            val t = tokens[0]
            if (t.length >= 5 && t.length % 2 == 1 && t.all { isHex(it) }) {
                return afterPci(t.substring(3).chunked(2))
            }
            return line
        }

        val first = tokens[0]
        val isHeader = first.all { isHex(it) } && (first.length == 3 || first.length == 8)
        if (!isHeader) return line
        return afterPci(tokens.drop(1))
    }

    /**
     * Drop the PCI byte that follows a CAN header and keep the bytes it declares.
     *
     * A single frame opens with `0x0N`, where N is the data length. Anything else is left
     * alone: a first frame of a multi-frame answer is handled by the numbered-line path,
     * and an unrecognised PCI is better passed through than silently reinterpreted.
     */
    private fun afterPci(tokens: List<String>): String {
        if (tokens.isEmpty()) return ""
        val pci = tokens[0].takeIf { it.length == 2 }?.toIntOrNull(16)
        if (pci != null && pci in 1..7) {
            return tokens.drop(1).take(minOf(pci, tokens.size - 1)).joinToString(" ")
        }
        return tokens.joinToString(" ")
    }

    private fun isHex(c: Char) = c in '0'..'9' || c in 'A'..'F' || c in 'a'..'f'

    private fun hexDigit(c: Char): Int = c.digitToIntOrNull(16) ?: 99

    /**
     * Every pair of hex digits on the text, whether or not it is spaced.
     *
     * Non-hex characters end the current token rather than being skipped silently, so
     * `41 0C 1A F8` and `410C1AF8` both yield four bytes while stray text cannot merge two
     * unrelated digits into a byte.
     */
    fun hexBytes(text: String): IntArray {
        val out = ArrayList<Int>()
        var high = -1
        for (c in text) {
            val d = c.digitToIntOrNull(16)
            if (d == null) {
                high = -1
                continue
            }
            if (high < 0) high = d else { out += (high shl 4) or d; high = -1 }
        }
        return out.toIntArray()
    }
}
