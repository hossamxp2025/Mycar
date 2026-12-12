package dev.mycaropen.sim

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * A plausible petrol car, advanced in steps.
 *
 * This is not a physics engine and does not pretend to be. It is calibrated to one
 * question: does a dashboard built against it behave the way it would in a real car? That
 * means the numbers must move at believable rates, stay inside believable ranges, and
 * relate to each other — coolant that climbs after a cold start, revs that drop when a gear
 * goes up, load that rises on acceleration.
 *
 * Everything is deterministic given a seed, so a failing test can be replayed exactly.
 *
 * @param profile what the driver is asking for
 * @param ambientC outside air temperature
 * @param startCoolantC coolant at key-on; set it to [ambientC] for a cold start
 * @param seed fixes the small jitter that keeps readings from looking synthetic
 */
class VehicleState(
    private val profile: DriveProfile = DriveProfile.IDLE,
    val ambientC: Double = 22.0,
    startCoolantC: Double = 22.0,
    seed: Int = 1,
) {
    private val random = Random(seed)

    /** Milliseconds since the engine started. */
    var elapsedMs: Long = 0
        private set

    var speedKmh: Double = 0.0; private set
    var rpm: Double = IDLE_RPM; private set
    var coolantC: Double = startCoolantC; private set
    var oilTempC: Double = startCoolantC; private set
    var intakeC: Double = ambientC; private set
    var throttlePct: Double = 0.0; private set
    var engineLoadPct: Double = 18.0; private set
    var fuelLevelPct: Double = 62.0; private set
    var mafGs: Double = 2.5; private set
    var voltage: Double = 14.1; private set
    var intakePressureKpa: Double = 35.0; private set
    var timingAdvanceDeg: Double = 10.0; private set
    var shortTrimPct: Double = 0.0; private set
    var longTrimPct: Double = 2.3; private set
    var distanceSinceClearKm: Double = 1_284.0; private set
    var distanceWithMilKm: Double = 0.0; private set

    /** Metres travelled, kept at full precision so slow drift does not accumulate error. */
    private var distanceM: Double = 0.0

    val runTimeS: Int get() = (elapsedMs / 1000).toInt()
    val barometricKpa: Double = 101.0
    val fuelPressureKpa: Double = 315.0

    /** Oxygen sensor voltage, which swings about stoichiometric a few times a second. */
    val o2Volts: Double
        get() = 0.45 + 0.35 * sin(elapsedMs / 180.0)

    /**
     * Advance the model by [dtMs] milliseconds.
     *
     * Call it in small steps. One large step produces the same end state for speed and
     * temperature, but the oxygen sensor and the jitter are sampled per call, so a dashboard
     * driven by one-second jumps will look coarser than a real one.
     */
    fun advance(dtMs: Long) {
        require(dtMs >= 0) { "time does not run backwards" }
        if (dtMs == 0L) return
        elapsedMs += dtMs
        val dt = dtMs / 1000.0

        // ── speed: approach the driver's target at believable rates ─────────
        val target = profile.targetSpeedKmh(elapsedMs).coerceIn(0.0, 250.0)
        val delta = target - speedKmh
        val rate = if (delta > 0) ACCEL_KMH_PER_S else BRAKE_KMH_PER_S
        val step = min(abs(delta), rate * dt)
        val accelerating = delta > 0.05
        speedKmh = (speedKmh + if (delta > 0) step else -step).coerceAtLeast(0.0)
        distanceM += speedKmh / 3.6 * dt

        // ── revs: idle when stopped, otherwise gear ratio times road speed ──
        rpm = if (speedKmh < 2.0) {
            IDLE_RPM + random.nextDouble(-25.0, 25.0)
        } else {
            (speedKmh * gearRatio(speedKmh)).coerceIn(700.0, 6_500.0)
        }

        // ── the driver's foot ───────────────────────────────────────────────
        throttlePct = when {
            speedKmh < 1.0 -> 0.0
            accelerating -> (14.0 + abs(delta) * 1.6).coerceAtMost(92.0)
            delta < -0.05 -> 0.0
            else -> (8.0 + speedKmh * 0.22).coerceAtMost(45.0)
        }

        // Load tracks throttle but never reaches zero: the engine still turns itself over.
        engineLoadPct = (12.0 + throttlePct * 0.72 + random.nextDouble(-1.0, 1.0))
            .coerceIn(0.0, 100.0)

        // ── temperatures ────────────────────────────────────────────────────
        // Coolant climbs towards the thermostat setting, fast at first then slower.
        coolantC += (THERMOSTAT_C - coolantC) * (1.0 - Math.exp(-dt / COOLANT_TAU_S))
        // Oil lags the coolant, which is why it is worth showing separately.
        oilTempC += (coolantC - oilTempC) * (1.0 - Math.exp(-dt / OIL_TAU_S))
        // Intake air sits above ambient under the bonnet, more so when stationary.
        intakeC = ambientC + 14.0 - min(10.0, speedKmh / 12.0)

        // ── air and fuel ────────────────────────────────────────────────────
        mafGs = (rpm / 1000.0) * (engineLoadPct / 100.0) * 11.0 + 1.6
        intakePressureKpa = (28.0 + throttlePct * 0.68).coerceIn(15.0, 101.0)
        timingAdvanceDeg = (6.0 + (rpm - 800.0) / 180.0).coerceIn(-8.0, 42.0)
        shortTrimPct = (sin(elapsedMs / 900.0) * 4.0).coerceIn(-25.0, 25.0)

        // Consumption: idling burns fuel too, which is the point of showing a fuel rate.
        val litres = (0.00022 + mafGs * 0.0000165) * dt
        fuelLevelPct = max(0.0, fuelLevelPct - litres / TANK_LITRES * 100.0)

        // ── electrical ──────────────────────────────────────────────────────
        voltage = if (rpm > 500) 14.0 + random.nextDouble(-0.2, 0.3) else 12.4

        distanceSinceClearKm = 1_284.0 + distanceM / 1_000.0
    }

    /** Litres per hour, derived from air mass at a nominal air-fuel ratio. */
    val fuelRateLph: Double
        get() = (mafGs * 3600.0) / (STOICH_AFR * PETROL_G_PER_L)

    /**
     * Which gear the car would be in, expressed as rpm per km/h.
     *
     * A real gearbox shifts on load and throttle as well as speed; this shifts on speed
     * alone, which is enough to make the tachometer fall when it should.
     */
    private fun gearRatio(kmh: Double): Double = when {
        kmh < 20 -> 78.0
        kmh < 38 -> 48.0
        kmh < 60 -> 34.0
        kmh < 90 -> 26.0
        else -> 21.0
    }

    /** Total distance travelled this run, in kilometres. */
    val tripKm: Double get() = distanceM / 1_000.0

    /** Snapshot of every modelled quantity, for logging and for test failure messages. */
    fun describe(): String = buildString {
        append("t=").append(runTimeS).append("s ")
        append("v=").append(speedKmh.roundToInt()).append("km/h ")
        append("rpm=").append(rpm.roundToInt()).append(' ')
        append("cool=").append(coolantC.roundToInt()).append("C ")
        append("thr=").append(throttlePct.roundToInt()).append('%')
    }

    private companion object {
        const val IDLE_RPM = 760.0
        const val THERMOSTAT_C = 90.0
        const val COOLANT_TAU_S = 110.0
        const val OIL_TAU_S = 260.0
        const val ACCEL_KMH_PER_S = 9.0
        const val BRAKE_KMH_PER_S = 14.0
        const val TANK_LITRES = 52.0

        /** Stoichiometric air-fuel ratio for petrol, by mass. */
        const val STOICH_AFR = 14.7

        /** Density of petrol, grams per litre. */
        const val PETROL_G_PER_L = 745.0
    }
}
