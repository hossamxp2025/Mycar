package dev.mycaropen.obd.protocol

/**
 * One complete message recovered from one responder.
 *
 * A single request can be answered by several control units at once — ask `0100` on a CAN
 * bus and the engine, the transmission and the body controller may all reply. [ElmParser]
 * deliberately collapses that to the first answer, because a reading has to come from one
 * module to mean anything. Some work needs the opposite: telling the modules apart, or
 * reassembling an answer that only one of them sent across several frames. That is what
 * this file is for.
 *
 * @param source the responder's address as the adapter printed it, uppercase and without
 *   spaces (`7E8`, `18DAF110`, `6B` for the ISO 9141 source byte). Empty when the adapter
 *   was running with headers off, in which case the responder is unknown rather than
 *   anonymous — do not treat "" as an address that can be compared.
 * @param data every byte of the message, the service echo first, with the transport's own
 *   framing (header, PCI, checksum) removed
 * @param can true when the message arrived in ISO 15765-4 (CAN) framing
 */
data class EcuMessage(
    val source: String,
    val data: IntArray,
    val can: Boolean,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EcuMessage) return false
        return source == other.source && can == other.can && data.contentEquals(other.data)
    }

    override fun hashCode(): Int {
        var r = source.hashCode()
        r = 31 * r + data.contentHashCode()
        r = 31 * r + can.hashCode()
        return r
    }

    override fun toString(): String =
        "EcuMessage($source, ${data.joinToString(" ") { "%02X".format(it) }}, can=$can)"
}

/**
 * Splits an adapter response into one message per responder.
 *
 * Everything here follows the ELM327 datasheet's description of how it prints what it
 * receives, ISO 15765-2 for CAN segmentation, and ISO 9141-2 / ISO 14230-2 for the
 * three-byte header and trailing checksum of the older buses. None of it is specific to
 * any one vehicle or application.
 *
 * Four renderings have to be understood, and which one appears depends only on how the
 * adapter was configured:
 *
 *  1. **Headers off, one frame.** A bare line of hex: `41 0C 1A F8`.
 *  2. **Headers off, reassembled.** The adapter does ISO-TP for us and prints a total
 *     length then numbered rows: `014`, `0: 49 02 01 31 44 34`, `1: 47 50 …`.
 *  3. **Headers on, CAN.** Each line opens with an 11-bit (`7E8`) or 29-bit (`18DAF110`)
 *     address, then the PCI byte, then data. Several addresses may be interleaved, and
 *     one address's answer may run across a first frame (`1x`) and consecutive frames
 *     (`2x`).
 *  4. **Headers on, ISO 9141-2 / ISO 14230.** Three header bytes, data, then a checksum
 *     byte that is the low byte of the sum of everything before it. The checksum is what
 *     makes this form safe to detect: a line is only read this way when it adds up.
 */
object EcuFrames {

    /** Status words mean the request did not produce data from anyone. */
    private val STATUS_WORDS = listOf(
        "NO DATA", "UNABLE TO CONNECT", "BUS INIT: ERROR", "BUS INIT:ERROR",
        "BUS ERROR", "CAN ERROR", "BUS BUSY", "DATA ERROR", "BUFFER FULL",
        "FB ERROR", "LV RESET", "STOPPED", "ACT ALERT", "ERR",
    )

    private val NOISE = listOf("SEARCHING...", "SEARCHING", "BUS INIT:", "BUS INIT")

    /**
     * Every message in [text], in the order the responders first appear.
     *
     * Returns an empty list when the adapter reported a status word instead of data, when
     * the text is empty, or when nothing in it parsed as a message.
     */
    fun split(text: String): List<EcuMessage> {
        val raw = text.trim()
        val upper = raw.uppercase()
        if (STATUS_WORDS.any { upper.contains(it) }) return emptyList()
        if (upper.contains("UNABLE") || upper.contains("?")) return emptyList()

        var work = raw.replace(">", " ")
        for (n in NOISE) work = work.replace(n, " ", ignoreCase = true)

        val lines = work.split('\n', '\r').map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return emptyList()

        numbered(lines)?.let { return listOf(it) }

        // Group the remaining lines by responder, keeping first-seen order, then let each
        // group assemble its own frames. Grouping first is what makes interleaved answers
        // from two modules come apart correctly.
        val groups = LinkedHashMap<String, MutableList<Frame>>()
        for (line in lines) {
            val f = frame(line) ?: continue
            groups.getOrPut(f.source) { ArrayList() } += f
        }
        val out = ArrayList<EcuMessage>()
        for ((source, frames) in groups) out += assemble(source, frames)
        return out
    }

    /** One line, already split into its address and its bytes. */
    private class Frame(val source: String, val bytes: IntArray, val can: Boolean)

