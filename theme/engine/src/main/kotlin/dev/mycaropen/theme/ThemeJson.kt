package dev.mycaropen.theme

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/** One thing wrong with a theme, pinned to where it is. */
data class ThemeError(val path: String, val message: String) {
    override fun toString(): String = "$path: $message"
}

/** The result of loading a theme. */
sealed interface ThemeLoad {
    /**
     * The theme parsed and passed every rule.
     *
     * [warnings] are things worth telling the author but not worth refusing: a layer
     * outside the safe area, a bind key nothing in this build can fill.
     */
    data class Loaded(val theme: Theme, val warnings: List<ThemeError> = emptyList()) : ThemeLoad

    /** Every problem found, not just the first. */
    data class Invalid(val errors: List<ThemeError>) : ThemeLoad {
        init { require(errors.isNotEmpty()) { "Invalid with no errors" } }

        val summary: String get() = errors.joinToString("\n") { it.toString() }
    }
}

/**
 * The `theme.json` reader.
 *
 * Written against the JSON tree rather than generated serializers on purpose. A theme is
 * authored by hand or by an editor, so the common case is a file with a mistake in it, and
 * what the author needs back is *which* layer is wrong and *why* — not a
 * `MissingFieldException` naming a Kotlin property. Mapping the tree by hand costs more
 * lines and buys every message in [ThemeError].
 *
 * Validation collects rather than throws: a theme with eight bad colour references reports
 * all eight in one pass, so the author fixes them in one sitting.
 *
 * The rule numbers in the comments are the ones in `THEME_FILE_FORMAT.md`.
 */
object ThemeJson {

