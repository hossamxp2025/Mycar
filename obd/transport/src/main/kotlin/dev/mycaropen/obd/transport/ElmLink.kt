package dev.mycaropen.obd.transport

import dev.mycaropen.obd.protocol.CommandPolicy
import dev.mycaropen.obd.protocol.ElmParser
import dev.mycaropen.obd.protocol.ElmReply
import dev.mycaropen.obd.protocol.ReplyStatus
import dev.mycaropen.obd.protocol.Verdict
import java.io.Closeable

/**
 * One command at a time, over a [Transport], with a deadline.
 *
 * Everything an OBD adapter does is a round trip: write a line, wait for the prompt. The
 * awkward parts are what happens when that does not go to plan, and they are all handled
 * here rather than being left to callers who will each handle them differently:
 *
 *  - a reply that arrives in fragments, which [ResponseAssembler] joins;
 *  - a reply that never arrives, which becomes [ReplyStatus.TIMEOUT] rather than a hang;
 *  - a reply from the *previous* command arriving late. This one matters most. If a read
 *    times out and the answer turns up a moment later, the next command will collect it
 *    and the value will be attributed to the wrong parameter — a wrong number on the
 *    dashboard, not a missing one. The buffer is therefore drained before every write.
 *
 * Commands are checked against [CommandPolicy] before they leave. That check lives here,
 * at the one point every byte passes through, so no caller can route around it.
 */
class ElmLink(
    private val transport: Transport,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val enforcePolicy: Boolean = true,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) : Closeable {

    private val assembler = ResponseAssembler()
    private val readBuffer = ByteArray(512)

    var commandsSent: Long = 0; private set
    var repliesReceived: Long = 0; private set
    var timeouts: Long = 0; private set
    var lastLatencyMs: Long = 0; private set

    /** True when the far end reported end of stream. The link is finished, not just slow. */
    var endOfStream: Boolean = false
        private set

    val isOpen: Boolean get() = transport.isOpen && !endOfStream

    /**
     * Send one command and wait for its reply.
     *
     * @throws CommandRefused if policy blocks it
     * @throws TransportException if the link fails
     */
    fun send(command: String, timeoutMs: Long = this.timeoutMs): ElmReply {
        if (enforcePolicy) {
            when (val v = CommandPolicy.judge(command)) {
                is Verdict.Denied -> throw CommandRefused(command, v.explain)
                Verdict.Allowed -> Unit
            }
        }

        drain()
        val started = clock()
        transport.write((command.trim() + "\r").toByteArray(Charsets.US_ASCII))
        commandsSent++

        val deadline = started + timeoutMs
        while (true) {
            val remaining = deadline - clock()
            if (remaining <= 0) break
            val n = transport.read(readBuffer, remaining)
            if (n < 0) {
                endOfStream = true
                lastLatencyMs = clock() - started
                return ElmReply(ReplyStatus.TIMEOUT, IntArray(0), assembler.pending())
            }
            if (n == 0) continue
            val reply = assembler.append(readBuffer, n)
            if (reply != null) {
                lastLatencyMs = clock() - started
                totalLatencyMs += lastLatencyMs
                repliesReceived++
                return ElmParser.parse(reply)
            }
        }

        timeouts++
        lastLatencyMs = clock() - started
        val partial = assembler.pending()
        // Whatever arrived was incomplete. Drop it: half a reply decoded as a whole one is
        // worse than no reply, and the rest of it must not contaminate the next command.
        assembler.reset()
        return ElmReply(ReplyStatus.TIMEOUT, IntArray(0), partial)
    }

    /**
     * Throw away anything the adapter has said that nobody asked for.
     *
     * @return how many bytes were discarded, which is worth logging: a link that keeps
     *   producing stray bytes is usually one command out of step.
     */
    fun drain(): Int {
        var discarded = assembler.pendingLength
        assembler.reset()
        while (true) {
            val n = transport.read(readBuffer, 0)
            if (n <= 0) break
            discarded += n
        }
        return discarded
    }

    private var totalLatencyMs: Long = 0

    /** Average round trip over the replies that arrived, or 0 before any did. */
    val averageLatencyMs: Long
        get() = if (repliesReceived == 0L) 0 else totalLatencyMs / repliesReceived

    override fun close() {
        transport.close()
    }

    companion object {
        /**
         * Four seconds.
         *
         * An ELM327 gives up on its own after about one second by default, so a reply
         * either arrives well inside this or is not coming. The margin covers a slow
         * K-line init and a Bluetooth link having a bad moment.
         */
        const val DEFAULT_TIMEOUT_MS = 4_000L
    }
}
