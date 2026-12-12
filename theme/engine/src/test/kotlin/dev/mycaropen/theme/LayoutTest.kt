package dev.mycaropen.theme

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LayoutTest {

    private val canvas = Canvas(1440, 810, Insets(24.0, 16.0, 24.0, 16.0))

    private fun close(expected: Double, actual: Double, tol: Double = 1e-9) =
        assertTrue(abs(expected - actual) < tol, "expected $expected, got $actual")

    @Test
    fun `an exactly matching viewport scales by one and centres at the origin`() {
        val t = LayoutTransform(canvas, Viewport(1440.0, 810.0))
        close(1.0, t.scale)
        close(0.0, t.offsetX)
        close(0.0, t.offsetY)
        assertFalse(t.letterboxed)
    }

    @Test
    fun `the same aspect at half the size scales uniformly with no bars`() {
        val t = LayoutTransform(canvas, Viewport(720.0, 405.0))
        close(0.5, t.scale)
        close(0.0, t.offsetX)
        close(0.0, t.offsetY)
        assertFalse(t.letterboxed)
    }

    @Test
    fun `a taller viewport letterboxes top and bottom, keeping the aspect`() {
        // 1440x1080 is 4:3 against a 16:9 canvas.
        val t = LayoutTransform(canvas, Viewport(1440.0, 1080.0))
        close(1.0, t.scale, 1e-9)
        close(0.0, t.offsetX)
        close(135.0, t.offsetY)
        assertTrue(t.letterboxed)
    }

    @Test
    fun `a wider viewport letterboxes left and right`() {
        val t = LayoutTransform(canvas, Viewport(2160.0, 810.0))
        close(1.0, t.scale)
        close(360.0, t.offsetX)
        close(0.0, t.offsetY)
        assertTrue(t.letterboxed)
    }

    @Test
    fun `a gauge stays circular on a viewport of any aspect`() {
        // The whole point of a single uniform scale: scaling each axis to fill the screen
        // would turn every round gauge into an ellipse on all but one device.
        val square = Rect(100.0, 100.0, 400.0, 400.0)
        for (vp in listOf(Viewport(800.0, 480.0), Viewport(1920.0, 720.0), Viewport(600.0, 1024.0))) {
            val r = LayoutTransform(canvas, vp).toView(square)
            close(r.width, r.height, 1e-9)
        }
    }

    @Test
    fun `canvas to view and back is a round trip`() {
        val t = LayoutTransform(canvas, Viewport(1024.0, 768.0))
        for (x in listOf(0.0, 37.5, 720.0, 1440.0)) {
            close(x, t.toCanvasX(t.toViewX(x)), 1e-9)
        }
        for (y in listOf(0.0, 12.25, 405.0, 810.0)) {
            close(y, t.toCanvasY(t.toViewY(y)), 1e-9)
        }
    }

    @Test
    fun `lengths scale without the centring offset`() {
        val t = LayoutTransform(canvas, Viewport(720.0, 1080.0))
        close(0.5, t.scale)
        close(9.0, t.toViewLength(18.0), 1e-9)
        assertTrue(t.offsetY > 0.0, "this viewport does letterbox")
    }

    @Test
    fun `the safe rect sits inside the canvas rect by the insets`() {
        val t = LayoutTransform(canvas, Viewport(1440.0, 810.0))
        assertEquals(Rect(24.0, 16.0, 1416.0, 794.0), t.safeRect)
    }

    @Test
    fun `layers that stray outside the safe area are named`() {
        val theme = Fixtures.loaded()
        val t = LayoutTransform(theme.canvas, Viewport(1440.0, 810.0))
        assertTrue(t.outsideSafeArea(theme).isEmpty(), "the fixture is laid out inside its safe area")

        val tight = LayoutTransform(
            theme.canvas.copy(safeArea = Insets(200.0, 200.0, 200.0, 200.0)),
            Viewport(1440.0, 810.0),
        )
        assertTrue(tight.outsideSafeArea(theme).contains("speed-arc"))
    }

    @Test
    fun `off-canvas layers are reported and in-canvas ones are not`() {
        val theme = Fixtures.loaded()
        val t = LayoutTransform(theme.canvas, Viewport(1440.0, 810.0))
        assertTrue(t.offCanvas(theme).isEmpty())

        // Shrinking the canvas under the same layers puts some of them off the edge.
        val tiny = LayoutTransform(Canvas(640, 480), Viewport(640.0, 480.0))
        val off = tiny.offCanvas(theme)
        assertTrue("rpm-ring" in off, "a layer starting at x=820 cannot fit a 640-wide canvas")
        assertTrue("speed-arc" !in off, "a layer that still overlaps the canvas is not off it")
    }

    @Test
    fun `a zero-size viewport is refused rather than producing NaN coordinates`() {
        for (vp in listOf({ Viewport(0.0, 480.0) }, { Viewport(800.0, 0.0) }, { Viewport(-1.0, 1.0) })) {
            val threw = try { vp(); false } catch (_: IllegalArgumentException) { true }
            assertTrue(threw, "expected a zero or negative viewport to be refused")
        }
    }

    @Test
    fun `rect geometry is consistent`() {
        val r = Rect(10.0, 20.0, 110.0, 70.0)
        assertEquals(100.0, r.width)
        assertEquals(50.0, r.height)
        assertEquals(60.0, r.centerX)
        assertEquals(45.0, r.centerY)
        assertEquals(Rect(20.0, 25.0, 100.0, 60.0), r.inset(Insets(10.0, 5.0, 10.0, 10.0)))
    }
}
