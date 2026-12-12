package dev.mycaropen.theme

import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Gauge geometry, in canvas space and free of any drawing toolkit.
 *
 * Kept apart from the renderer so the awkward parts — the clamp, which threshold wins, an
 * inverted range — are testable without a screen.
 */
object Gauges {

    /**
     * Where [value] sits in `min..max`, as 0..1.
     *
     * Clamped, because a sensor reading past the gauge's range is normal (an engine pulling
     * 8200 rpm on a 8000 rpm face) and the needle should sit at the end of the scale rather
     * than swing off it. A zero-width range yields 0 instead of a NaN that would propagate
     * into every coordinate downstream.
     */
    fun fraction(value: Double, min: Double, max: Double): Double {
        if (!value.isFinite()) return 0.0
        val span = max - min
        if (span == 0.0) return 0.0
        val f = (value - min) / span
        return f.coerceIn(0.0, 1.0)
    }

    /** The swept angle in degrees for [fraction] of a gauge drawn with [style]. */
    fun sweepFor(fraction: Double, style: GaugeStyle): Double =
        style.sweepAngleDeg * fraction.coerceIn(0.0, 1.0)

    /** The absolute angle in degrees at [fraction] along the face. */
    fun angleAt(fraction: Double, style: GaugeStyle): Double =
        style.startAngleDeg + sweepFor(fraction, style)

    /**
     * The point at [fraction] along the face, on a circle inset by [inset] from [rect].
     *
     * Angles grow clockwise from three o'clock, matching the convention every 2D canvas
     * uses, so a renderer can pass these straight through.
     */
    fun pointAt(
        rect: Rect,
        fraction: Double,
        style: GaugeStyle,
        inset: Double = 0.0,
    ): Pair<Double, Double> {
        val r = min(rect.width, rect.height) / 2 - inset
        val rad = Math.toRadians(angleAt(fraction, style))
        return (rect.centerX + r * cos(rad)) to (rect.centerY + r * sin(rad))
    }

    /** The radius of the arc's centre line, where the track is stroked. */
    fun trackRadius(rect: Rect, style: GaugeStyle): Double =
        min(rect.width, rect.height) / 2 - style.trackWidth / 2

    /**
     * Angles of every tick, major ones first.
     *
     * `major` counts divisions, so a face marked 0, 20, 40 … 240 has 12 of them and 13
     * angles including both ends.
     */
    fun tickAngles(style: GaugeStyle): Pair<List<Double>, List<Double>> {
        val t = style.ticks
        if (t.major <= 0) return emptyList<Double>() to emptyList()
        val majors = (0..t.major).map { angleAt(it.toDouble() / t.major, style) }
        val minors = buildList {
            if (t.minor <= 0) return@buildList
            val steps = t.major * (t.minor + 1)
            for (i in 0..steps) {
                if (i % (t.minor + 1) == 0) continue
                add(angleAt(i.toDouble() / steps, style))
            }
        }
        return majors to minors
    }

    /**
     * The filled part of a bar gauge.
     *
     * A vertical bar fills from the bottom up: that is what every fuel and temperature bar
     * on a real dashboard does, and a bar that filled downward from the top would read as
     * emptying.
     */
    fun barFill(rect: Rect, fraction: Double, orientation: Orientation): Rect {
        val f = fraction.coerceIn(0.0, 1.0)
        return when (orientation) {
            Orientation.HORIZONTAL -> Rect(rect.left, rect.top, rect.left + rect.width * f, rect.bottom)
            Orientation.VERTICAL -> Rect(rect.left, rect.bottom - rect.height * f, rect.right, rect.bottom)
        }
    }

    /**
     * The threshold in force at [value], or null.
     *
     * The last match wins, so a list of `above 100` then `above 120` reads top to bottom as
     * warn then danger and a value of 130 comes out danger. Declaring them in the other
     * order would make `above 100` shadow everything past it, which is why the rule is
     * fixed here rather than left to the author to get right.
     */
    fun activeThreshold(value: Double, thresholds: List<Threshold>): Threshold? =
        thresholds.lastOrNull { it.matches(value) }

    /** The progress colour at [value]: the threshold's if one is in force, else the style's. */
    fun progressColor(value: Double, style: GaugeStyle, thresholds: List<Threshold>): ColorRef =
        activeThreshold(value, thresholds)?.progressColor ?: style.progressColor
}
