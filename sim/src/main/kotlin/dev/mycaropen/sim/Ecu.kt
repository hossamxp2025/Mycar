package dev.mycaropen.sim

import dev.mycaropen.obd.protocol.Dtc
import dev.mycaropen.obd.protocol.Dtcs
import dev.mycaropen.obd.protocol.Protocol
import kotlin.math.roundToInt

/**
 * What one simulated ECU knows about itself.
 *
 * @param supported the service 01 parameters it answers; everything else gets NO DATA
 * @param storedDtcs confirmed codes, as five-character text
 * @param pendingDtcs codes seen once and not yet confirmed
 * @param vin seventeen characters, or null for an ECU that does not report one
 * @param protocol the link layer the adapter will settle on
 * @param responseHeader the CAN identifier it answers from
 * @param extendedDids manufacturer identifiers readable with service 22, raw value by DID
 */
data class EcuProfile(
    val supported: Set<Int> = DEFAULT_SUPPORTED,
    val storedDtcs: List<String> = emptyList(),
    val pendingDtcs: List<String> = emptyList(),
    val permanentDtcs: List<String> = emptyList(),
    val vin: String? = "1FAHP45S8L6133276",
    val protocol: Protocol = Protocol.ISO_15765_4_CAN_11_500,
    val responseHeader: String = "7E8",
    val extendedDids: Map<Int, Int> = emptyMap(),
) {
    val milOn: Boolean get() = storedDtcs.isNotEmpty()

    fun dtcBytes(codes: List<String>): IntArray {
        val out = ArrayList<Int>()
        out += codes.size
        for (c in codes) out += Dtcs.encode(c).toList()
        return out.toIntArray()
    }

    fun stored(): List<Dtc> = storedDtcs.map { Dtc(it, dev.mycaropen.obd.protocol.DtcKind.STORED) }

    companion object {
        /**
         * A parameter set typical of a mid-2010s petrol car.
         *
         * The support-range parameters 0x00, 0x20 and 0x40 are in the set because an ECU
         * reports them like any other: a tester walks the ranges by asking for each in turn.
         */
        val DEFAULT_SUPPORTED: Set<Int> = setOf(
            0x00, 0x01, 0x04, 0x05, 0x06, 0x07, 0x0A, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F,
            0x10, 0x11, 0x14, 0x1F,
            0x20, 0x21, 0x2F, 0x31, 0x33,
            0x40, 0x42, 0x46, 0x4D, 0x5C, 0x5E,
        )

        /** A car with a misfire and a lazy catalyst, for exercising the fault screens. */
        val WITH_FAULTS = EcuProfile(
            storedDtcs = listOf("P0301", "P0420"),
            pendingDtcs = listOf("P0171"),
        )

        /** An older ECU on a slow K-line bus with a thin parameter set. */
        val MINIMAL = EcuProfile(
            supported = setOf(0x00, 0x01, 0x05, 0x0C, 0x0D, 0x11),
            vin = null,
            protocol = Protocol.ISO_9141_2,
        )
    }
}

/**
 * Turns modelled quantities back into the bytes an ECU would put on the bus.
 *
 * This is the inverse of the decoders in `:obd:protocol`, written independently from the
 * same published scaling rules. Where a rule quantises — speed to whole km/h, coolant to
 * whole degrees — the loss happens here, exactly as it does in a real car.
 */
object PidEncoder {

    /** Data bytes for [pid], or null if this simulator does not model it. */
    fun encode(pid: Int, s: VehicleState, ecu: EcuProfile): IntArray? = when (pid) {
        0x00 -> mask(0x00, ecu.supported)
        0x01 -> monitorStatus(ecu)
        0x04 -> one(pct(s.engineLoadPct))
        0x05 -> one(temp(s.coolantC))
        0x06 -> one(trim(s.shortTrimPct))
        0x07 -> one(trim(s.longTrimPct))
        0x0A -> one((s.fuelPressureKpa / 3.0).roundToInt())
        0x0B -> one(s.intakePressureKpa.roundToInt())
        0x0C -> two((s.rpm * 4).roundToInt())
        0x0D -> one(s.speedKmh.roundToInt())
        0x0E -> one(((s.timingAdvanceDeg + 64.0) * 2).roundToInt())
        0x0F -> one(temp(s.intakeC))
        0x10 -> two((s.mafGs * 100).roundToInt())
        0x11 -> one(pct(s.throttlePct))
        0x14 -> intArrayOf(clamp((s.o2Volts * 200).roundToInt(), 0, 254), 0xFF)
        0x1F -> two(s.runTimeS)
        0x20 -> mask(0x20, ecu.supported)
        0x21 -> two(s.distanceWithMilKm.roundToInt())
        0x2F -> one(pct(s.fuelLevelPct))
        0x31 -> two(s.distanceSinceClearKm.roundToInt())
        0x33 -> one(s.barometricKpa.roundToInt())
        0x40 -> mask(0x40, ecu.supported)
        0x42 -> two((s.voltage * 1000).roundToInt())
        0x46 -> one(temp(s.ambientC))
        0x4D -> two(0)
        0x5C -> one(temp(s.oilTempC))
        0x5E -> two((s.fuelRateLph * 20).roundToInt())
        else -> null
    }

    /**
     * The four-byte "parameters supported" bitmask for the range starting at [base].
     *
     * Bit 31 of the mask stands for `base + 1` and bit 0 for `base + 32`, which is the
     * ordering the standard specifies and the easiest place in all of OBD-II to be off
     * by one.
     */
    fun mask(base: Int, supported: Set<Int>): IntArray {
        var m = 0L
        for (i in 1..32) if (base + i in supported) m = m or (1L shl (32 - i))
        return intArrayOf(
            ((m shr 24) and 0xFF).toInt(),
            ((m shr 16) and 0xFF).toInt(),
            ((m shr 8) and 0xFF).toInt(),
            (m and 0xFF).toInt(),
        )
    }

    /** PID 0x01: lamp state and confirmed-code count in byte A, monitor status after it. */
    private fun monitorStatus(ecu: EcuProfile): IntArray {
        val a = (if (ecu.milOn) 0x80 else 0x00) or ecu.storedDtcs.size.coerceAtMost(0x7F)
        return intArrayOf(a, 0x07, 0xE5, 0x00)
    }

    private fun one(v: Int) = intArrayOf(clamp(v, 0, 255))
    private fun two(v: Int): IntArray {
        val c = clamp(v, 0, 0xFFFF)
        return intArrayOf((c shr 8) and 0xFF, c and 0xFF)
    }

    private fun pct(v: Double) = clamp((v * 255.0 / 100.0).roundToInt(), 0, 255)
    private fun temp(c: Double) = clamp((c + 40.0).roundToInt(), 0, 255)
    private fun trim(p: Double) = clamp((p * 128.0 / 100.0 + 128.0).roundToInt(), 0, 255)

    private fun clamp(v: Int, lo: Int, hi: Int) = if (v < lo) lo else if (v > hi) hi else v
}
