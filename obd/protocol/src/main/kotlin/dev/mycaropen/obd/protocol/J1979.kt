package dev.mycaropen.obd.protocol

/**
 * Service 01 parameters from SAE J1979.
 *
 * Every scaling rule here is the one the standard publishes. Where a parameter has a
 * documented "not available" encoding, the decoder returns `null` for it rather than a
 * plausible-looking number — a 0xFF oxygen sensor byte decoded naively reads as 1.275 V,
 * which is a believable value and therefore the worst kind of wrong.
 */
object J1979 {

    private fun a(d: IntArray) = d[0]
    private fun word(d: IntArray) = (d[0] shl 8) or d[1]

    // ── load, position and ratio parameters: A * 100 / 255 ──────────────────
    val ENGINE_LOAD = Pid(
        0x04, "vehicle.engineLoad", "Calculated engine load", "حمل المحرك",
        "%", 1, 0.0, 100.0, PollTier.LIVE,
    ) { a(it) * 100.0 / 255.0 }

    val THROTTLE = Pid(
        0x11, "vehicle.throttle", "Throttle position", "موضع الخانق",
        "%", 1, 0.0, 100.0, PollTier.LIVE,
    ) { a(it) * 100.0 / 255.0 }

    val COMMANDED_EGR = Pid(
        0x2C, "vehicle.egr", "Commanded EGR", "نظام تدوير العادم",
        "%", 1, 0.0, 100.0, PollTier.SLOW,
    ) { a(it) * 100.0 / 255.0 }

    val EVAP_PURGE = Pid(
        0x2E, "vehicle.evapPurge", "Commanded evaporative purge", "تطهير البخار",
        "%", 1, 0.0, 100.0, PollTier.SLOW,
    ) { a(it) * 100.0 / 255.0 }

    val FUEL_LEVEL = Pid(
        0x2F, "vehicle.fuelLevel", "Fuel tank level", "مستوى الوقود",
        "%", 1, 0.0, 100.0, PollTier.SLOW,
    ) { a(it) * 100.0 / 255.0 }

    // ── temperatures: A - 40 ────────────────────────────────────────────────
    val COOLANT_TEMP = Pid(
        0x05, "vehicle.coolantTemp", "Engine coolant temperature", "حرارة سائل التبريد",
        "°C", 1, -40.0, 215.0, PollTier.SLOW,
    ) { a(it) - 40.0 }

    val INTAKE_TEMP = Pid(
        0x0F, "vehicle.intakeTemp", "Intake air temperature", "حرارة هواء السحب",
        "°C", 1, -40.0, 215.0, PollTier.SLOW,
    ) { a(it) - 40.0 }

    val AMBIENT_TEMP = Pid(
        0x46, "vehicle.ambientTemp", "Ambient air temperature", "حرارة الجو",
        "°C", 1, -40.0, 215.0, PollTier.SLOW,
    ) { a(it) - 40.0 }

    val OIL_TEMP = Pid(
        0x5C, "vehicle.oilTemp", "Engine oil temperature", "حرارة الزيت",
        "°C", 1, -40.0, 210.0, PollTier.SLOW,
    ) { a(it) - 40.0 }

    // ── fuel trim: (A - 128) * 100 / 128 ────────────────────────────────────
    val SHORT_FUEL_TRIM_B1 = Pid(
        0x06, "vehicle.shortFuelTrimB1", "Short term fuel trim, bank 1", "تصحيح الوقود القصير B1",
        "%", 1, -100.0, 99.21875, PollTier.SLOW,
    ) { (a(it) - 128) * 100.0 / 128.0 }

    val LONG_FUEL_TRIM_B1 = Pid(
        0x07, "vehicle.longFuelTrimB1", "Long term fuel trim, bank 1", "تصحيح الوقود الطويل B1",
        "%", 1, -100.0, 99.21875, PollTier.SLOW,
    ) { (a(it) - 128) * 100.0 / 128.0 }

    // ── pressures ───────────────────────────────────────────────────────────
    val FUEL_PRESSURE = Pid(
        0x0A, "vehicle.fuelPressure", "Fuel pressure (gauge)", "ضغط الوقود",
        "kPa", 1, 0.0, 765.0, PollTier.SLOW,
    ) { a(it) * 3.0 }

    val INTAKE_PRESSURE = Pid(
        0x0B, "vehicle.intakePressure", "Intake manifold absolute pressure", "ضغط سحب الهواء",
        "kPa", 1, 0.0, 255.0, PollTier.LIVE,
    ) { a(it).toDouble() }

    val BAROMETRIC = Pid(
        0x33, "vehicle.barometric", "Barometric pressure", "الضغط الجوي",
        "kPa", 1, 0.0, 255.0, PollTier.RARE,
    ) { a(it).toDouble() }

    // ── the two the driver actually watches ─────────────────────────────────
    val RPM = Pid(
        0x0C, "vehicle.rpm", "Engine RPM", "دورة المحرك",
        "rpm", 2, 0.0, 16383.75, PollTier.LIVE,
    ) { word(it) / 4.0 }

    val SPEED = Pid(
        0x0D, "vehicle.speed", "Vehicle speed", "سرعة السيارة",
        "km/h", 1, 0.0, 255.0, PollTier.FAST,
    ) { a(it).toDouble() }

    // ── the rest ────────────────────────────────────────────────────────────
    val TIMING_ADVANCE = Pid(
        0x0E, "vehicle.timingAdvance", "Timing advance", "توقيت الإشعال",
        "°", 1, -64.0, 63.5, PollTier.SLOW,
    ) { a(it) / 2.0 - 64.0 }

