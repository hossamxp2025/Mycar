package dev.mycaropen.obd.transport.android

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import dev.mycaropen.obd.transport.Transport
import dev.mycaropen.obd.transport.TransportException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/**
 * Classic Bluetooth, the way most ELM327 clones speak.
 *
 * Serial Port Profile over RFCOMM: a plain byte stream once the socket is up, which is why
 * this class is mostly about getting the socket up and very little about the protocol.
 *
 * The connect path has one wrinkle worth knowing. `createRfcommSocketToServiceRecord`
 * consults the device's SDP record, and a fair number of cheap adapters publish a record
 * that does not match what they actually serve. On those, the documented call fails while
 * a direct connection to RFCOMM channel 1 works. The fallback below uses a reflective call
 * to reach that channel; it is a known workaround, it is guarded, and it only runs after
 * the supported path has already failed.
 */
class BluetoothSppTransport(
    private val device: BluetoothDevice,
    private val adapter: BluetoothAdapter? = null,
) : Transport {

    override val name: String
        @SuppressLint("MissingPermission")
        get() = runCatching { device.name }.getOrNull() ?: device.address

    private var socket: BluetoothSocket? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null

    override val isOpen: Boolean get() = socket?.isConnected == true

    @SuppressLint("MissingPermission")
    override fun open() {
        if (isOpen) return

        // Discovery and a connection attempt fight over the same radio, and discovery
        // wins. Leaving it running is the most common cause of a connect that times out
        // for no apparent reason.
        runCatching { adapter?.cancelDiscovery() }

        val s = try {
            device.createRfcommSocketToServiceRecord(SPP_UUID)
        } catch (e: IOException) {
            throw TransportException("could not create an RFCOMM socket to $name", e)
        }

        try {
            s.connect()
        } catch (first: IOException) {
            runCatching { s.close() }
            val fallback = openChannelOne()
                ?: throw TransportException("could not connect to $name", first)
            attach(fallback)
            return
        }
        attach(s)
    }

    /** The reflective channel-1 route, for adapters whose SDP record cannot be trusted. */
    @SuppressLint("MissingPermission")
    private fun openChannelOne(): BluetoothSocket? = try {
        val method = device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
        val s = method.invoke(device, 1) as BluetoothSocket
        s.connect()
        s
    } catch (e: Exception) {
        null
    }

    private fun attach(s: BluetoothSocket) {
        socket = s
        input = s.inputStream
        output = s.outputStream
    }

    override fun write(bytes: ByteArray) {
        val out = output ?: throw TransportException("$name is not open")
        try {
            out.write(bytes)
            out.flush()
        } catch (e: IOException) {
            throw TransportException("write to $name failed", e)
        }
    }

    /**
     * Read whatever has arrived, waiting up to [timeoutMs].
     *
     * `BluetoothSocket` streams have no read timeout, so [available] is polled instead of
     * calling [InputStream.read], which would block past the deadline with no way back.
     * The sleep between polls is deliberately short: a long one would add latency to every
     * reply, and reply latency is what the gauges are made of.
     */
    override fun read(into: ByteArray, timeoutMs: Long): Int {
        val ins = input ?: throw TransportException("$name is not open")
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        try {
            while (true) {
                val available = ins.available()
                if (available > 0) return ins.read(into, 0, minOf(available, into.size))
                if (System.nanoTime() >= deadline) return 0
                Thread.sleep(POLL_MS)
            }
        } catch (e: IOException) {
            // The socket is gone. Report end of stream rather than an exception: the link
            // layer above already treats -1 as "this connection is finished".
            return -1
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            return 0
        }
    }

    override fun close() {
        runCatching { input?.close() }
        runCatching { output?.close() }
        runCatching { socket?.close() }
        input = null
        output = null
        socket = null
    }

    companion object {
        /** The well-known Serial Port Profile identifier. */
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

        private const val POLL_MS = 4L

        /**
         * Paired devices that look like an OBD adapter.
         *
         * Matching on the name is crude, and it is the only thing available before
         * connecting: SPP devices advertise nothing else useful. Anything not matched is
         * still connectable by hand — this list is a shortcut, not a gate.
         */
        @SuppressLint("MissingPermission")
        fun likelyAdapters(adapter: BluetoothAdapter): List<BluetoothDevice> =
            adapter.bondedDevices.orEmpty().filter { device ->
                val n = runCatching { device.name }.getOrNull()?.uppercase() ?: return@filter false
                NAME_HINTS.any { it in n }
            }

        private val NAME_HINTS = listOf("OBD", "ELM", "VLINK", "VGATE", "KONNWEI", "ICAR")
    }
}
