package dev.mycaropen.obd.transport

import dev.mycaropen.sim.Elm327Sim

/** A clock the test moves by hand, shared between the link and the fake adapter. */
class VirtualClock(var now: Long = 0) {
    operator fun invoke(): Long = now
    fun advance(ms: Long) { now += ms }
}

/**
 * The simulator, wired up as a byte pipe.
 *
 * The point is not only to answer commands — [Elm327Sim] already does that — but to
 * answer them the way a real link does: late, in pieces, and sometimes not at all. Those
 * are the conditions that break a naive reader, and they are free to reproduce here.
 *
 * @param fragmentSize bytes per read. 20 reproduces a BLE notification, which cuts replies
 *   in the middle of a hex byte
 * @param latencyMs simulated time before the first byte of a reply is available
 * @param fragmentGapMs simulated time between fragments
 * @param deaf the adapter is present but never answers
 */
class SimTransport(
    private val sim: Elm327Sim,
    val clock: VirtualClock = VirtualClock(),
    private val fragmentSize: Int = Int.MAX_VALUE,
    private val latencyMs: Long = 0,
    private val fragmentGapMs: Long = 0,
    private val deaf: Boolean = false,
) : Transport {

    override val name = "simulated adapter"
    override var isOpen = false
        private set

    /** Set to make the next read report the far end as gone. */
    var endOfStream = false

    private var out: ByteArray? = null
    private var offset = 0
    private var availableAt = 0L

    /**
     * Everything written to the pipe, byte for byte including line endings, so a test can
     * assert what actually went on the wire rather than what was meant to.
     */
    val written = mutableListOf<String>()

    override fun open() {
        isOpen = true
    }

    override fun write(bytes: ByteArray) {
        if (!isOpen) throw TransportException("write to a closed transport")
        val raw = String(bytes, Charsets.US_ASCII)
        written += raw
        if (deaf) return
        out = sim.send(raw.trim()).toByteArray(Charsets.US_ASCII)
        offset = 0
        availableAt = clock.now + latencyMs
    }

    override fun read(into: ByteArray, timeoutMs: Long): Int {
        if (!isOpen) throw TransportException("read from a closed transport")
        if (endOfStream) return -1

        val pending = out
        if (pending == null) {
            // Nothing is coming. Burn the caller's patience rather than returning
            // instantly, or a polling loop would spin without the clock ever moving.
            clock.advance(timeoutMs)
            return 0
        }

        if (clock.now < availableAt) {
            clock.advance(minOf(timeoutMs, availableAt - clock.now))
            if (clock.now < availableAt) return 0
        }

        val n = minOf(fragmentSize, pending.size - offset, into.size)
        System.arraycopy(pending, offset, into, 0, n)
        offset += n
        clock.advance(fragmentGapMs)
        if (offset >= pending.size) {
            out = null
            offset = 0
        }
        return n
    }

    override fun close() {
        isOpen = false
    }
}