    val MAF = Pid(
        0x10, "vehicle.maf", "Mass air flow rate", "تدفق الهواء",
        "g/s", 2, 0.0, 655.35, PollTier.LIVE,
    ) { word(it) / 100.0 }

    /**
     * Oxygen sensor voltage, bank 1 sensor 1.
     *
     * 0xFF in byte A is the standard's "sensor not used in fuel trim / not available"
     * encoding. Returning null for it is deliberate: see the class comment.
     */
    val O2_B1S1 = Pid(
        0x14, "vehicle.o2B1S1", "Oxygen sensor 1, bank 1", "حساس الأكسجين B1S1",
        "V", 2, 0.0, 1.275, PollTier.SLOW,
    ) { if (it[0] == 0xFF) null else it[0] / 200.0 }

    val O2_B1S2 = Pid(
        0x15, "vehicle.o2B1S2", "Oxygen sensor 2, bank 1", "حساس الأكسجين B1S2",
        "V", 2, 0.0, 1.275, PollTier.SLOW,
    ) { if (it[0] == 0xFF) null else it[0] / 200.0 }

    val RUN_TIME = Pid(
        0x1F, "vehicle.runTime", "Run time since engine start", "مدة التشغيل",
        "s", 2, 0.0, 65535.0, PollTier.RARE,
    ) { word(it).toDouble() }

    val DISTANCE_WITH_MIL = Pid(
        0x21, "vehicle.distanceWithMil", "Distance travelled with MIL on", "مسافة ولمبة العطل مضاءة",
        "km", 2, 0.0, 65535.0, PollTier.RARE,
    ) { word(it).toDouble() }

    val DISTANCE_SINCE_CLEAR = Pid(
        0x31, "vehicle.distanceSinceClear", "Distance since codes cleared", "المسافة منذ المسح",
        "km", 2, 0.0, 65535.0, PollTier.RARE,
    ) { word(it).toDouble() }

    val CONTROL_MODULE_VOLTAGE = Pid(
        0x42, "vehicle.voltage", "Control module voltage", "جهد وحدة التحكم",
        "V", 2, 0.0, 65.535, PollTier.SLOW,
    ) { word(it) / 1000.0 }

    val TIME_WITH_MIL = Pid(
        0x4D, "vehicle.timeWithMil", "Time run with MIL on", "مدة إضاءة لمبة العطل",
        "min", 2, 0.0, 65535.0, PollTier.RARE,
    ) { word(it).toDouble() }

    val TIME_SINCE_CLEAR = Pid(
        0x4E, "vehicle.timeSinceClear", "Time since codes cleared", "المدة منذ المسح",
        "min", 2, 0.0, 65535.0, PollTier.RARE,
    ) { word(it).toDouble() }

    val FUEL_RATE = Pid(
        0x5E, "vehicle.fuelRate", "Engine fuel rate", "معدل استهلاك الوقود",
        "L/h", 2, 0.0, 3276.75, PollTier.SLOW,
    ) { word(it) / 20.0 }

    /** Every parameter this module decodes. */
    val all: List<Pid> = listOf(
        ENGINE_LOAD, COOLANT_TEMP, SHORT_FUEL_TRIM_B1, LONG_FUEL_TRIM_B1,
        FUEL_PRESSURE, INTAKE_PRESSURE, RPM, SPEED, TIMING_ADVANCE, INTAKE_TEMP,
        MAF, THROTTLE, O2_B1S1, O2_B1S2, RUN_TIME, DISTANCE_WITH_MIL,
        COMMANDED_EGR, EVAP_PURGE, FUEL_LEVEL, DISTANCE_SINCE_CLEAR, BAROMETRIC,
        CONTROL_MODULE_VOLTAGE, AMBIENT_TEMP, TIME_WITH_MIL, TIME_SINCE_CLEAR,
        OIL_TEMP, FUEL_RATE,
    )

    private val byId: Map<Int, Pid> = all.associateBy { it.id }
    private val byKey: Map<String, Pid> = all.associateBy { it.key }

    operator fun get(id: Int): Pid? = byId[id]
    fun byKey(key: String): Pid? = byKey[key]

    /**
     * The handful of parameters worth asking for on every round.
     *
     * Keeping this list short is what lets the needle move smoothly on a slow bus:
     * everything else rides a slower rotation. Order is the order they go on the wire.
     */
    val core: List<Pid> = listOf(SPEED, RPM, COOLANT_TEMP, CONTROL_MODULE_VOLTAGE, FUEL_LEVEL)

    /**
     * Decode the bitmask returned by a "supported PIDs" request
     * (01 00, 01 20, 01 40 …) into the PID numbers the ECU claims to support.
     *
     * @param base the PID the request asked about: 0x00, 0x20, 0x40, 0x60 …
     * @param data the four mask bytes
     */
    fun supportedFrom(base: Int, data: IntArray): Set<Int> {
        if (data.size < 4) return emptySet()
        val mask = (data[0].toLong() shl 24) or (data[1].toLong() shl 16) or
            (data[2].toLong() shl 8) or data[3].toLong()
        val out = LinkedHashSet<Int>()
        for (bit in 0 until 32) {
            // bit 31 describes base+1, bit 0 describes base+32
            if ((mask shr (31 - bit)) and 1L == 1L) out += base + bit + 1
        }
        return out
    }
}
