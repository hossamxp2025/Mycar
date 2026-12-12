package dev.mycaropen.obd.transport.android

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import dev.mycaropen.obd.transport.Transport
import dev.mycaropen.obd.transport.TransportException

/**
 * A wired adapter, over the USB host port.
 *
 * Wired adapters are the most reliable of the three — no pairing, no radio, no dropped
 * notifications — and the least convenient, which is why they turn up in permanent head
 * unit installations rather than in a glovebox.
 *
 * Almost all of them put a USB-to-serial bridge in front of the ELM327, and the bridge has
 * to be configured before any bytes flow: baud rate, framing, flow control. Those are
 * vendor control transfers, not standard USB, so each chip family needs its own opening
 * sequence. [SerialChip] holds the ones supported here.
 */
class UsbSerialTransport(
    private val manager: UsbManager,
    private val device: UsbDevice,
    private val baud: Int = DEFAULT_BAUD,
) : Transport {

    override val name: String
        get() = device.productName ?: "USB %04X:%04X".format(device.vendorId, device.productId)

    private var connection: UsbDeviceConnection? = null
    private var iface: UsbInterface? = null
    private var readEndpoint: UsbEndpoint? = null
    private var writeEndpoint: UsbEndpoint? = null

    override val isOpen: Boolean get() = connection != null && writeEndpoint != null

    override fun open() {
        if (isOpen) return

        val chip = SerialChip.forDevice(device)
            ?: throw TransportException("$name is not a serial bridge this build knows")

        if (!manager.hasPermission(device)) {
            // Permission is an Activity-level dance with a PendingIntent. Failing clearly
            // here is better than opening a dialog from inside a transport.
            throw TransportException("no USB permission for $name — request it first")
        }

        val conn = manager.openDevice(device)
            ?: throw TransportException("could not open $name")

        val (candidate, read, write) = findBulkEndpoints(device)
            ?: run {
                conn.close()
                throw TransportException("$name has no bulk endpoint pair")
            }

        if (!conn.claimInterface(candidate, true)) {
            conn.close()
            throw TransportException("another driver already holds $name")
        }

        try {
            chip.configure(conn, baud)
        } catch (e: Exception) {
            conn.releaseInterface(candidate)
            conn.close()
            throw TransportException("could not configure ${chip.label} on $name", e)
        }

        connection = conn
        iface = candidate
        readEndpoint = read
        writeEndpoint = write
    }

    private fun findBulkEndpoints(d: UsbDevice): Triple<UsbInterface, UsbEndpoint, UsbEndpoint>? {
        for (i in 0 until d.interfaceCount) {
            val candidate = d.getInterface(i)
            var read: UsbEndpoint? = null
            var write: UsbEndpoint? = null
            for (e in 0 until candidate.endpointCount) {
                val ep = candidate.getEndpoint(e)
                if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                if (ep.direction == UsbConstants.USB_DIR_IN) read = read ?: ep
                else write = write ?: ep
            }
            if (read != null && write != null) return Triple(candidate, read, write)
        }
        return null
    }

    override fun write(bytes: ByteArray) {
        val conn = connection ?: throw TransportException("$name is not open")
        val ep = writeEndpoint ?: throw TransportException("$name is not open")
        val sent = conn.bulkTransfer(ep, bytes, bytes.size, WRITE_TIMEOUT_MS)
        if (sent < 0) throw TransportException("write to $name failed")
    }

    override fun read(into: ByteArray, timeoutMs: Long): Int {
        val conn = connection ?: throw TransportException("$name is not open")
        val ep = readEndpoint ?: throw TransportException("$name is not open")
        // bulkTransfer returns -1 on timeout as well as on failure, so a timeout cannot be
        // told apart from an error here. Reported as 0 — no data — because treating a
        // quiet moment as a dead link would drop a working adapter between replies.
        val n = conn.bulkTransfer(ep, into, into.size, timeoutMs.toInt().coerceAtLeast(1))
        return if (n < 0) 0 else n
    }

    override fun close() {
        val conn = connection
        val i = iface
        if (conn != null && i != null) runCatching { conn.releaseInterface(i) }
        runCatching { conn?.close() }
        connection = null
        iface = null
        readEndpoint = null
        writeEndpoint = null
    }

    /**
     * The USB-to-serial bridges this build can configure.
     *
     * Each entry is a vendor and product identifier plus the control transfers that put
     * the chip into 8N1 at the requested baud rate.
     */
    enum class SerialChip(val label: String, val vendorId: Int, val productIds: Set<Int>) {

        /** WCH CH340/CH341. By far the most common chip in cheap wired adapters. */
        CH340("CH340", 0x1A86, setOf(0x7523, 0x5523, 0x7522)) {
            override fun configure(conn: UsbDeviceConnection, baud: Int) {
                // The register values below come from the chip's published programming
                // notes: a divisor pair for the baud rate, then 8 data bits, no parity,
                // one stop bit.
                val (prescaler, divisor) = ch340Divisor(baud)
                control(conn, CH340_SERIAL_INIT, 0x0000, 0x0000)
                control(conn, CH340_WRITE_REG, 0x1312, (divisor shl 8) or prescaler)
                control(conn, CH340_WRITE_REG, 0x2518, CH340_LCR_8N1)
                control(conn, CH340_MODEM_CTRL, CH340_DTR_RTS, 0x0000)
            }
        },

        /** Silicon Labs CP2102, used by some better-built adapters. */
        CP210X("CP210x", 0x10C4, setOf(0xEA60, 0xEA70)) {
            override fun configure(conn: UsbDeviceConnection, baud: Int) {
                control(conn, CP210X_IFC_ENABLE, 0x0001, 0x0000)
                // The CP210x takes the baud rate as a little-endian 32-bit value in the
                // data stage rather than packed into the setup packet.
                val rate = byteArrayOf(
                    (baud and 0xFF).toByte(),
                    ((baud shr 8) and 0xFF).toByte(),
                    ((baud shr 16) and 0xFF).toByte(),
                    ((baud shr 24) and 0xFF).toByte(),
                )
                conn.controlTransfer(
                    VENDOR_OUT, CP210X_SET_BAUDRATE, 0, 0, rate, rate.size, CONTROL_TIMEOUT_MS,
                )
                control(conn, CP210X_SET_LINE_CTL, CP210X_LINE_8N1, 0x0000)
                control(conn, CP210X_SET_MHS, CP210X_DTR_RTS, 0x0000)
            }
        },
        ;

        abstract fun configure(conn: UsbDeviceConnection, baud: Int)

        protected fun control(conn: UsbDeviceConnection, request: Int, value: Int, index: Int) {
            val r = conn.controlTransfer(VENDOR_OUT, request, value, index, null, 0, CONTROL_TIMEOUT_MS)
            require(r >= 0) { "control transfer 0x%02X failed on %s".format(request, label) }
        }

        companion object {
            fun forDevice(d: UsbDevice): SerialChip? =
                entries.firstOrNull { it.vendorId == d.vendorId && d.productId in it.productIds }

            /** True if this build can drive the device without a third-party driver. */
            fun isSupported(d: UsbDevice): Boolean = forDevice(d) != null

            private const val VENDOR_OUT = 0x40
            private const val CONTROL_TIMEOUT_MS = 2_000

            private const val CH340_SERIAL_INIT = 0xA1
            private const val CH340_WRITE_REG = 0x9A
            private const val CH340_MODEM_CTRL = 0xA4
            private const val CH340_LCR_8N1 = 0x00C3
            private const val CH340_DTR_RTS = 0x009F

            private const val CP210X_IFC_ENABLE = 0x00
            private const val CP210X_SET_BAUDRATE = 0x1E
            private const val CP210X_SET_LINE_CTL = 0x03
            private const val CP210X_SET_MHS = 0x07
            private const val CP210X_LINE_8N1 = 0x0800
            private const val CP210X_DTR_RTS = 0x0303

            /**
             * The CH340's baud divisor.
             *
             * Only the standard rates are tabulated. An adapter asking for something else
             * is almost certainly a mistake in configuration, so it is rejected rather
             * than approximated — a wrong baud rate produces garbage that looks like a
             * broken adapter.
             */
            fun ch340Divisor(baud: Int): Pair<Int, Int> = when (baud) {
                9_600 -> 0xB2 to 0x13
                19_200 -> 0xB2 to 0x0D
                38_400 -> 0xB2 to 0x06
                57_600 -> 0xB3 to 0x40
                115_200 -> 0xB3 to 0x60
                else -> throw IllegalArgumentException("unsupported CH340 baud rate: $baud")
            }
        }
    }

    companion object {
        /**
         * 38400 baud.
         *
         * The rate an ELM327 and its clones come up in. A wired adapter can usually be
         * told to go faster afterwards, but the first exchange has to happen here.
         */
        const val DEFAULT_BAUD = 38_400

        private const val WRITE_TIMEOUT_MS = 2_000

        /** Attached devices this build can drive. */
        fun candidates(manager: UsbManager): List<UsbDevice> =
            manager.deviceList.values.filter { SerialChip.isSupported(it) }
    }
}
