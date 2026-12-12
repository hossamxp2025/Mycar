package dev.mycaropen.theme

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GaugesTest {

    private fun close(expected: Double, actual: Double, tol: Double = 1e-9) =
        assertTrue(abs(expected - actual) < tol, "expected $expected, got $actual")

    // ── fraction ────────────────────────────────────────────────────────────

    @Test
    fun `fraction maps a value across its range`() {
        close(0.0, Gauges.fraction(0.0, 0.0, 240.0))
        close(0.5, Gauges.fraction(120.0, 0.0, 240.0))
        close(1.0, Gauges.fraction(240.0, 0.0, 240.0))
    }

    @Test
    fun `fraction clamps instead of running off the face`() {
        // An engine pulling past the gauge's redline is normal; the needle belongs at the
        // stop, not past it.
        close(1.0, Gauges.fraction(8600.0, 0.0, 8000.0))
        close(0.0, Gauges.fraction(-30.0, 0.0, 240.0))
    }

    @Test
    fun `fraction handles a range that does not start at zero`() {
        close(0.5, Gauges.fraction(85.0, 40.0, 130.0))
        close(0.0, Gauges.fraction(40.0, 40.0, 130.0))
    }

    @Test
    fun `fraction returns zero rather than NaN on a degenerate range`() {
        // A NaN here would propagate into every coordinate and the gauge would vanish with
        // no error anywhere.
        close(0.0, Gauges.fraction(5.0, 10.0, 10.0))
        close(0.0, Gauges.fraction(Double.NaN, 0.0, 100.0))
        close(0.0, Gauges.fraction(Double.POSITIVE_INFINITY, 0.0, 100.0))
    }

    // ── angles ──────────────────────────────────────────────────────────────

    @Test
    fun `sweep and angle follow the style`() {
        val style = GaugeStyle(startAngleDeg = 140.0, sweepAngleDeg = 260.0)
        close(0.0, Gauges.sweepFor(0.0, style))
        close(130.0, Gauges.sweepFor(0.5, style))
        close(260.0, Gauges.sweepFor(1.0, style))
        close(140.0, Gauges.angleAt(0.0, style))
        close(400.0, Gauges.angleAt(1.0, style))
    }

    @Test
    fun `the point at zero sits at the start angle`() {
        val style = GaugeStyle(startAngleDeg = 180.0, sweepAngleDeg = 180.0)
        val rect = Rect(0.0, 0.0, 200.0, 200.0)
        val (x, y) = Gauges.pointAt(rect, 0.0, style)
        close(0.0, x, 1e-9)
        close(100.0, y, 1e-9)
    }

    @Test
    fun `the point at full scale sits at the end of the sweep`() {
        val style = GaugeStyle(startAngleDeg = 180.0, sweepAngleDeg = 180.0)
        val rect = Rect(0.0, 0.0, 200.0, 200.0)
        val (x, y) = Gauges.pointAt(rect, 1.0, style)
        close(200.0, x, 1e-9)
        close(100.0, y, 1e-9)
    }

    @Test
    fun `the track radius sits half a stroke inside the edge`() {
        val style = GaugeStyle(trackWidth = 20.0)
        close(90.0, Gauges.trackRadius(Rect(0.0, 0.0, 200.0, 200.0), style))
    }

    @Test
    fun `tick angles cover both ends and the minors fall between them`() {
        val style = GaugeStyle(startAngleDeg = 0.0, sweepAngleDeg = 240.0, ticks = Ticks(major = 4, minor = 1))
        val (majors, minors) = Gauges.tickAngles(style)
        assertEquals(5, majors.size, "4 divisions means 5 marks")
        close(0.0, majors.first())
        close(240.0, majors.last())
        close(60.0, majors[1])
        assertEquals(4, minors.size, "one minor between each pair of majors")
        close(30.0, minors.first())
        assertTrue(minors.none { m -> majors.any { abs(it - m) < 1e-9 } }, "minors never land on a major")
    }

    @Test
    fun `no ticks means no angles`() {
        val (majors, minors) = Gauges.tickAngles(GaugeStyle(ticks = Ticks()))
        assertTrue(majors.isEmpty() && minors.isEmpty())
    }

    // ── bars ────────────────────────────────────────────────────────────────

    @Test
    fun `a horizontal bar fills from the left`() {
        val r = Rect(100.0, 50.0, 300.0, 90.0)
        assertEquals(Rect(100.0, 50.0, 200.0, 90.0), Gauges.barFill(r, 0.5, Orientation.HORIZONTAL))
    }

    @Test
    fun `a vertical bar fills from the bottom up`() {
        // Filling downward from the top would read as the tank emptying.
        val r = Rect(100.0, 50.0, 140.0, 250.0)
        assertEquals(Rect(100.0, 150.0, 140.0, 250.0), Gauges.barFill(r, 0.5, Orientation.VERTICAL))
    }

    @Test
    fun `an empty bar has zero extent and a full one matches the track`() {
        val r = Rect(0.0, 0.0, 100.0, 20.0)
        assertEquals(0.0, Gauges.barFill(r, 0.0, Orientation.HORIZONTAL).width)
        assertEquals(r, Gauges.barFill(r, 1.0, Orientation.HORIZONTAL))
    }

    // ── thresholds ──────────────────────────────────────────────────────────

    private val warn = Threshold(above = 120.0, progressColor = ColorRef("@warn"))
    private val danger = Threshold(above = 160.0, progressColor = ColorRef("@danger"))
    private val low = Threshold(below = 15.0, progressColor = ColorRef("@danger"))

    @Test
    fun `below every threshold nothing is in force`() {
        assertNull(Gauges.activeThreshold(90.0, listOf(warn, danger)))
    }

    @Test
    fun `the last matching threshold wins`() {
        // Both match at 170. First-match-wins would make 'above 120' shadow the redline and
        // the gauge would never go red, which is exactly the case this fixes.
        assertEquals(warn, Gauges.activeThreshold(130.0, listOf(warn, danger)))
        assertEquals(danger, Gauges.activeThreshold(170.0, listOf(warn, danger)))
    }

    @Test
    fun `a threshold is exclusive at its own bound`() {
        assertNull(Gauges.activeThreshold(120.0, listOf(warn)), "'above 120' excludes 120 itself")
        assertEquals(warn, Gauges.activeThreshold(120.001, listOf(warn)))
    }

    @Test
    fun `a below threshold fires at the bottom of the range`() {
        assertEquals(low, Gauges.activeThreshold(8.0, listOf(low)))
        assertNull(Gauges.activeThreshold(40.0, listOf(low)))
    }

    @Test
    fun `a banded threshold needs both bounds to hold`() {
        val band = Threshold(above = 80.0, below = 100.0)
        assertTrue(band.matches(90.0))
        assertTrue(!band.matches(80.0))
        assertTrue(!band.matches(100.0))
        assertTrue(!band.matches(120.0))
    }

    @Test
    fun `the progress colour falls back to the style when nothing is in force`() {
        val style = GaugeStyle(progressColor = ColorRef("@accent"))
        assertEquals(ColorRef("@accent"), Gauges.progressColor(60.0, style, listOf(warn, danger)))
        assertEquals(ColorRef("@danger"), Gauges.progressColor(200.0, style, listOf(warn, danger)))
    }

    @Test
    fun `a threshold with no colour of its own keeps the style's`() {
        val style = GaugeStyle(progressColor = ColorRef("@accent"))
        val plain = Threshold(above = 50.0)
        assertEquals(ColorRef("@accent"), Gauges.progressColor(80.0, style, listOf(plain)))
    }
}
