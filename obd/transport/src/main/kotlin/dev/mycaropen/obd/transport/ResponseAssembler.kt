package dev.mycaropen.obd.transport

/**
 * Turns a stream of bytes into complete adapter replies.
 *
 * An adapter's answer does not arrive in one piece. Over Bluetooth SPP it typically comes
 * in two or three fragments; over BLE it is cut into twenty-byte notifications, which
 * splits even a short reply mid-number. The only reliable end marker is the `>` prompt the
 * adapter prints when it is ready for the next command.
 *
 * So this buffers until it sees that prompt, and nothing else. It does not interpret the
 * contents - that is the parser's job - and it does not assume a reply fits in one read.
 *
 * @param maxBytes safety limit. An adapter stuck in a loop can emit without end, and a
 *   buffer that grows without a ceiling turns a bad connection into a crash.
 */
class ResponseAssembler(private val maxBytes: Int = 8192) {

    private val buffer = StringBuilder()

    /** True when the buffer was discarded because it passed [maxBytes]. */
    var overflowed: Boolean = false
        private set

    /**
     * True while bytes are being thrown away waiting for the next prompt.
     *
     * After an overflow the buffer holds the tail of something already too long to be a
     * reply. Keeping it would only guarantee the next overflow, and joining it to whatever
     * comes next could produce a frame that parses - a wrong reading rather than a missing
     * one. So everything is dropped until the adapter prints a prompt, which is the one
     * point where it is known to be between answers.
     */
    var resyncing: Boolean = false
        private set

    /** Bytes buffered but not yet terminated by a prompt. */
    val pendingLength: Int get() = buffer.length

    /**
     * Feed [count] bytes from [bytes].
     *
     * @return the complete reply, prompt included, or null if it has not arrived yet.
     *   If more than one reply is buffered, the first is returned and the rest stays.
     */
    fun append(bytes: ByteArray, count: Int = bytes.size): String? {
        for (i in 0 until count) {
            val c = bytes[i].toInt().toChar()
            // Nulls appear on some clones when the link is noisy. They carry no meaning
            // and would otherwise end up inside a hex token.
            if (c == NUL) continue
            if (resyncing) {
                if (c == PROMPT) resyncing = false
                continue
            }
            buffer.append(c)
            if (buffer.length > maxBytes) {
                buffer.setLength(0)
                overflowed = true
                resyncing = true
            }
        }
        return take()
    }

    /** The first complete reply in the buffer, removing it, or null. */
    fun take(): String? {
        val end = buffer.indexOf(PROMPT.toString())
        if (end < 0) return null
        val reply = buffer.substring(0, end + 1)
        buffer.delete(0, end + 1)
        return reply
    }

    /** Whatever is buffered, without waiting for a prompt. For timeout diagnostics. */
    fun pending(): String = buffer.toString()

    /** Throw away anything buffered. Call before a new command. */
    fun reset() {
        buffer.setLength(0)
        overflowed = false
        resyncing = false
    }

    private companion object {
        /** The character an ELM327 prints when it is ready for the next command. */
        const val PROMPT = '>'
        val NUL = 0.toChar()
    }
}
