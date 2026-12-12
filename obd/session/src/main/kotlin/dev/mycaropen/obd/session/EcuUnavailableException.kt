package dev.mycaropen.obd.session

import dev.mycaropen.obd.protocol.ReplyStatus

/**
 * No control unit answered, on any protocol the adapter was asked to try.
 *
 * Distinct from a transport failure on purpose. The adapter is present and talking; it
 * is the vehicle that is not. The usual causes are the ignition being off, the adapter
 * sitting in a socket that is not powered, or a bus this adapter cannot reach — none of
 * which are reasons to drop the connection and reconnect.
 *
 * @param lastStatus how the final attempt ended, for the message shown to the driver
 */
class EcuUnavailableException(
    val lastStatus: ReplyStatus,
) : IllegalStateException("No control unit answered (last status: $lastStatus)")