    /**
     * The reassembled form: a total-length line followed by `0:`, `1:` … rows.
     *
     * Only the adapter produces this, and only after it has already put the frames back
     * together, so the result is a single message from a responder it did not name.
     */
    private fun numbered(lines: List<String>): EcuMessage? {
        val rows = lines.filter { it.length > 2 && it[1] == ':' }
        if (rows.isEmpty()) return null
        val declared = lines.firstOrNull { it.length in 1..4 && it.all(::isHex) }?.toIntOrNull(16)
        val out = ArrayList<Int>()
        for (row in rows.sortedBy { it[0].digitToIntOrNull(16) ?: 99 }) {
            out += ElmParser.hexBytes(row.substring(2)).toList()
        }
        if (out.isEmpty()) return null
        val end = if (declared != null && declared in 1..out.size) declared else out.size
        return EcuMessage("", out.subList(0, end).toIntArray(), can = true)
    }

    private fun frame(line: String): Frame? {
        val tokens = line.split(' ', '\t').filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null

        // Spaces off (ATS0) collapses a frame into one token. A CAN header is three or
        // eight hex digits, so with 11-bit addressing the token length turns odd — the
        // only tell available, which is why the handshake asks for spaces to stay on.
        if (tokens.size == 1) {
            val t = tokens[0]
            if (!t.all(::isHex)) return null
            if (t.length >= 5 && t.length % 2 == 1) {
                return Frame(t.substring(0, 3).uppercase(), ElmParser.hexBytes(t.substring(3)), true)
            }
            val bytes = ElmParser.hexBytes(t)
            return if (bytes.isEmpty()) null else Frame("", bytes, false)
        }

        val head = tokens[0]
        if (head.all(::isHex) && (head.length == 3 || head.length == 8)) {
            val bytes = ElmParser.hexBytes(tokens.drop(1).joinToString(" "))
            return if (bytes.isEmpty()) null else Frame(head.uppercase(), bytes, true)
        }

        val bytes = ElmParser.hexBytes(line)
        if (bytes.isEmpty()) return null
        iso9141(bytes)?.let { return it }
        return Frame("", bytes, false)
    }

    /**
     * An ISO 9141-2 / ISO 14230-2 frame, recognised by its own checksum.
     *
     * The layout is three header bytes — format, target, source — then the data, then one
     * byte that is the low byte of the sum of everything before it. Requiring the sum to
     * match is what keeps an ordinary headerless line from being mistaken for one of
     * these and losing its first three bytes.
     */
    private fun iso9141(bytes: IntArray): Frame? {
        if (bytes.size < 5) return null
        var sum = 0
        for (i in 0 until bytes.size - 1) sum += bytes[i]
        if (sum and 0xFF != bytes.last()) return null
        // The format byte carries the addressing mode in its top two bits; the documented
        // values in use are 0x48/0x68 (ISO 9141-2) and 0x80..0xBF (ISO 14230 with length).
        val fmt = bytes[0]
        if (fmt != 0x48 && fmt != 0x68 && fmt !in 0x80..0xBF) return null
        return Frame("%02X".format(bytes[2]), bytes.copyOfRange(3, bytes.size - 1), false)
    }

    /**
     * Put one responder's frames back into one message.
     *
     * On CAN this is ISO 15765-2: a single frame carries its length in the low nibble of
     * the PCI byte, a first frame (`1x`) declares a twelve-bit total and consecutive
     * frames (`2x`) carry the rest in sequence. When the frames do not look segmented at
     * all the bytes are passed through, because reinterpreting an unrecognised PCI is a
     * worse failure than carrying one extra byte.
     */
    private fun assemble(source: String, frames: List<Frame>): List<EcuMessage> {
        if (frames.isEmpty()) return emptyList()
        val can = frames.first().can
        if (!can) return frames.map { EcuMessage(source, it.bytes, false) }

        val first = frames.first().bytes
        if (first.size >= 2 && (first[0] and 0xF0) == 0x10) {
            val total = ((first[0] and 0x0F) shl 8) or first[1]
            val out = ArrayList<Int>()
            out += first.drop(2)
            for (f in frames.drop(1)) {
                val b = f.bytes
                if (b.isNotEmpty() && (b[0] and 0xF0) == 0x20) out += b.drop(1) else out += b.toList()
            }
            val end = if (total in 1..out.size) total else out.size
            return listOf(EcuMessage(source, out.subList(0, end).toIntArray(), true))
        }

        // Not segmented: every frame from this responder is a message of its own.
        return frames.map { EcuMessage(source, single(it.bytes), true) }
    }

    /** Strip a single-frame PCI byte (`0x0N`, N = data length) when one is present. */
    private fun single(bytes: IntArray): IntArray {
        if (bytes.isEmpty()) return bytes
        val pci = bytes[0]
        if (pci in 1..7 && bytes.size > 1) {
            val end = minOf(1 + pci, bytes.size)
            return bytes.copyOfRange(1, end)
        }
        return bytes
    }

    private fun isHex(c: Char) = c in '0'..'9' || c in 'A'..'F' || c in 'a'..'f'
}
