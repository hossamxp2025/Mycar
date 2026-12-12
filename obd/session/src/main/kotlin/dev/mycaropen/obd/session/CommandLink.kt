package dev.mycaropen.obd.session

/**
 * A link that carries one ELM327 command line to an adapter and brings back everything
 * the adapter printed in answer, prompt character included.
 *
 * This is the narrow waist between the radios and the protocol work. Whether the bytes
 * travelled over Bluetooth SPP, BLE GATT, USB serial or Wi-Fi is the implementation's
 * business; nothing above this interface is allowed to care.
 *
 * Implementations are expected to be safe to call from one thread at a time and to throw
 * rather than return a partial answer: a truncated reply read as data is how a wrong
 * number reaches a dashboard.
 */
interface CommandLink : AutoCloseable {

    /**
     * Send [command] and return the adapter's complete answer.
     *
     * The command is sent without a trailing carriage return — adding the line ending is
     * the link's job, because some transports frame writes themselves.
     *
     * @throws Exception when the link is closed, the adapter does not finish its answer
     *   in time, or the underlying transport fails
     */
    @Throws(Exception::class)
    fun exchange(command: String): String
}
