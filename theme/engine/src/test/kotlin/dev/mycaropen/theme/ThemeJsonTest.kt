package dev.mycaropen.theme

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ThemeJsonTest {

    // ── the happy path ──────────────────────────────────────────────────────

    @Test
    fun `a complete theme loads with every layer type`() {
        val t = Fixtures.loaded()
        assertEquals("night-classic", t.id)
        assertEquals("Night Classic", t.nameFor("en"))
        assertEquals("كلاسيك ليلي", t.nameFor("ar"))
        assertEquals(1440, t.canvas.width)
        assertEquals(Insets(24.0, 16.0, 24.0, 16.0), t.canvas.safeArea)
        assertEquals(6, t.layers.size)

        assertIs<Layer.ArcGauge>(t.layers.first { it.id == "speed-arc" })
        assertIs<Layer.RingGauge>(t.layers.first { it.id == "rpm-ring" })
        assertIs<Layer.BarGauge>(t.layers.first { it.id == "fuel-bar" })
        assertIs<Layer.TextLayer>(t.layers.first { it.id == "coolant-text" })
        assertIs<Layer.Panel>(t.layers.first { it.id == "panel-centre" })
        assertIs<Layer.IndicatorRow>(t.layers.first { it.id == "tell-tales" })
    }

    @Test
    fun `gauge details survive the round trip`() {
        val arc = Fixtures.loaded().layers.first { it.id == "speed-arc" } as Layer.ArcGauge
        assertEquals("vehicle.speed", arc.bind)
        assertEquals(0.0, arc.min)
        assertEquals(240.0, arc.max)
        assertEquals("km/h", arc.unit)
        assertEquals(140.0, arc.style.startAngleDeg)
        assertEquals(260.0, arc.style.sweepAngleDeg)
        assertEquals(12, arc.style.ticks.major)
        assertEquals(96.0, arc.style.valueFont.size)
        assertEquals(TextAlign.CENTER, arc.style.valueFont.align)
        assertEquals(2, arc.thresholds.size)
    }

    @Test
    fun `layers sort by z, not by authoring order`() {
        val order = Fixtures.loaded().sortedLayers.map { it.id }
        assertEquals("panel-centre", order.first(), "z 0 draws first")
        assertEquals("tell-tales", order.last(), "z 30 draws last")
    }

    @Test
    fun `the minimal manifest is accepted`() {
        val r = ThemeJson.parse(Fixtures.MINIMAL)
        assertIs<ThemeLoad.Loaded>(r)
        assertEquals("minimal", r.theme.id)
    }

    // ── rule 1: it must be JSON, and an object ──────────────────────────────

    @Test
    fun `rule 1 rejects text that is not JSON`() {
        val e = Fixtures.errorsOf("this is not json")
        assertEquals(1, e.size)
        assertContains(e.single().message, "not valid JSON")
    }

    @Test
    fun `rule 1 rejects a JSON array at the top level`() {
        assertContains(Fixtures.errorsOf("[1, 2, 3]").single().message, "must be a JSON object")
    }

    // ── rule 2: schema ──────────────────────────────────────────────────────

    @Test
    fun `rule 2 rejects an unsupported schema and says which one it reads`() {
        val bad = Fixtures.MINIMAL.replace("\"schema\": 1", "\"schema\": 2")
        val err = Fixtures.errorsOf(bad).first { it.path == "$.schema" }
        assertContains(err.message, "unsupported schema 2")
        assertContains(err.message, "reads 1")
    }

    @Test
    fun `rule 2 rejects a missing schema`() {
        val bad = Fixtures.MINIMAL.replace("\"schema\": 1,", "")
        assertTrue(Fixtures.errorsOf(bad).any { it.path == "$.schema" })
    }

    // ── rule 3: id ──────────────────────────────────────────────────────────

    @Test
    fun `rule 3 rejects ids that break the pattern`() {
        val bad = listOf(
            "Night-Classic" to "capitals",
            "-leading" to "leading hyphen",
            "a" to "one character",
            "has space" to "a space",
            "a".repeat(40) to "too long",
            "theme_one" to "an underscore",
        )
        for ((id, why) in bad) {
            val text = Fixtures.MINIMAL.replace("\"id\": \"minimal\"", "\"id\": \"$id\"")
            assertTrue(
                Fixtures.errorsOf(text).any { it.path == "$.id" },
                "expected \"$id\" to be rejected ($why)",
            )
        }
    }

    @Test
    fun `rule 3 accepts a 39 character id and digits at the start`() {
        for (id in listOf("a".repeat(39), "9lives", "a-b-c-1")) {
            val text = Fixtures.MINIMAL.replace("\"id\": \"minimal\"", "\"id\": \"$id\"")
            assertIs<ThemeLoad.Loaded>(ThemeJson.parse(text), "expected \"$id\" to be accepted")
        }
    }

    // ── rule 4: canvas bounds ───────────────────────────────────────────────

    @Test
    fun `rule 4 rejects a canvas outside the allowed range`() {
        val small = Fixtures.MINIMAL.replace("\"width\": 1440", "\"width\": 100")
        assertTrue(Fixtures.errorsOf(small).any { it.path == "$.canvas.width" })

        val huge = Fixtures.MINIMAL.replace("\"height\": 810", "\"height\": 20000")
        assertTrue(Fixtures.errorsOf(huge).any { it.path == "$.canvas.height" })
    }

    @Test
    fun `rule 4 accepts both ends of the range`() {
        val text = Fixtures.MINIMAL
            .replace("\"width\": 1440", "\"width\": ${ThemeJson.MIN_CANVAS}")
            .replace("\"height\": 810", "\"height\": ${ThemeJson.MAX_CANVAS}")
        assertIs<ThemeLoad.Loaded>(ThemeJson.parse(text))
    }

    // ── rule 5: layer id, type and rect ─────────────────────────────────────

    @Test
    fun `rule 5 rejects a duplicate layer id`() {
        val text = Fixtures.VALID_THEME.replace("\"id\": \"rpm-ring\"", "\"id\": \"speed-arc\"")
        val err = Fixtures.errorsOf(text).first { it.message.contains("duplicate") }
        assertContains(err.message, "speed-arc")
    }

    @Test
    fun `rule 5 rejects an unknown layer type and lists the known ones`() {
        val text = Fixtures.VALID_THEME.replace("\"type\": \"gauge.ring\"", "\"type\": \"gauge.spiral\"")
        val err = Fixtures.errorsOf(text).first { it.message.contains("unknown layer type") }
        assertContains(err.message, "gauge.spiral")
        assertContains(err.message, "gauge.arc")
    }

    @Test
    fun `rule 5 rejects an inverted rect`() {
        val text = Fixtures.VALID_THEME.replace("[120, 150, 620, 650]", "[620, 150, 120, 650]")
        val err = Fixtures.errorsOf(text).first { it.path.endsWith("rect") }
        assertContains(err.message, "must be greater than left")
    }

    @Test
    fun `rule 5 rejects a rect that is not four numbers`() {
        val text = Fixtures.VALID_THEME.replace("[120, 150, 620, 650]", "[120, 150, 620]")
        assertContains(
            Fixtures.errorsOf(text).first { it.path.endsWith("rect") }.message,
            "exactly 4 numbers",
        )
    }

    @Test
    fun `rule 5 rejects a zero-height rect`() {
        // A degenerate rect is not harmless: it divides by zero in the layout maths and
        // paints nothing, which looks like a missing layer rather than a bad one.
        val text = Fixtures.VALID_THEME.replace("[120, 150, 620, 650]", "[120, 150, 620, 150]")
        assertContains(
            Fixtures.errorsOf(text).first { it.path.endsWith("rect") }.message,
            "must be greater than top",
        )
    }

    // ── rule 6: bind keys ───────────────────────────────────────────────────

    @Test
    fun `rule 6 rejects an unknown bind key`() {
        val text = Fixtures.VALID_THEME.replace("\"vehicle.speed\"", "\"vehicle.velocity\"")
        val err = Fixtures.errorsOf(text).first { it.path.endsWith("bind") }
        assertContains(err.message, "vehicle.velocity")
    }

    @Test
    fun `rule 6 requires a bind on a gauge`() {
        val text = Fixtures.VALID_THEME.replace("\"bind\": \"vehicle.rpm\",", "")
        assertTrue(Fixtures.errorsOf(text).any { it.message.contains("required for a gauge.ring") })
    }

    @Test
    fun `every key the format documents is in the allow-list`() {
        // Guards against the registry and the published key list drifting apart.
        val documented = listOf(
            "vehicle.speed", "vehicle.rpm", "vehicle.fuelLevel", "vehicle.coolantTemp",
            "vehicle.intakeTemp", "vehicle.oilTemp", "vehicle.ambientTemp", "vehicle.voltage",
            "vehicle.engineLoad", "vehicle.throttle", "vehicle.maf", "vehicle.fuelRate",
            "vehicle.tft", "vehicle.gear", "vehicle.dtcCount",
            "trip.distance", "trip.duration", "trip.avgSpeed",
            "tpms.fl", "tpms.fr", "tpms.rl", "tpms.rr",
            "env.time", "env.date", "env.weatherTemp", "env.weatherCode",
        )
        val missing = documented.filterNot { BindKeys.isKnown(it) }
        assertTrue(missing.isEmpty(), "bind keys missing from the registry: $missing")
    }

    // ── rule 7: colour references ───────────────────────────────────────────

    @Test
    fun `rule 7 rejects a reference with no palette entry`() {
        val text = Fixtures.VALID_THEME.replace("\"progressColor\": \"@accent\"", "\"progressColor\": \"@neon\"")
        val err = Fixtures.errorsOf(text).first { it.message.contains("@neon") }
        assertContains(err.message, "not in the palette")
    }

    @Test
    fun `rule 7 collects every bad reference, not just the first`() {
        val text = Fixtures.VALID_THEME
            .replace("\"trackColor\": \"@surface\"", "\"trackColor\": \"@nope1\"")
            .replace("\"progressColor\": \"@warn\"", "\"progressColor\": \"@nope2\"")
            .replace("\"fill\": \"@surface\"", "\"fill\": \"@nope3\"")
        val errs = Fixtures.errorsOf(text)
        for (token in listOf("@nope1", "@nope2", "@nope3")) {
            assertTrue(errs.any { it.message.contains(token) }, "$token was not reported; got $errs")
        }
    }

    @Test
    fun `a literal colour needs no palette entry but must parse`() {
        val ok = Fixtures.VALID_THEME.replace("\"progressColor\": \"@accent\"", "\"progressColor\": \"#FF8800\"")
        assertIs<ThemeLoad.Loaded>(ThemeJson.parse(ok))

        val bad = Fixtures.VALID_THEME.replace("\"progressColor\": \"@accent\"", "\"progressColor\": \"orange\"")
        assertTrue(Fixtures.errorsOf(bad).any { it.message.contains("neither a palette reference") })
    }

    @Test
    fun `a bad colour in the palette itself is reported`() {
        val text = Fixtures.MINIMAL.replace("\"bg\": \"#000000\"", "\"bg\": \"#GGGGGG\"")
        assertTrue(Fixtures.errorsOf(text).any { it.path == "$.palette.bg" })
    }

    // ── rule 9: asset paths ─────────────────────────────────────────────────

    @Test
    fun `rule 9 rejects paths that escape the container`() {
        val escapes = listOf(
            "../secrets.png",
            "images/../../etc/passwd",
            "/etc/passwd",
            "C:/Windows/win.ini",
            "images\\..\\..\\x.png",
        )
        for (p in escapes) {
            assertNotNull(ThemeJson.pathProblem(p), "expected \"$p\" to be refused")
        }
    }

    @Test
    fun `rule 9 allows an ordinary relative path`() {
        for (p in listOf("images/logo.png", "fonts/Display.ttf", "preview.png")) {
            assertNull(ThemeJson.pathProblem(p), "expected \"$p\" to be allowed")
        }
    }

    @Test
    fun `rule 8 reports a src that is not in the container`() {
        val errs = Fixtures.errorsOf(Fixtures.THEME_WITH_IMAGE, assets = setOf("preview.png"))
        assertContains(errs.single().message, "images/logo.png")
    }

    @Test
    fun `rule 8 is satisfied when the asset is present`() {
        val r = ThemeJson.parse(Fixtures.THEME_WITH_IMAGE, assets = setOf("images/logo.png"))
        assertIs<ThemeLoad.Loaded>(r)
    }

    @Test
    fun `without a container rule 8 becomes a warning rather than a pass or a failure`() {
        val r = ThemeJson.parse(Fixtures.THEME_WITH_IMAGE, assets = null)
        assertIs<ThemeLoad.Loaded>(r)
        assertTrue(r.warnings.any { it.message.contains("not checked") })
    }

    // ── collecting, not failing fast ────────────────────────────────────────

    @Test
    fun `several unrelated faults are all reported in one pass`() {
        val text = Fixtures.VALID_THEME
            .replace("\"schema\": 1", "\"schema\": 3")
            .replace("\"id\": \"night-classic\"", "\"id\": \"Night Classic\"")
            .replace("\"width\": 1440", "\"width\": 10")
            .replace("\"vehicle.rpm\"", "\"vehicle.warp\"")
        val paths = Fixtures.errorsOf(text).map { it.path }.toSet()
        assertTrue("$.schema" in paths, paths.toString())
        assertTrue("$.id" in paths, paths.toString())
        assertTrue("$.canvas.width" in paths, paths.toString())
        assertTrue(paths.any { it.endsWith(".bind") }, paths.toString())
    }

    // ── thresholds ──────────────────────────────────────────────────────────

    @Test
    fun `a threshold with no bound is rejected`() {
        val text = Fixtures.VALID_THEME.replace(
            "{ \"above\": 160, \"progressColor\": \"@danger\" }",
            "{ \"progressColor\": \"@danger\" }",
        )
        assertTrue(Fixtures.errorsOf(text).any { it.message.contains("needs 'above', 'below' or both") })
    }

    @Test
    fun `a threshold whose bounds cross is rejected`() {
        val text = Fixtures.VALID_THEME.replace(
            "{ \"above\": 160, \"progressColor\": \"@danger\" }",
            "{ \"above\": 200, \"below\": 100, \"progressColor\": \"@danger\" }",
        )
        assertTrue(Fixtures.errorsOf(text).any { it.message.contains("leave no range") })
    }

    // ── ranges and defaults ─────────────────────────────────────────────────

    @Test
    fun `an inverted gauge range is rejected`() {
        val text = Fixtures.VALID_THEME.replace("\"min\": 0, \"max\": 240", "\"min\": 240, \"max\": 0")
        assertTrue(Fixtures.errorsOf(text).any { it.message.contains("must be greater than min") })
    }

    @Test
    fun `a gauge with no range falls back to the key's display range, not to 0 to 100`() {
        val text = Fixtures.VALID_THEME.replace("\"min\": 0, \"max\": 8000,", "")
        val r = ThemeJson.parse(text)
        assertIs<ThemeLoad.Loaded>(r)
        val ring = r.theme.layers.first { it.id == "rpm-ring" } as Layer.RingGauge
        assertEquals(8000.0, ring.max, "an rpm gauge defaulting to 100 would be useless")
        assertTrue(r.warnings.any { it.message.contains("incomplete range") })
    }

    @Test
    fun `a gauge with no unit takes the one the PID reports`() {
        // The fuel bar in the fixture declares no unit, so this comes from J1979 itself.
        val bar = Fixtures.loaded().layers.first { it.id == "fuel-bar" } as Layer.BarGauge
        assertEquals("%", bar.unit)
        val arc = Fixtures.loaded().layers.first { it.id == "speed-arc" } as Layer.ArcGauge
        assertEquals("km/h", arc.unit, "an explicit unit still wins")
    }

    // ── palette and modes ───────────────────────────────────────────────────

    @Test
    fun `a mode overrides the palette without destroying it`() {
        val t = Fixtures.loaded()
        assertEquals("#0B0F14", t.paletteFor(null)["bg"])
        assertEquals("#F2F5F8", t.paletteFor("day")["bg"])
        assertEquals("#35C4F0", t.paletteFor("day")["accent"], "untouched tokens carry over")
        assertEquals("#0B0F14", t.paletteFor("night")["bg"])
    }

    @Test
    fun `an unknown mode falls back to the base palette instead of failing`() {
        // A theme written before a mode existed should still render in it.
        assertEquals("#0B0F14", Fixtures.loaded().paletteFor("dusk")["bg"])
    }

    @Test
    fun `resolving a colour goes through the mode`() {
        val t = Fixtures.loaded()
        assertEquals(Colors.parse("#0B0F14"), t.resolve(ColorRef("@bg"), null))
        assertEquals(Colors.parse("#F2F5F8"), t.resolve(ColorRef("@bg"), "day"))
        assertNull(t.resolve(ColorRef("@missing"), null))
    }

    @Test
    fun `overriding a token the base palette lacks is a warning, not an error`() {
        val text = Fixtures.MINIMAL.replace(
            "\"palette\": { \"bg\": \"#000000\" }",
            "\"palette\": { \"bg\": \"#000000\" }, " +
                "\"modes\": { \"day\": { \"overrides\": { \"bgg\": \"#FFFFFF\" } } }",
        )
        val r = ThemeJson.parse(text)
        assertIs<ThemeLoad.Loaded>(r)
        assertTrue(r.warnings.any { it.message.contains("not in the base palette") })
    }

    // ── warnings ────────────────────────────────────────────────────────────

    @Test
    fun `a layer outside the safe area warns but still loads`() {
        val text = Fixtures.VALID_THEME.replace("[620, 80, 820, 130]", "[620, 2, 820, 60]")
        val r = ThemeJson.parse(text)
        assertIs<ThemeLoad.Loaded>(r)
        assertTrue(r.warnings.any { it.message.contains("outside the safe area") })
    }

    @Test
    fun `a layer entirely off the canvas warns`() {
        val text = Fixtures.VALID_THEME.replace("[620, 80, 820, 130]", "[2000, 80, 2200, 130]")
        val r = ThemeJson.parse(text)
        assertIs<ThemeLoad.Loaded>(r)
        assertTrue(r.warnings.any { it.message.contains("never be seen") })
    }

    @Test
    fun `binding a key no adapter supplies warns`() {
        val text = Fixtures.VALID_THEME.replace("\"bind\": \"vehicle.fuelLevel\"", "\"bind\": \"tpms.fl\"")
            .replace("\"min\": 0, \"max\": 100,", "\"min\": 0, \"max\": 5,")
        val r = ThemeJson.parse(text)
        assertIs<ThemeLoad.Loaded>(r)
        assertTrue(r.warnings.any { it.message.contains("no OBD adapter supplies") })
    }

    // ── tolerance where it costs nothing ────────────────────────────────────

    @Test
    fun `comments and a trailing comma are accepted in a hand-edited manifest`() {
        val text = """
            {
              // the smallest theme that works
              "schema": 1,
              "id": "commented",
              "version": "1",
              "name": { "en": "Commented" },
              "canvas": { "width": 1440, "height": 810 },
              "palette": { "bg": "#000000" },
              "layers": [],
            }
        """.trimIndent()
        assertIs<ThemeLoad.Loaded>(ThemeJson.parse(text))
    }

    @Test
    fun `unknown fields are ignored so a newer theme still opens`() {
        val text = Fixtures.MINIMAL.replace("\"layers\": []", "\"layers\": [], \"parallax\": { \"depth\": 3 }")
        assertIs<ThemeLoad.Loaded>(ThemeJson.parse(text))
    }
}