    // Comments and trailing commas are still experimental in kotlinx-serialization, but a
    // theme.json is a file people edit by hand, where both are ordinary.
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = false
        allowComments = true
        allowTrailingComma = true
    }

    private val ID_PATTERN = Regex("^[a-z0-9][a-z0-9-]{1,38}$")

    /** Canvas limits from rule 4: below this is unusable, above it is a typo. */
    const val MIN_CANVAS = 320
    const val MAX_CANVAS = 7680

    val KNOWN_LAYER_TYPES: Set<String> = setOf(
        "gauge.arc", "gauge.bar", "gauge.ring", "text", "image", "indicators", "panel",
    )

    /**
     * Parse and validate [text].
     *
     * @param assets names of the files inside the container, for rule 8. Pass null when
     *   loading a bare `theme.json` with no container around it; rule 8 is then skipped and
     *   reported as a warning, while rule 9 (no escaping paths) still applies, since that
     *   is checkable from the string itself.
     */
    fun parse(text: String, assets: Set<String>? = null): ThemeLoad {
        val errors = mutableListOf<ThemeError>()
        val warnings = mutableListOf<ThemeError>()

        // ── Rule 1: it has to be JSON, and an object ────────────────────────
        val root: JsonObject = try {
            json.parseToJsonElement(text) as? JsonObject
                ?: return ThemeLoad.Invalid(listOf(ThemeError("$", "theme.json must be a JSON object")))
        } catch (e: Exception) {
            return ThemeLoad.Invalid(
                listOf(ThemeError("$", "theme.json is not valid JSON: ${e.message}")),
            )
        }

        // ── Rule 2: schema ──────────────────────────────────────────────────
        val schema = root.int("schema")
        if (schema == null) {
            errors += ThemeError(
                "$.schema",
                "required, and must be the integer ${Theme.SUPPORTED_SCHEMA}",
            )
        } else if (schema != Theme.SUPPORTED_SCHEMA) {
            errors += ThemeError(
                "$.schema",
                "unsupported schema $schema; this build reads ${Theme.SUPPORTED_SCHEMA}",
            )
        }

        // ── Rule 3: id ──────────────────────────────────────────────────────
        val id = root.str("id")
        if (id == null) {
            errors += ThemeError("$.id", "required")
        } else if (!ID_PATTERN.matches(id)) {
            errors += ThemeError(
                "$.id",
                "\"$id\" must be 2-39 characters of a-z, 0-9 and '-', starting with a letter or digit",
            )
        }

        val declaredVersion = root.str("version")
        if (declaredVersion == null) {
            warnings += ThemeError("$.version", "missing; treated as \"0\"")
        }
        val version = declaredVersion ?: "0"

        // ── name: language tag to display name ──────────────────────────────
        val name = mutableMapOf<String, String>()
        when (val n = root["name"]) {
            null -> errors += ThemeError("$.name", "required")
            is JsonObject -> n.forEach { (k, v) ->
                val s = (v as? JsonPrimitive)?.takeIf { it.isString }?.content
                if (s == null) errors += ThemeError("$.name.$k", "must be a string")
                else name[k] = s
            }
            is JsonPrimitive ->
                if (n.isString) {
                    name["en"] = n.content
                } else {
                    errors += ThemeError("$.name", "must be an object of language tag to string, or a string")
                }
            else -> errors += ThemeError("$.name", "must be an object of language tag to string")
        }
        if (name.isNotEmpty() && "en" !in name && "ar" !in name) {
            warnings += ThemeError("$.name", "no 'en' or 'ar' entry; the id will be shown instead")
        }

        // ── Rule 4: canvas ──────────────────────────────────────────────────
        val canvasObj = root["canvas"] as? JsonObject
        if (root["canvas"] != null && canvasObj == null) {
            errors += ThemeError("$.canvas", "must be an object")
        }
        if (canvasObj == null) {
            warnings += ThemeError(
                "$.canvas",
                "missing; assuming the default " +
                    "${Theme.DEFAULT_CANVAS_WIDTH}x${Theme.DEFAULT_CANVAS_HEIGHT}",
            )
        }
        val width = canvasObj?.int("width") ?: Theme.DEFAULT_CANVAS_WIDTH
        val height = canvasObj?.int("height") ?: Theme.DEFAULT_CANVAS_HEIGHT
        if (width !in MIN_CANVAS..MAX_CANVAS) {
            errors += ThemeError("$.canvas.width", "$width is outside $MIN_CANVAS..$MAX_CANVAS")
        }
        if (height !in MIN_CANVAS..MAX_CANVAS) {
            errors += ThemeError("$.canvas.height", "$height is outside $MIN_CANVAS..$MAX_CANVAS")
        }
        val safeArea = when (val sa = canvasObj?.get("safeArea")) {
            null -> Insets.NONE
            is JsonArray -> {
                val nums = sa.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull }
                if (nums.size != 4) {
                    errors += ThemeError(
                        "$.canvas.safeArea",
                        "must be 4 numbers [left, top, right, bottom]",
                    )
                    Insets.NONE
                } else {
                    Insets(nums[0], nums[1], nums[2], nums[3])
                }
            }
            else -> {
                errors += ThemeError("$.canvas.safeArea", "must be an array of 4 numbers")
                Insets.NONE
            }
        }
        val canvas = Canvas(
            width.coerceIn(MIN_CANVAS, MAX_CANVAS),
            height.coerceIn(MIN_CANVAS, MAX_CANVAS),
            safeArea,
        )

        // ── palette ─────────────────────────────────────────────────────────
        val palette = mutableMapOf<String, String>()
        when (val p = root["palette"]) {
            null -> errors += ThemeError("$.palette", "required")
            is JsonObject -> p.forEach { (k, v) ->
                val s = (v as? JsonPrimitive)?.takeIf { it.isString }?.content
                when {
                    s == null -> errors += ThemeError("$.palette.$k", "must be a colour string")
                    Colors.parse(s) == null ->
                        errors += ThemeError("$.palette.$k", "\"$s\" is not #RGB, #RRGGBB or #AARRGGBB")
                    else -> palette[k] = s
                }
            }
            else -> errors += ThemeError("$.palette", "must be an object of token to colour")
        }

        // ── modes ───────────────────────────────────────────────────────────
        val modes = mutableMapOf<String, Mode>()
        if (root["modes"] != null && root["modes"] !is JsonObject) {
            errors += ThemeError("$.modes", "must be an object of mode name to mode")
        }
        (root["modes"] as? JsonObject)?.forEach { (modeName, v) ->
            val o = v as? JsonObject
            if (o == null) {
                errors += ThemeError("$.modes.$modeName", "must be an object")
                return@forEach
            }
            val overrides = mutableMapOf<String, String>()
            (o["overrides"] as? JsonObject)?.forEach { (k, ov) ->
                val s = (ov as? JsonPrimitive)?.takeIf { it.isString }?.content
                when {
                    s == null ->
                        errors += ThemeError("$.modes.$modeName.overrides.$k", "must be a colour string")
                    Colors.parse(s) == null ->
                        errors += ThemeError(
                            "$.modes.$modeName.overrides.$k",
                            "\"$s\" is not #RGB, #RRGGBB or #AARRGGBB",
                        )
                    else -> overrides[k] = s
                }
            }
            // An override on a token the base palette never declares is almost always one
            // of two spellings of the same name, and the renderer would use it in this mode
            // and fail to resolve it in every other.
            overrides.keys.filterNot { it in palette }.forEach {
                warnings += ThemeError(
                    "$.modes.$modeName.overrides.$it",
                    "overrides a token that is not in the base palette",
                )
            }
            modes[modeName] = Mode(o.str("inherit"), overrides)
        }

        // ── background ──────────────────────────────────────────────────────
        val colorRefs = mutableListOf<Pair<String, ColorRef>>()
        val srcRefs = mutableListOf<Pair<String, String>>()
        val background = parseBackground(root["background"], errors, colorRefs, srcRefs)

        // ── Rule 5: layers ──────────────────────────────────────────────────
        val layers = mutableListOf<Layer>()
        val seenIds = mutableSetOf<String>()
        when (val ls = root["layers"]) {
            null -> warnings += ThemeError(
                "$.layers",
                "no layers; the theme will render as a background only",
            )
            is JsonArray -> ls.forEachIndexed { i, el ->
                val at = "$.layers[$i]"
                val o = el as? JsonObject
                if (o == null) {
                    errors += ThemeError(at, "must be an object")
                } else {
                    parseLayer(o, at, seenIds, errors, warnings, colorRefs, srcRefs)
                        ?.let { layers += it }
                }
            }
            else -> errors += ThemeError("$.layers", "must be an array")
        }

        // ── Rule 7: every @reference resolves ───────────────────────────────
        // Checked against the base palette plus every mode's overrides. A token declared
        // only under `modes.night` resolves at night and silently would not by day, so that
        // is a warning rather than a failure.
        val allTokens = palette.keys + modes.values.flatMap { it.overrides.keys }
        for ((at, ref) in colorRefs) {
            val token = ref.token
            if (token == null) {
                if (Colors.parse(ref.raw) == null) {
                    errors += ThemeError(at, "\"${ref.raw}\" is neither a palette reference nor a colour")
                }
            } else if (token !in allTokens) {
                errors += ThemeError(at, "@$token is not in the palette")
            } else if (token !in palette) {
                warnings += ThemeError(at, "@$token is only defined in a mode; it has no base value")
            }
        }

        // ── Rules 8 and 9: asset paths ──────────────────────────────────────
        for ((at, src) in srcRefs) {
            val problem = pathProblem(src)
            if (problem != null) {
                errors += ThemeError(at, problem)
                continue
            }
            if (assets == null) {
                warnings += ThemeError(at, "\"$src\" not checked: parsed without a container")
            } else if (src !in assets) {
                errors += ThemeError(at, "\"$src\" is not in the theme container")
            }
        }

        if (errors.isNotEmpty()) return ThemeLoad.Invalid(errors)

        val theme = Theme(
            schema = Theme.SUPPORTED_SCHEMA,
            id = id!!,
            version = version,
            name = name,
            author = root.str("author"),
            license = root.str("license"),
            canvas = canvas,
            palette = palette,
            modes = modes,
            background = background,
            layers = layers,
        )

        // Advisory passes, now that the theme is known to be well formed.
        val transform = LayoutTransform(
            canvas,
            Viewport(canvas.width.toDouble(), canvas.height.toDouble()),
        )
        transform.outsideSafeArea(theme).forEach {
            warnings += ThemeError("$.layers.$it", "extends outside the safe area; may be clipped")
        }
        transform.offCanvas(theme).forEach {
            warnings += ThemeError("$.layers.$it", "lies entirely off the canvas and will never be seen")
        }
        theme.boundKeys.filter { it in BindKeys.NOT_FROM_OBD }.forEach {
            warnings += ThemeError(
                "$.layers",
                "binds $it, which no OBD adapter supplies; it will read as unset",
            )
        }

        return ThemeLoad.Loaded(theme, warnings)
    }

    /**
     * Rule 9, as a message or null.
     *
     * A theme is untrusted input — it arrives as a file a stranger published — so a `src`
     * is checked as a path-traversal attempt, not as a typo. Backslashes are rejected along
     * with `/`, because a ZIP entry may use either and only one of them is obvious.
     */
    fun pathProblem(src: String): String? {
        if (src.isBlank()) return "empty asset path"
        if (src.startsWith("/") || src.startsWith("\\")) {
            return "\"$src\" must be relative to the container"
        }
        if (src.length > 1 && src[1] == ':') return "\"$src\" is an absolute path"
        val parts = src.split('/', '\\')
        if (parts.any { it == ".." }) return "\"$src\" escapes the container"
        if (parts.any { it.isEmpty() }) return "\"$src\" has an empty path segment"
        return null
    }

    private fun parseBackground(
        el: JsonElement?,
        errors: MutableList<ThemeError>,
        colorRefs: MutableList<Pair<String, ColorRef>>,
        srcRefs: MutableList<Pair<String, String>>,
    ): Background {
        if (el == null) return Background.None
        val o = el as? JsonObject
        if (o == null) {
            errors += ThemeError("$.background", "must be an object")
            return Background.None
        }
        return when (val type = o.str("type")) {
            null, "none" -> Background.None
            "solid" -> {
                val c = o.colorRef("color") ?: ColorRef("@bg")
                colorRefs += "$.background.color" to c
                Background.Solid(c)
            }
            "gradient" -> {
                val from = o.colorRef("from") ?: ColorRef("@bg")
                val to = o.colorRef("to") ?: ColorRef("@surface")
                colorRefs += "$.background.from" to from
                colorRefs += "$.background.to" to to
                Background.Gradient(from, to, o.dbl("angle") ?: 180.0)
            }
            "image" -> {
                val src = o.str("src")
                if (src == null) {
                    errors += ThemeError("$.background.src", "required for an image background")
                    Background.None
                } else {
                    srcRefs += "$.background.src" to src
                    val fit = Fit.from(o.str("fit"))
                    if (fit == null) {
                        errors += ThemeError("$.background.fit", "must be contain, cover or stretch")
                        Background.Image(src, Fit.COVER)
                    } else {
                        Background.Image(src, fit)
                    }
                }
            }
            else -> {
                errors += ThemeError("$.background.type", "unknown type \"$type\"")
                Background.None
            }
        }
    }

    private fun parseLayer(
        o: JsonObject,
        at: String,
        seenIds: MutableSet<String>,
        errors: MutableList<ThemeError>,
        warnings: MutableList<ThemeError>,
        colorRefs: MutableList<Pair<String, ColorRef>>,
        srcRefs: MutableList<Pair<String, String>>,
    ): Layer? {
        // Rule 5a: a unique id. Without one nothing downstream — an error message, an
        // editor selection, a layer the user wants hidden — can name this layer.
        val id = o.str("id")
        if (id == null) {
            errors += ThemeError("$at.id", "required")
            return null
        }
        if (!seenIds.add(id)) {
            errors += ThemeError("$at.id", "duplicate layer id \"$id\"")
            return null
        }

        // Rule 5b: a known type.
        val type = o.str("type")
        if (type == null) {
            errors += ThemeError("$at.type", "required")
            return null
        }
        if (type !in KNOWN_LAYER_TYPES) {
            errors += ThemeError(
                "$at.type",
                "unknown layer type \"$type\"; expected one of " +
                    KNOWN_LAYER_TYPES.sorted().joinToString(", "),
            )
            return null
        }

        // Rule 5c: a rect of four finite numbers, not inverted.
        val rect = parseRect(o["rect"], "$at.rect", errors) ?: return null

        val z = o.int("z") ?: 0
        val rawOpacity = o.dbl("opacity") ?: 1.0
        if (rawOpacity < 0.0 || rawOpacity > 1.0) {
            errors += ThemeError("$at.opacity", "$rawOpacity is outside 0..1")
        }
        val opacity = rawOpacity.coerceIn(0.0, 1.0)

        // Rule 6: the bind key, where the type requires one.
        val bind = o.str("bind")
        if (bind != null && !BindKeys.isKnown(bind)) {
            errors += ThemeError("$at.bind", "unknown bind key \"$bind\"")
            return null
        }
        if (type.startsWith("gauge.") && bind == null) {
            errors += ThemeError("$at.bind", "required for a $type layer")
            return null
        }

        return when (type) {
            "gauge.arc", "gauge.ring", "gauge.bar" -> {
                val style = parseGaugeStyle(o["style"] as? JsonObject, "$at.style", errors, colorRefs)
                val thresholds = parseThresholds(o["thresholds"], "$at.thresholds", errors, colorRefs)
                val (min, max) = parseRange(o, at, bind!!, errors, warnings)
                val unit = o.str("unit") ?: BindKeys.unitFor(bind) ?: ""
                when (type) {
                    "gauge.arc" ->
                        Layer.ArcGauge(id, z, rect, opacity, bind, min, max, unit, style, thresholds)
                    "gauge.ring" ->
                        Layer.RingGauge(id, z, rect, opacity, bind, min, max, unit, style, thresholds)
                    else -> {
                        val orientation = Orientation.from(o.str("orientation"))
                        if (orientation == null) {
                            errors += ThemeError("$at.orientation", "must be horizontal or vertical")
                            null
                        } else {
                            Layer.BarGauge(
                                id, z, rect, opacity, bind, min, max, unit,
                                orientation, style, thresholds,
                            )
                        }
                    }
                }
            }

            "text" -> {
                val font = parseFont(o["style"] as? JsonObject, "$at.style", errors, colorRefs)
                val format = o.str("format")
                if (format != null && bind == null) {
                    warnings += ThemeError("$at.format", "a format with no bind has nothing to format")
                }
                Layer.TextLayer(
                    id, z, rect, opacity, bind,
                    format = format,
                    prefix = o.str("prefix") ?: "",
                    suffix = o.str("suffix") ?: "",
                    placeholder = o.str("placeholder") ?: ThemeBinder.NO_VALUE,
                    style = font,
                )
            }

            "image" -> {
                val src = o.str("src")
                if (src == null) {
                    errors += ThemeError("$at.src", "required for an image layer")
                    null
                } else {
                    srcRefs += "$at.src" to src
                    val fit = Fit.from(o.str("fit"))
                    if (fit == null) {
                        errors += ThemeError("$at.fit", "must be contain, cover or stretch")
                        null
                    } else {
                        val tint = o.colorRef("tint")
                        if (tint != null) colorRefs += "$at.tint" to tint
                        Layer.ImageLayer(id, z, rect, opacity, src, fit, tint)
                    }
                }
            }

            "indicators" -> {
                if (o["items"] != null && o["items"] !is JsonArray) {
                    errors += ThemeError("$at.items", "must be an array of indicator names")
                    null
                } else {
                    val items = (o["items"] as? JsonArray)
                        ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                        ?: emptyList()
                    if (items.isEmpty()) warnings += ThemeError("$at.items", "no indicators listed")
                    Layer.IndicatorRow(id, z, rect, opacity, items)
                }
            }

            "panel" -> {
                val fill = o.colorRef("fill")
                val stroke = o.colorRef("stroke")
                if (fill != null) colorRefs += "$at.fill" to fill
                if (stroke != null) colorRefs += "$at.stroke" to stroke
                Layer.Panel(
                    id, z, rect, opacity,
                    radius = o.dbl("radius") ?: 0.0,
                    fill = fill,
                    stroke = stroke,
                    strokeWidth = o.dbl("strokeWidth") ?: 1.0,
                    blur = o.dbl("blur") ?: 0.0,
                )
            }

            // Unreachable: the type was checked against KNOWN_LAYER_TYPES above.
            else -> null
        }
    }

    /**
     * The gauge's value range.
     *
     * Falls back to the bind key's own display range when the author omits one, rather than
     * to 0..100, which would put a 2800 rpm needle hard against the stop.
     */
    private fun parseRange(
        o: JsonObject,
        at: String,
        bind: String,
        errors: MutableList<ThemeError>,
        warnings: MutableList<ThemeError>,
    ): Pair<Double, Double> {
        val fallback = BindKeys.displayRange(bind)
        val min = o.dbl("min") ?: fallback?.start ?: 0.0
        val max = o.dbl("max") ?: fallback?.endInclusive ?: 100.0
        if (o["min"] == null || o["max"] == null) {
            warnings += ThemeError(at, "incomplete range; using $min..$max for $bind")
        }
        if (max <= min) {
            errors += ThemeError("$at.max", "max ($max) must be greater than min ($min)")
        }
        return min to max
    }

    private fun parseRect(el: JsonElement?, at: String, errors: MutableList<ThemeError>): Rect? {
        val arr = el as? JsonArray
        if (arr == null) {
            errors += ThemeError(at, "required: [left, top, right, bottom]")
            return null
        }
        if (arr.size != 4) {
            errors += ThemeError(at, "must have exactly 4 numbers, found ${arr.size}")
            return null
        }
        val nums = arr.map { (it as? JsonPrimitive)?.doubleOrNull }
        if (nums.any { it == null || !it.isFinite() }) {
            errors += ThemeError(at, "all 4 values must be finite numbers")
            return null
        }
        val l = nums[0]!!
        val t = nums[1]!!
        val r = nums[2]!!
        val b = nums[3]!!
        if (r <= l) {
            errors += ThemeError(at, "right ($r) must be greater than left ($l)")
            return null
        }
        if (b <= t) {
            errors += ThemeError(at, "bottom ($b) must be greater than top ($t)")
            return null
        }
        return Rect(l, t, r, b)
    }

    private fun parseGaugeStyle(
        o: JsonObject?,
        at: String,
        errors: MutableList<ThemeError>,
        colorRefs: MutableList<Pair<String, ColorRef>>,
    ): GaugeStyle {
        val d = GaugeStyle()
        if (o == null) return d

        val track = o.colorRef("trackColor") ?: d.trackColor
        val progress = o.colorRef("progressColor") ?: d.progressColor
        colorRefs += "$at.trackColor" to track
        colorRefs += "$at.progressColor" to progress

        val ticks = when (val t = o["ticks"]) {
            null -> d.ticks
            is JsonObject -> {
                val color = t.colorRef("color") ?: d.ticks.color
                colorRefs += "$at.ticks.color" to color
                val major = t.int("major") ?: 0
                val minor = t.int("minor") ?: 0
                if (major < 0 || minor < 0) {
                    errors += ThemeError("$at.ticks", "major and minor counts cannot be negative")
                }
                Ticks(major.coerceAtLeast(0), minor.coerceAtLeast(0), color)
            }
            is JsonPrimitive -> {
                // A bare count is a convenience the editor emits; read it as majors.
                val n = t.intOrNull
                if (n == null) {
                    errors += ThemeError("$at.ticks", "must be an object or a tick count")
                    d.ticks
                } else {
                    Ticks(n.coerceAtLeast(0), 0, d.ticks.color)
                }
            }
            else -> {
                errors += ThemeError("$at.ticks", "must be an object or a tick count")
                d.ticks
            }
        }

        val sweep = o.dbl("sweepAngle") ?: d.sweepAngleDeg
        if (sweep <= 0.0 || sweep > 360.0) {
            errors += ThemeError("$at.sweepAngle", "$sweep must be greater than 0 and at most 360")
        }
        val trackWidth = o.dbl("trackWidth") ?: d.trackWidth
        if (trackWidth <= 0.0) {
            errors += ThemeError("$at.trackWidth", "$trackWidth must be positive")
        }

        return GaugeStyle(
            startAngleDeg = o.dbl("startAngle") ?: d.startAngleDeg,
            sweepAngleDeg = if (sweep > 0.0) sweep else d.sweepAngleDeg,
            trackWidth = if (trackWidth > 0.0) trackWidth else d.trackWidth,
            trackColor = track,
            progressColor = progress,
            ticks = ticks,
            valueFont = parseFont(
                o["valueFont"] as? JsonObject, "$at.valueFont", errors, colorRefs, d.valueFont,
            ),
            labelFont = parseFont(
                o["labelFont"] as? JsonObject, "$at.labelFont", errors, colorRefs, d.labelFont,
            ),
        )
    }

    private fun parseFont(
        o: JsonObject?,
        at: String,
        errors: MutableList<ThemeError>,
        colorRefs: MutableList<Pair<String, ColorRef>>,
        default: FontSpec = FontSpec(),
    ): FontSpec {
        if (o == null) {
            colorRefs += "$at.color" to default.color
            return default
        }
        val color = o.colorRef("color") ?: default.color
        colorRefs += "$at.color" to color
        val size = o.dbl("size") ?: default.size
        if (size <= 0.0) errors += ThemeError("$at.size", "$size must be positive")
        val align = TextAlign.from(o.str("align"))
        if (align == null) errors += ThemeError("$at.align", "must be start, center or end")
        return FontSpec(
            size = if (size > 0.0) size else default.size,
            weight = (o.int("weight") ?: default.weight).coerceIn(100, 900),
            color = color,
            align = align ?: default.align,
            family = o.str("family"),
        )
    }

    private fun parseThresholds(
        el: JsonElement?,
        at: String,
        errors: MutableList<ThemeError>,
        colorRefs: MutableList<Pair<String, ColorRef>>,
    ): List<Threshold> {
        if (el == null) return emptyList()
        val arr = el as? JsonArray
        if (arr == null) {
            errors += ThemeError(at, "must be an array")
            return emptyList()
        }
        return arr.mapIndexedNotNull { i, item ->
            val o = item as? JsonObject
            if (o == null) {
                errors += ThemeError("$at[$i]", "must be an object")
                return@mapIndexedNotNull null
            }
            val above = o.dbl("above")
            val below = o.dbl("below")
            // A threshold with neither bound matches every value and would silently repaint
            // the whole gauge. Rejected rather than ignored.
            if (above == null && below == null) {
                errors += ThemeError("$at[$i]", "needs 'above', 'below' or both")
                return@mapIndexedNotNull null
            }
            if (above != null && below != null && above >= below) {
                errors += ThemeError("$at[$i]", "above ($above) and below ($below) leave no range")
                return@mapIndexedNotNull null
            }
            val color = o.colorRef("progressColor")
            if (color != null) colorRefs += "$at[$i].progressColor" to color
            Threshold(above, below, color)
        }
    }

    // ── small tree helpers ──────────────────────────────────────────────────
    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.dbl(key: String): Double? =
        (this[key] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }

    private fun JsonObject.colorRef(key: String): ColorRef? = str(key)?.let { ColorRef(it) }
}
