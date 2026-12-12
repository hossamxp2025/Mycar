package dev.mycaropen.obd.session

import dev.mycaropen.obd.protocol.CommandPolicy
import dev.mycaropen.obd.protocol.Verdict
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One conversation with one ELM327-style adapter.
 *
 * The adapter is a line-oriented device with modes, which makes the order of the handshake
 * part of the contract rather than a detail:
 *
 *  * `ATZ` first, because an adapter may be left in any state by whatever used it last.
 *  * `ATE0` next: with echo on, every reply arrives with its own request glued to the
 *    front and the parser has to guess where one ends.
 *  * `ATH0`, so replies carry no header. Code that needs to tell responders apart turns
 *    headers on around its own reads and puts them back.
 *  * `ATL0` and `ATS1` are preferences, not requirements. Several clones reject them, and
 *    the frame parser copes either way, so a refusal is recorded and the session goes on.
 *  * `ATSP0` leaves protocol selection to the adapter. Forcing one is faster on reconnect
 *    but must never be the first attempt on an unknown car.
 *
 * Identification comes from `ATI` rather than the reset banner: some adapters print
 * nothing on reset, and `ATI` is the datasheet's answer to the question.
 *
 * Every command goes through [CommandPolicy] first. This class reads; it does not write.
 * Refusing at the one place every command passes through means a bug elsewhere cannot turn
 * into a write to a moving car.
 *
 * Not thread-safe beyond [ask], which is serialised: an adapter answers one command at a
 * time, and the `>` prompt is the only thing marking where one answer ends.
 */
class Elm(private val link: CommandLink) : AutoCloseable {

    private val closed = AtomicBoolean(false)

    @Volatile
    private var failed = false

    @Volatile
    private var identityText = ""

    private val warningList = Collections.synchronizedList(ArrayList<String>())

    /** False once the link has been closed or a command has failed on it. */
    val isOpen: Boolean get() = !closed.get() && !failed

    /** What the adapter called itself, or empty before [initialize]. */
    val identity: String get() = identityText

    /** Setup commands the adapter refused, as `command -> reply`, for the connection log. */
    val warnings: List<String> get() = ArrayList(warningList)

    /** [System.nanoTime] of the last reply received; 0 before the first one. */
    @Volatile
    var lastReplyNanos: Long = 0L
        private set

    /**
     * Send one command and return everything the adapter printed back, prompt included.
     *
     * A failure here ends the session: the link is closed and every later [ask] is
     * refused. A half-finished exchange leaves unread bytes in the adapter's buffer, and
     * those bytes would be read as the answer to the next command.
     */
    @Synchronized
    @Throws(Exception::class)
    fun ask(command: String): String {
        val verdict = CommandPolicy.judge(command)
        require(verdict is Verdict.Allowed) {
            "Refused: ${(verdict as Verdict.Denied).explain}"
        }
        check(isOpen) { "The adapter session has ended; reconnect" }
        try {
            val reply = link.exchange(command)
            lastReplyNanos = System.nanoTime()
            return reply
        } catch (e: Exception) {
            failed = true
            close()
            throw e
        }
    }

    /**
     * Run the handshake and return the adapter's identification string.
     *
     * @throws IllegalStateException when the adapter never identifies itself — it is
     *   either absent, or something that is not an ELM327 at the other end of the link
     */
    @Throws(Exception::class)
    fun initialize(): String {
        val banner = clean(ask("ATZ"))

        for (step in SETUP) {
            val reply = clean(ask(step.command))
            if (accepted(reply)) continue
            if (step.required) {
                failed = true
                close()
                throw IllegalStateException("The adapter refused ${step.command}: '$reply'")
            }
            warningList.add("${step.command} -> $reply")
        }

        var name = clean(ask("ATI"))
        if (!looksLikeIdentity(name) && looksLikeIdentity(banner)) name = banner
        if (!looksLikeIdentity(name)) {
            failed = true
            close()
            throw IllegalStateException("The adapter did not identify itself: '$name'")
        }
        identityText = name
        return name
    }

    override fun close() {
        if (closed.getAndSet(true)) return
        try {
            link.close()
        } catch (ignored: Exception) {
            // Closing is the end of the session either way; a radio that cannot be shut
            // down cleanly is not something the caller can act on.
        }
    }

    /** An empty reply counts: an adapter with echo already off prints nothing for `ATE0`. */
    private fun accepted(reply: String): Boolean =
        reply.equals("OK", ignoreCase = true) || reply.isEmpty()

    private fun looksLikeIdentity(text: String): Boolean {
        if (text.isEmpty()) return false
        val upper = text.uppercase()
        if (upper == "OK" || upper == "?") return false
        for (word in REFUSALS) if (upper.contains(word)) return false
        return text.any { it.isLetterOrDigit() }
    }

    /** Strip the prompt and the line breaks, leaving the words the adapter meant to say. */
    private fun clean(reply: String): String =
        reply.replace(">", " ").replace('\r', ' ').replace('\n', ' ').trim()

    private data class Step(val command: String, val required: Boolean)

    private companion object {
        val SETUP = listOf(
            Step("ATE0", required = true),
            Step("ATH0", required = true),
            Step("ATL0", required = false),
            Step("ATS1", required = false),
            Step("ATAT1", required = false),
            Step("ATSP0", required = true),
        )

        val REFUSALS = listOf("ERROR", "UNABLE", "NO DATA", "STOPPED", "BUS INIT")
    }
}
