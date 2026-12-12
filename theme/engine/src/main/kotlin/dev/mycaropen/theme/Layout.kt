package dev.mycaropen.theme

import kotlin.math.min

/** The surface a theme is actually being drawn on, in device pixels. */
data class Viewport(val width: Double, val height: Double) {
    init {
        require(width > 0 && height > 0) { "viewport must be positive, got ${width}x$height" }
    }
}

/**
 * Canvas space to view space.
 *
 * One uniform scale and a centring offset — the letterbox rule from the format spec. The
 * alternative, scaling each axis independently to fill the screen, would stretch every
 * circular gauge into an ellipse on any screen whose aspect differs from the canvas, which
 * is most of them.
 *
 * Everything here is arithmetic on doubles: no platform types, so the layout of a theme can
 * be asserted in a desktop unit test instead of eyeballed on a device.
 */
class LayoutTransform(val canvas: Canvas, val viewport: Viewport) {

    /** Canvas units to view pixels. */
    val scale: Double = min(viewport.width / canvas.width, viewport.height / canvas.height)

    /** Pixels of empty space to the left of the scaled canvas. */
    val offsetX: Double = (viewport.width - canvas.width * scale) / 2

    /** Pixels of empty space above the scaled canvas. */
    val offsetY: Double = (viewport.height - canvas.height * scale) / 2

    /** True when the viewport's aspect differs enough to leave visible bars. */
    val letterboxed: Boolean get() = offsetX > 0.5 || offsetY > 0.5

    fun toViewX(x: Double): Double = offsetX + x * scale
    fun toViewY(y: Double): Double = offsetY + y * scale

    /** Scale a length that is not a position: a stroke width, a radius, a font size. */
    fun toViewLength(v: Double): Double = v * scale

    fun toView(rect: Rect): Rect = Rect(
        toViewX(rect.left), toViewY(rect.top), toViewX(rect.right), toViewY(rect.bottom),
    )

    /** Back from a touch point to canvas space, for hit testing. */
    fun toCanvasX(x: Double): Double = (x - offsetX) / scale
    fun toCanvasY(y: Double): Double = (y - offsetY) / scale

    /** The whole canvas as drawn. */
    val canvasRect: Rect get() = toView(canvas.rect)

    /** The canvas minus its safe-area insets, as drawn. */
    val safeRect: Rect get() = toView(canvas.safeRect)

    /**
     * Layers that stray outside the safe area, by id.
     *
     * Reported rather than corrected. Moving a layer the author placed would be a worse
     * surprise than telling them it may be clipped on a rounded screen.
     */
    fun outsideSafeArea(theme: Theme): List<String> {
        val safe = canvas.safeRect
        return theme.layers.filter { l ->
            l.rect.left < safe.left || l.rect.top < safe.top ||
                l.rect.right > safe.right || l.rect.bottom > safe.bottom
        }.map { it.id }
    }

    /** Layers entirely off the canvas, by id — almost always an authoring mistake. */
    fun offCanvas(theme: Theme): List<String> {
        val c = canvas.rect
        return theme.layers.filter { l ->
            l.rect.right <= c.left || l.rect.left >= c.right ||
                l.rect.bottom <= c.top || l.rect.top >= c.bottom
        }.map { it.id }
    }

    override fun toString(): String =
        "LayoutTransform(scale=%.4f, offset=(%.1f, %.1f))".format(scale, offsetX, offsetY)
}
