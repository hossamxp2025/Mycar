package dev.mycaropen.theme

/**
 * A rectangle in canvas coordinates.
 *
 * Stored as edges rather than origin-plus-size because that is how `theme.json` writes
 * them, and converting on the way in would make every validation message refer to numbers
 * the author never typed.
 */
data class Rect(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    val width: Double get() = right - left
    val height: Double get() = bottom - top
    val centerX: Double get() = (left + right) / 2
    val centerY: Double get() = (top + bottom) / 2

    fun inset(i: Insets) = Rect(left + i.left, top + i.top, right - i.right, bottom - i.bottom)
}

data class Insets(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    companion object { val NONE = Insets(0.0, 0.0, 0.0, 0.0) }
}

/**
 * A colour, either written out or pointing at the palette.
 *
 * Kept unresolved in the model on purpose. The same theme renders in day and night mode,
 * and those differ only in the palette — so resolving at parse time would mean parsing the
 * theme twice.
 */
@JvmInline
value class ColorRef(val raw: String) {
    /** True when this points at a palette entry, as in `@accent`. */
    val isReference: Boolean get() = raw.startsWith("@")

    /** The palette key, without the `@`. Null for a literal colour. */
    val token: String? get() = if (isReference) raw.substring(1) else null

    override fun toString(): String = raw
}

/**
 * The drawing surface a theme was authored against.
 *
 * Every coordinate in a theme is in this space, and the renderer scales the whole thing to
 * fit. That is what lets one theme file look right on a phone, a tablet and a 1920-wide
 * head unit without the author laying out three versions.
 */
data class Canvas(
    val width: Int,
    val height: Int,
    /** Margin to keep clear of rounded or clipped screen edges. */
    val safeArea: Insets = Insets.NONE,
) {
    val rect: Rect get() = Rect(0.0, 0.0, width.toDouble(), height.toDouble())
    val safeRect: Rect get() = rect.inset(safeArea)
    val aspect: Double get() = width.toDouble() / height
}

/** A palette variant, such as day or night. */
data class Mode(
    /** The palette it starts from. Only `"palette"` is meaningful in schema 1. */
    val inherit: String?,
    val overrides: Map<String, String>,
)

/** What sits behind every layer. */
sealed interface Background {
    data object None : Background
    data class Solid(val color: ColorRef) : Background
    data class Gradient(val from: ColorRef, val to: ColorRef, val angleDeg: Double) : Background
    data class Image(val src: String, val fit: Fit) : Background
}

/** How an image fills its rectangle. */
enum class Fit {
    /** Whole image visible, aspect kept, gaps possible. */
    CONTAIN,

    /** Rectangle filled, aspect kept, edges cropped. */
    COVER,

    /** Aspect ignored. */
    STRETCH,
    ;

    companion object {
        fun from(name: String?): Fit? = when (name?.lowercase()) {
            null -> CONTAIN
            "contain" -> CONTAIN
            "cover" -> COVER
            "stretch" -> STRETCH
            else -> null
        }
    }
}

enum class Orientation { HORIZONTAL, VERTICAL;
    companion object {
        fun from(name: String?): Orientation? = when (name?.lowercase()) {
            null, "horizontal" -> HORIZONTAL
            "vertical" -> VERTICAL
            else -> null
        }
    }
}

enum class TextAlign { START, CENTER, END;
    companion object {
        fun from(name: String?): TextAlign? = when (name?.lowercase()) {
            null, "start", "left" -> START
            "center", "centre" -> CENTER
            "end", "right" -> END
            else -> null
        }
    }
}

data class FontSpec(
    val size: Double = 16.0,
    val weight: Int = 400,
    val color: ColorRef = ColorRef("@text"),
    val align: TextAlign = TextAlign.START,
    /** A file inside the container's `fonts/`, or null for the system face. */
    val family: String? = null,
)

/** Tick marks on an arc or ring gauge. */
data class Ticks(
    /** Labelled divisions. */
    val major: Int = 0,
    /** Unlabelled divisions between each pair of major ones. */
    val minor: Int = 0,
    val color: ColorRef = ColorRef("@muted"),
)

data class GaugeStyle(
    val startAngleDeg: Double = 140.0,
    val sweepAngleDeg: Double = 260.0,
    val trackWidth: Double = 18.0,
    val trackColor: ColorRef = ColorRef("@surface"),
    val progressColor: ColorRef = ColorRef("@accent"),
    val ticks: Ticks = Ticks(),
    val valueFont: FontSpec = FontSpec(size = 48.0, weight = 700),
    val labelFont: FontSpec = FontSpec(size = 16.0, color = ColorRef("@muted")),
)

/**
 * A colour change that applies past a limit.
 *
 * Both bounds may be set, in which case both must hold. A threshold with neither is
 * rejected at parse time rather than silently matching everything.
 */
data class Threshold(
    val above: Double? = null,
    val below: Double? = null,
    val progressColor: ColorRef? = null,
) {
    fun matches(value: Double): Boolean {
        if (above != null && value <= above) return false
        if (below != null && value >= below) return false
        return true
    }
}

/** Anything drawn on the canvas. */
sealed class Layer {
    abstract val id: String
    abstract val z: Int
    abstract val rect: Rect
    abstract val opacity: Double

    /** The data key this layer shows, or null for decoration. */
    open val bind: String? get() = null

