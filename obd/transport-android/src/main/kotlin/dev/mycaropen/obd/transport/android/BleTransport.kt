package dev.mycaropen.obd.transport.android

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import dev.mycaropen.obd.transport.Transport
import dev.mycaropen.obd.transport.TransportException
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Bluetooth Low Energy, which is what newer adapters and every iOS-compatible clone use.
 *
 * BLE is a poor fit for a serial protocol and the adapters paper over that with a
 * convention: one characteristic you write commands to, another that notifies you with the
 * answer. There is no standard for which UUIDs those are, so [PROFILES] lists the ones in
 * circulation and [open] takes the first the device actually has.
 *
 * Two consequences of BLE that this class has to absorb:
 *
 *  - **Everything is a callback.** The [Transport] interface above is blocking, so
 *    notifications land in a queue and [read] drains it. That inversion lives here rather
 *    than spreading into the link layer.
 *  - **The MTU is small.** Until it is negotiated upward, a notification carries twenty
 *    bytes, so replies arrive pre-chopped. [open] asks for a larger MTU and carries on
 *    regardless of the answer, because `ResponseAssembler` copes either way.
 */
class BleTransport(
    private val context: Context,
    private val device: BluetoothDevice,
    private val connectTimeoutMs: Long = 15_000,
) : Transport {

    /** One adapter family's pair of characteristics. */
    data class Profile(
        val label: String,
        val service: UUID,
        val write: UUID,
        val notify: UUID,
    )

    override val name: String
        @SuppressLint("MissingPermission")
        get() = runCatching { device.name }.getOrNull() ?: device.address

    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private val incoming = ArrayBlockingQueue<ByteArray>(256)
    private val leftovers = ArrayDeque<Byte>()

    @Volatile private var connected = false
    @Volatile private var failure: String? = null
    private var servicesReady = CountDownLatch(1)

    override val isOpen: Boolean get() = connected && writeChar != null

    private val callback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    connected = true
                    g.discoverServices()
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    connected = false
                    failure = "disconnected (status $status)"
                    servicesReady.countDown()
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                failure = "service discovery failed (status $status)"
                servicesReady.countDown()
                return
            }
            val match = PROFILES.firstNotNullOfOrNull { p -> g.getService(p.service)?.let { p to it } }
            if (match == null) {
                failure = "no known OBD service on $name"
                servicesReady.countDown()
                return
            }
            val (profile, service) = match
            if (!subscribe(g, service, profile)) {
                failure = "could not subscribe to ${profile.label}"
            }
            servicesReady.countDown()
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            c: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            incoming.offer(value)
        }

        @Deprecated("Replaced on API 33 by the overload that passes the value")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                c.value?.let { incoming.offer(it.copyOf()) }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun subscribe(
        g: BluetoothGatt,
        service: BluetoothGattService,
        profile: Profile,
    ): Boolean {
        writeChar = service.getCharacteristic(profile.write) ?: return false
        val notifyChar = service.getCharacteristic(profile.notify) ?: return false
        if (!g.setCharacteristicNotification(notifyChar, true)) return false

        // Turning notifications on locally is not enough: the peer only starts sending
        // once the Client Characteristic Configuration descriptor is written. Skipping
        // this is the classic reason a BLE adapter connects and then says nothing.
        val cccd = notifyChar.getDescriptor(CCCD) ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) ==
                BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            run {
                cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                g.writeDescriptor(cccd)
            }
        }
    }

    @SuppressLint("MissingPermission")
    override fun open() {
        if (isOpen) return
        servicesReady = CountDownLatch(1)
        failure = null

        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            ?: throw TransportException("could not start a GATT connection to $name")

        if (!servicesReady.await(connectTimeoutMs, TimeUnit.MILLISECONDS)) {
            close()
            throw TransportException("$name did not finish connecting in ${connectTimeoutMs}ms")
        }
        failure?.let { close(); throw TransportException("$name: $it") }
        if (writeChar == null) {
            close()
            throw TransportException("$name exposed no usable characteristic")
        }

        // Worth asking for, not worth failing over: the assembler rejoins fragments either
        // way, and a larger MTU only saves round trips.
        runCatching { gatt?.requestMtu(REQUESTED_MTU) }
    }

    @SuppressLint("MissingPermission")
    override fun write(bytes: ByteArray) {
        val g = gatt ?: throw TransportException("$name is not open")
        val c = writeChar ?: throw TransportException("$name is not open")
        val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(c, bytes, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) ==
                BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            run {
                c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                c.value = bytes
                g.writeCharacteristic(c)
            }
        }
        if (!ok) throw TransportException("write to $name was rejected")
    }

    override fun read(into: ByteArray, timeoutMs: Long): Int {
        if (!connected && leftovers.isEmpty() && incoming.isEmpty()) return -1

        if (leftovers.isEmpty()) {
            val chunk = try {
                incoming.poll(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return 0
            } ?: return 0
            for (b in chunk) leftovers.addLast(b)
        }

        var n = 0
        while (n < into.size && leftovers.isNotEmpty()) {
            into[n++] = leftovers.removeFirst()
        }
        return n
    }

    @SuppressLint("MissingPermission")
    override fun close() {
        runCatching { gatt?.disconnect() }
        runCatching { gatt?.close() }
        gatt = null
        writeChar = null
        connected = false
        incoming.clear()
        leftovers.clear()
    }

    companion object {
        /** Client Characteristic Configuration, the descriptor that enables notifications. */
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        private const val REQUESTED_MTU = 247

        private fun uuid(short: String): UUID =
            UUID.fromString("0000$short-0000-1000-8000-00805f9b34fb")

        /**
         * The service and characteristic pairs adapters actually use, in the order they
         * are tried.
         *
         * None of this is standardised. The list is the price of BLE adapters having no
         * agreed serial profile, and it grows by observation rather than by specification
         * — so an entry should only be added once a real device has been seen using it.
         */
        val PROFILES: List<Profile> = listOf(
            Profile("FFF0 (common clones)", uuid("fff0"), uuid("fff2"), uuid("fff1")),
            Profile("FFE0 (HM-10 modules)", uuid("ffe0"), uuid("ffe1"), uuid("ffe1")),
            Profile("18F0 (Vgate iCar)", uuid("18f0"), uuid("2af1"), uuid("2af0")),
            Profile(
                "Nordic UART",
                UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e"),
                UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e"),
                UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e"),
            ),
        )
    }
}
