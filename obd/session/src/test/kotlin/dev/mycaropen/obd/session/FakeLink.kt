package dev.mycaropen.obd.session

/**
 * A [CommandLink] that answers from a script instead of a radio.
 *
 * Replies are looked up by the exact command text. A command with no entry gets
 * [default], which stands for an adapter that printed nothing but its prompt. Every
 * command is recorded in [sent], in order, so a test can assert on the conversation and
 * not only on its result.
 *
 * A command may be scripted with several answers, through [sequence]: they are handed out
 * in order and the last one repeats. That is needed for the protocol search, where the
 * same `0100` is asked once per protocol and has to fail before it succeeds.
 */
class FakeLink(
    private val replies: Map<String, String> = emptyMap(),
    private val sequence: Map<String, List<String>> = emptyMap(),
    private val default: String = ">",
) : CommandLink {

    val sent = mutableListOf<String>()
    var closes = 0
        private set

    /** When set, the next [exchange] throws this instead of answering. */
    var failWith: Exception? = null

    private val used = mutableMapOf<String, Int>()

    override fun exchange(command: String): String {
        sent += command
        failWith?.let { throw it }
        sequence[command]?.let { answers ->
            val i = used.getOrDefault(command, 0)
            used[command] = i + 1
            return answers[minOf(i, answers.size - 1)]
        }
        return replies[command] ?: default
    }

    override fun close() {
        closes++
    }
}
