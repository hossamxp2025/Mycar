package dev.mycaropen.obd.transport

import java.io.Closeable

/**
 * A byte pipe to an OBD adapter.
 *
 * Deliberately small, and deliberately not Android-aware. Bluetooth SPP, BLE and USB all
 * reduce to the same four operations once their setup is done, and keeping that reduction
 * here means the link logic above it — framing, timeouts, retries, the session handshake —
 * is ordinary Kotlin that runs in a unit test.
 *
 * Implementations are not required to be thread-safe. One link, one thread.
 */
interface Transport : Closeable {

    /** Something a human can read in a log or on a connection screen. */
    val name: String

    val isOpen: Boolean

    /** @throws TransportException if the adapter cannot be reached. */
    fun open()

    /** @throws TransportException on a write failure. */
    fun write(bytes: ByteArray)

    /**
     * Read whatever is available, waiting up to [timeoutMs].
     *
     * @return the number of bytes placed in [into], 0 if nothing arrived in time, or -1 if
     *   the far end is gone. Returning 0 is not an error: adapters go quiet between
     *   answers, and a caller that treats silence as failure will drop healthy links.
     */
    fun read(into: ByteArray, timeoutMs: Long): Int

    override fun close()
}

/** Any failure of the link itself, as opposed to the vehicle refusing a request. */
class TransportException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Raised when a command is blocked by [dev.mycaropen.obd.protocol.CommandPolicy]. */
class CommandRefused(val command: String, val explain: String) :
    Exception("refused: $command — $explain")
