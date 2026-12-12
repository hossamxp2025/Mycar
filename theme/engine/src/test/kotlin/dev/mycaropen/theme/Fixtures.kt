package dev.mycaropen.theme

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Theme fixtures for the tests.
 *
 * The manifest is written as a string rather than built from the model on purpose: these
 * tests are about reading what an author or an editor actually writes, and generating the
 * input from the same classes that parse it would test nothing.
 */
object Fixtures {

    /** A complete, valid theme that exercises every layer type. */
    val VALID_THEME = """
        {
          "schema": 1,
          "id": "night-classic",
          "version": "1.0.0",
          "name": { "en": "Night Classic", "ar": "كلاسيك ليلي" },
          "author": "mycar-open",
          "license": "CC BY 4.0",
          "canvas": { "width": 1440, "height": 810, "safeArea": [24, 16, 24, 16] },
          "palette": {
            "bg": "#0B0F14",
            "surface": "#141A22",
            "text": "#F2F5F8",
            "muted": "#7C8793",
            "accent": "#35C4F0",
            "warn": "#F0A935",
            "danger": "#E5484D"
          },
          "modes": {
            "day": { "inherit": "palette", "overrides": { "bg": "#F2F5F8", "text": "#0B0F14" } },
            "night": { "inherit": "palette", "overrides": {} }
          },
          "background": { "type": "gradient", "from": "@bg", "to": "@surface", "angle": 160 },
          "layers": [
            {
              "id": "speed-arc", "type": "gauge.arc", "z": 10,
              "rect": [120, 150, 620, 650],
              "bind": "vehicle.speed", "min": 0, "max": 240, "unit": "km/h",
              "style": {
                "startAngle": 140, "sweepAngle": 260, "trackWidth": 22,
                "trackColor": "@surface", "progressColor": "@accent",
                "ticks": { "major": 12, "minor": 1, "color": "@muted" },
                "valueFont": { "size": 96, "weight": 700, "color": "@text", "align": "center" },
                "labelFont": { "size": 20, "color": "@muted", "align": "center" }
              },
              "thresholds": [
                { "above": 120, "progressColor": "@warn" },
                { "above": 160, "progressColor": "@danger" }
              ]
            },
            {
              "id": "rpm-ring", "type": "gauge.ring", "z": 10,
              "rect": [820, 150, 1320, 650],
              "bind": "vehicle.rpm", "min": 0, "max": 8000, "unit": "rpm",
              "style": { "trackWidth": 18, "progressColor": "@accent" },
              "thresholds": [ { "above": 6200, "progressColor": "@danger" } ]
            },
            {
              "id": "fuel-bar", "type": "gauge.bar", "z": 5,
              "rect": [660, 600, 780, 640],
              "bind": "vehicle.fuelLevel", "min": 0, "max": 100,
              "orientation": "horizontal",
              "thresholds": [ { "below": 15, "progressColor": "@danger" } ]
            },
            {
              "id": "coolant-text", "type": "text", "z": 20,
              "rect": [660, 520, 780, 560],
              "bind": "vehicle.coolantTemp", "format": "%.0f", "suffix": " °C",
              "style": { "size": 28, "color": "@text", "align": "center" }
            },
            {
              "id": "panel-centre", "type": "panel", "z": 0,
              "rect": [640, 480, 800, 660],
              "radius": 24, "fill": "@surface", "stroke": "@muted", "strokeWidth": 2
            },
            {
              "id": "tell-tales", "type": "indicators", "z": 30,
              "rect": [620, 80, 820, 130],
              "items": ["mil", "battery", "oil"]
            }
          ]
        }
    """.trimIndent()

    /** The same theme with an image layer, for container tests. */
    val THEME_WITH_IMAGE = """
        {
          "schema": 1,
          "id": "with-logo",
          "version": "1.0.0",
          "name": { "en": "With Logo" },
          "canvas": { "width": 1440, "height": 810 },
          "palette": { "bg": "#000000", "text": "#FFFFFF", "accent": "#00AAFF" },
          "background": { "type": "solid", "color": "@bg" },
          "layers": [
            {
              "id": "logo", "type": "image", "z": 1,
              "rect": [600, 40, 840, 160],
              "src": "images/logo.png", "fit": "contain", "tint": "@accent"
            }
          ]
        }
    """.trimIndent()

    /** The smallest manifest that passes every rule. */
    val MINIMAL = """
        {
          "schema": 1,
          "id": "minimal",
          "version": "1",
          "name": { "en": "Minimal" },
          "canvas": { "width": 1440, "height": 810 },
          "palette": { "bg": "#000000" },
          "layers": []
        }
    """.trimIndent()

    fun loaded(text: String = VALID_THEME): Theme {
        val r = ThemeJson.parse(text)
        check(r is ThemeLoad.Loaded) { "expected a valid theme, got:\n" + (r as ThemeLoad.Invalid).summary }
        return r.theme
    }

    fun errorsOf(text: String, assets: Set<String>? = null): List<ThemeError> {
        val r = ThemeJson.parse(text, assets)
        check(r is ThemeLoad.Invalid) { "expected the theme to be rejected, but it loaded" }
        return r.errors
    }

    /** Build a `.mcth` container in memory. */
    fun container(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, data) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    fun bytes(text: String): ByteArray = text.toByteArray(Charsets.UTF_8)

    /** Stand-in asset bytes; nothing here decodes images. */
    fun fakePng(size: Int = 64): ByteArray = ByteArray(size) { (it % 251).toByte() }
}
