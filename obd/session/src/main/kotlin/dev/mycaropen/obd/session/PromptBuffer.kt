package dev.mycaropen.obd.session

/**
 * Collects bytes arriving from an ELM327-style adapter until one complete answer is in
 * hand.
 *
 * The adapter has no framing of its own. It prints its answer and then a `>` prompt to
 * say it is ready for the next command, so the prompt is the only end-of-message marker
 * there is. A reader that returns as soon as any bytes arrive will cut a multi-line
 * answer in half and read the first line as the whole reply; feeding everything through
 * this buffer is what prevents that.
 *
 * Not thread-safe: one buffer belongs to one exchange on one thread.
 *
 * @param maximum how much text may pile up before the buffer gives up waiting for a
 *   prompt. An ELM327 answer is small; passing this size means the adapter is printing
 *   something that is not an answer, and an unbounded buffer would grow until the
 *   process died. The text collected so far is handed back instead, for the parser above
 *   to reject on its own terms.
 */
class PromptBuffer @JvmOverloads constructor(
    private val maximum: Int = DEFAULT_MAXIMUM,
) {

    private val text = StringBuilder()
    private var finished = false

    /**
     * Add [count] bytes from [bytes] and return the complete answer if this completed
     * one, otherwise null.
     *
     * The returned text includes the `>` prompt, which is what the callers already strip
     * or ignore. Everything the adapter sent after that prompt is discarded rather than
     * carried into the next answer: it belongs to no request this buffer saw, and
     * attributing it to the next one would put a stale reading on screen.
     */
    fun feed(bytes: ByteArray, count: Int): String? {
        if (finished) return null
        val n = count.coerceIn(0, bytes.size)
        for (i in 0 until n) {
            // The adapter speaks 7-bit ASCII. Masking keeps a line-noise byte from
            // becoming a multi-byte character that no longer matches the prompt.
            val c = (bytes[i].toInt() and 0x7F).toChar()
            text.append(c)
            if (c == PROMPT) {
                finished = true
                return text.toString()
            }
        }
        if (text.length >= maximum) {
            finished = true
            return text.toString()
        }
        return null
    }

    /** Everything collected so far, whether or not a prompt has arrived. */
    fun pending(): String = text.toString()

    /** True once [feed] has returned an answer; further feeds return null. */
    fun isFinished(): Boolean = finished

    companion object {
        /** The character an ELM327 prints when it is ready for the next command. */
        private const val PROMPT = '>'

        /** Generous next to any real answer, small next to a runaway. */
        const val DEFAULT_MAXIMUM = 8192
    }
}
