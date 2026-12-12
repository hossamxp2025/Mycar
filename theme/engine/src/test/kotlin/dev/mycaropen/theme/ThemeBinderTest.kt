package dev.mycaropen.theme

import dev.mycaropen.obd.protocol.Dtc
import dev.mycaropen.obd.protocol.DtcKind
import dev.mycaropen.obd.protocol.PollTier
import dev.mycaropen.obd.protocol.Reading
import dev.mycaropen.obd.protocol.VehicleSnapshot
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ThemeBinderTest {

    private val theme = Fixtures.loaded()
    private val viewport = Viewport(1440.0, 810.0)
    private val now = 1_000_000L

    private fun reading(
        key: String,
        value: Double,
        at: Long = now,
        tier: PollTier = PollTier.FAST,
        freshForMs: Long = 2_000,
    ) = Reading(key, value, "", at, tier, freshForMs)

    private fun snapshot(vararg readings: Reading, dtcs: List<Dtc> = emptyList()) =
        VehicleSnapshot(
            readings = readings.associateBy { it.key },
            dtcs = dtcs,
            connectedSince = now - 60_000,
        )

    // ── the rule that matters ───────────────────────────────────────────────

    @Test
    fun `a missing value renders as a placeholder, never as zero`() {
        // A dashboard showing 0 km/h because the PID timed out is not a blank gauge, it is
        // a lie, and the driver cannot tell the two apart.
        val f = ThemeBinder.bind(theme, viewport, VehicleSnapshot.EMPTY, now)
        val speed = f.values.getValue("speed-arc")
        assertNull(speed.value)
        assertEquals(ThemeBinder.NO_VALUE, speed.text)
        assertFalse(speed.hasValue)
        assertNull(speed.fraction(0.0, 240.0))
    }

    @Test
    fun `an expired reading reports stale, and a never-read key does not`() {
        // These are different states: one means the link worked and has gone quiet, the
        // other that this sensor was never answered at all.
        val expired = ThemeBinder.bind(
            theme, viewport,
            snapshot(reading("vehicle.speed", 88.0, at = now - 10_000, freshForMs = 2_000)),
            now,
        )
        assertTrue(expired.values.getValue("speed-arc").stale)
        assertNull(expired.values.getValue("speed-arc").value)

        val never = ThemeBinder.bind(theme, viewport, VehicleSnapshot.EMPTY, now)
        assertFalse(never.values.getValue("speed-arc").stale)
    }

    @Test
    fun `a fresh reading comes through with its value and formatted text`() {
        val f = ThemeBinder.bind(theme, viewport, snapshot(reading("vehicle.speed", 88.4)), now)
        val speed = f.values.getValue("speed-arc")
        assertEquals(88.4, speed.value)
        assertEquals("88", speed.text, "speed is shown whole")
        assertEquals(0.5, speed.fraction(0.0, 176.8)!!, 1e-9)
    }

    // ── formatting ──────────────────────────────────────────────────────────

    @Test
    fun `a text layer applies its own format, prefix and suffix`() {
        val f = ThemeBinder.bind(theme, viewport, snapshot(reading("vehicle.coolantTemp", 91.6)), now)
        assertEquals("92 °C", f.values.getValue("coolant-text").text)
    }

    @Test
    fun `numbers stay in western digits whatever the device locale is`() {
        // On a head unit set to Arabic the platform default renders 120 as ١٢٠ and uses a
        // different decimal separator, so the readout would not match the printed gauge
        // ticks. Localising digits is a decision for the UI layer, not an accident of the
        // platform.
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG-u-nu-arab"))
            val f = ThemeBinder.bind(theme, viewport, snapshot(reading("vehicle.speed", 120.0)), now)
            assertEquals("120", f.values.getValue("speed-arc").text)
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun `the default format per key keeps voltage readable and rpm clean`() {
        assertEquals("%.2f", BindKeys.defaultFormat("vehicle.voltage"))
        assertEquals("%.0f", BindKeys.defaultFormat("vehicle.rpm"))
    }

    @Test
    fun `a broken format string shows the number instead of crashing the dashboard`() {
        val text = Fixtures.VALID_THEME.replace("\"format\": \"%.0f\"", "\"format\": \"%.0q\"")
        val t = Fixtures.loaded(text)
        val f = ThemeBinder.bind(t, viewport, snapshot(reading("vehicle.coolantTemp", 91.6)), now)
        assertEquals("91.6 °C", f.values.getValue("coolant-text").text)
    }

    // ── derived and external keys ───────────────────────────────────────────

    @Test
    fun `dtcCount counts the stored codes, and zero codes is a real answer`() {
        val text = Fixtures.VALID_THEME.replace("\"bind\": \"vehicle.fuelLevel\"", "\"bind\": \"vehicle.dtcCount\"")
        val t = Fixtures.loaded(text)

        val faults = snapshot(dtcs = listOf(Dtc("P0301", DtcKind.STORED), Dtc("P0420", DtcKind.STORED)))
        assertEquals(2.0, ThemeBinder.bind(t, viewport, faults, now).values.getValue("fuel-bar").value)

        val clean = snapshot()
        assertEquals(0.0, ThemeBinder.bind(t, viewport, clean, now).values.getValue("fuel-bar").value)
    }

    @Test
    fun `dtcCount is unset while there is no connection`() {
        // Before the link is up, "no codes" would be a claim the app cannot make.
        val text = Fixtures.VALID_THEME.replace("\"bind\": \"vehicle.fuelLevel\"", "\"bind\": \"vehicle.dtcCount\"")
        val t = Fixtures.loaded(text)
        val f = ThemeBinder.bind(t, viewport, VehicleSnapshot.EMPTY, now)
        assertNull(f.values.getValue("fuel-bar").value)
    }

    @Test
    fun `extras fill the keys OBD cannot supply`() {
        val text = Fixtures.VALID_THEME
            .replace("\"bind\": \"vehicle.fuelLevel\"", "\"bind\": \"tpms.fl\"")
            .replace("\"min\": 0, \"max\": 100,", "\"min\": 0, \"max\": 5,")
        val t = Fixtures.loaded(text)
        val f = ThemeBinder.bind(t, viewport, snapshot(), now, extras = mapOf("tpms.fl" to 2.37))
        assertEquals(2.37, f.values.getValue("fuel-bar").value)
    }

    @Test
    fun `a text entry wins over a number and skips formatting entirely`() {
        // env.time is "14:32", not a quantity; formatting it as one would be nonsense.
        val text = Fixtures.VALID_THEME.replace("\"bind\": \"vehicle.coolantTemp\"", "\"bind\": \"env.time\"")
        val t = Fixtures.loaded(text)
        val f = ThemeBinder.bind(t, viewport, snapshot(), now, texts = mapOf("env.time" to "14:32"))
        val v = f.values.getValue("coolant-text")
        assertEquals("14:32 °C", v.text, "the layer's suffix still applies")
        assertNull(v.value, "a text key carries no number")
    }

    @Test
    fun `a snapshot reading beats an extras entry for the same key`() {
        val f = ThemeBinder.bind(
            theme, viewport,
            snapshot(reading("vehicle.speed", 60.0)),
            now,
            extras = mapOf("vehicle.speed" to 999.0),
        )
        assertEquals(60.0, f.values.getValue("speed-arc").value)
    }

    // ── the frame ───────────────────────────────────────────────────────────

    @Test
    fun `decorative layers get no bound value`() {
        val f = ThemeBinder.bind(theme, viewport, snapshot(), now)
        assertNull(f.values["panel-centre"])
        assertNull(f.values["tell-tales"])
        assertNotNull(f.values["speed-arc"])
    }

    @Test
    fun `the frame carries MIL, code count and connection state`() {
        val snap = VehicleSnapshot(
            dtcs = listOf(Dtc("P0420", DtcKind.STORED)),
            milOn = true,
            connectedSince = now - 5_000,
        )
        val f = ThemeBinder.bind(theme, viewport, snap, now)
        assertTrue(f.milOn)
        assertEquals(1, f.dtcCount)
        assertTrue(f.connected)
        assertFalse(ThemeBinder.bind(theme, viewport, VehicleSnapshot.EMPTY, now).connected)
    }

    @Test
    fun `the frame resolves colours through its mode`() {
        val day = ThemeBinder.bind(theme, viewport, snapshot(), now, mode = "day")
        val night = ThemeBinder.bind(theme, viewport, snapshot(), now, mode = "night")
        assertEquals(Colors.parse("#F2F5F8"), day.color(ColorRef("@bg")))
        assertEquals(Colors.parse("#0B0F14"), night.color(ColorRef("@bg")))
    }

    @Test
    fun `the frame picks the threshold colour for the current value`() {
        val arc = theme.layers.first { it.id == "speed-arc" } as Layer.ArcGauge
        fun colorAt(v: Double): ColorRef {
            val f = ThemeBinder.bind(theme, viewport, snapshot(reading("vehicle.speed", v)), now)
            return f.progressColor(arc, arc.style, arc.thresholds)
        }
        assertEquals(ColorRef("@accent"), colorAt(80.0))
        assertEquals(ColorRef("@warn"), colorAt(130.0))
        assertEquals(ColorRef("@danger"), colorAt(180.0))
    }

    @Test
    fun `with no value the gauge keeps its base colour rather than going red`() {
        val arc = theme.layers.first { it.id == "speed-arc" } as Layer.ArcGauge
        val f = ThemeBinder.bind(theme, viewport, VehicleSnapshot.EMPTY, now)
        assertEquals(ColorRef("@accent"), f.progressColor(arc, arc.style, arc.thresholds))
    }

    @Test
    fun `the frame carries a layout transform for the viewport it was bound to`() {
        val f = ThemeBinder.bind(theme, viewport, snapshot(), now)
        assertEquals(1.0, f.transform.scale, 1e-9)
        val small = ThemeBinder.bind(theme, Viewport(720.0, 405.0), snapshot(), now)
        assertEquals(0.5, small.transform.scale, 1e-9)
    }

    // ── editor support ──────────────────────────────────────────────────────

    @Test
    fun `unsatisfied keys name what this car cannot show`() {
        val available = setOf("vehicle.speed", "vehicle.rpm")
        val missing = ThemeBinder.unsatisfiedKeys(theme, available)
        assertTrue("vehicle.fuelLevel" in missing)
        assertTrue("vehicle.coolantTemp" in missing)
        assertFalse("vehicle.speed" in missing)
    }
}