    data class ArcGauge(
        override val id: String,
        override val z: Int,
        override val rect: Rect,
        override val opacity: Double,
        override val bind: String,
        val min: Double,
        val max: Double,
        val unit: String,
        val style: GaugeStyle,
        val thresholds: List<Threshold>,
    ) : Layer()

    data class BarGauge(
        override val id: String,
        override val z: Int,
        override val rect: Rect,
        override val opacity: Double,
        override val bind: String,
        val min: Double,
        val max: Double,
        val unit: String,
        val orientation: Orientation,
        val style: GaugeStyle,
        val thresholds: List<Threshold>,
    ) : Layer()

    data class RingGauge(
        override val id: String,
        override val z: Int,
        override val rect: Rect,
        override val opacity: Double,
        override val bind: String,
        val min: Double,
        val max: Double,
        val unit: String,
        val style: GaugeStyle,
        val thresholds: List<Threshold>,
    ) : Layer()

    data class TextLayer(
        override val id: String,
        override val z: Int,
        override val rect: Rect,
        override val opacity: Double,
        override val bind: String?,
        /** A Java format string such as `%.1f`, or null for the key's own default. */
        val format: String?,
        val prefix: String,
        val suffix: String,
        /** Shown when the key has no current value. Never a zero. */
        val placeholder: String,
        val style: FontSpec,
    ) : Layer()

    data class ImageLayer(
        override val id: String,
        override val z: Int,
        override val rect: Rect,
        override val opacity: Double,
        val src: String,
        val fit: Fit,
        val tint: ColorRef?,
    ) : Layer()

    data class IndicatorRow(
        override val id: String,
        override val z: Int,
        override val rect: Rect,
        override val opacity: Double,
        val items: List<String>,
    ) : Layer()

    data class Panel(
        override val id: String,
        override val z: Int,
        override val rect: Rect,
        override val opacity: Double,
        val radius: Double,
        val fill: ColorRef?,
        val stroke: ColorRef?,
        val strokeWidth: Double,
        val blur: Double,
    ) : Layer()
}

/**
 * A parsed `.mcth` theme.
 *
 * Nothing in here is specific to any rendering toolkit: the model, the layout maths and
 * the data binding are all plain Kotlin, so a theme can be validated, laid out and tested
 * on a desktop JVM. Only the final drawing call needs a platform.
 */
data class Theme(
    val schema: Int,
    val id: String,
    val version: String,
    /** Display name by language tag, e.g. `ar` and `en`. */
    val name: Map<String, String>,
    val author: String?,
    val license: String?,
    val canvas: Canvas,
    val palette: Map<String, String>,
    val modes: Map<String, Mode>,
    val background: Background,
    /** Layers in draw order: lowest `z` first, authoring order breaking ties. */
    val layers: List<Layer>,
) {
    /** The display name for [lang], falling back to English, then to the id. */
    fun nameFor(lang: String): String = name[lang] ?: name["en"] ?: id

    /** Every data key this theme asks for. */
    val boundKeys: Set<String> get() = layers.mapNotNull { it.bind }.toSet()

    /**
     * The palette as it stands in [mode].
     *
     * An unknown mode name gives the base palette rather than an error: a theme written
     * before a mode existed should still render in it.
     */
    fun paletteFor(mode: String?): Map<String, String> {
        val m = modes[mode] ?: return palette
        return palette + m.overrides
    }

    /** Resolve a colour to 0xAARRGGBB, or null if the reference is unknown. */
    fun resolve(color: ColorRef, mode: String? = null): Int? {
        val token = color.token ?: return Colors.parse(color.raw)
        val literal = paletteFor(mode)[token] ?: return null
        return Colors.parse(literal)
    }

    val sortedLayers: List<Layer> get() = layers.sortedBy { it.z }

    companion object {
        const val SUPPORTED_SCHEMA = 1
        const val DEFAULT_CANVAS_WIDTH = 1440
        const val DEFAULT_CANVAS_HEIGHT = 810
    }
}

/** Hex colour parsing, platform-free. */
object Colors {
    /**
     * Parse `#RGB`, `#RRGGBB` or `#AARRGGBB` into 0xAARRGGBB.
     *
     * Returns null rather than a default colour: a typo in a theme should be reported to
     * its author, not quietly rendered as black.
     */
    fun parse(text: String): Int? {
        val h = text.trim().removePrefix("#")
        if (h.isEmpty() || h.any { it.digitToIntOrNull(16) == null }) return null
        return when (h.length) {
            3 -> {
                val r = h[0].digitToInt(16) * 17
                val g = h[1].digitToInt(16) * 17
                val b = h[2].digitToInt(16) * 17
                argb(255, r, g, b)
            }
            6 -> argb(255, h.substring(0, 2).toInt(16), h.substring(2, 4).toInt(16), h.substring(4, 6).toInt(16))
            8 -> argb(
                h.substring(0, 2).toInt(16), h.substring(2, 4).toInt(16),
                h.substring(4, 6).toInt(16), h.substring(6, 8).toInt(16),
            )
            else -> null
        }
    }

    fun argb(a: Int, r: Int, g: Int, b: Int): Int =
        (a and 0xFF shl 24) or (r and 0xFF shl 16) or (g and 0xFF shl 8) or (b and 0xFF)

    fun toHex(argb: Int): String = "#%08X".format(argb)
}
