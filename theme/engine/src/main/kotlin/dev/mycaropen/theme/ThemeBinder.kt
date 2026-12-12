package dev.mycaropen.theme

import dev.mycaropen.obd.protocol.VehicleSnapshot
import java.util.Locale

/**
 * What one layer should show right now.
 *
 * [value] is null when there is no current reading. Every consumer must handle that case
 * rather than substitute a number: see [ThemeBinder].
 */
data class BoundValue(
    val key: String,
    val value: Double?,
    /** The rendered string, already formatted, prefixed and suffixed. */
    val text: String,
    /** True when a reading existed but has aged past its freshness window. */
    val stale: Boolean,
) {
    val hasValue: Boolean get() = value != null

    /** Where [value] sits in `min..max`, or null with no value. */
    fun fraction(min: Double, max: Double): Double? =
        value?.let { Gauges.fraction(it, min, max) }
}

/**
 * Everything a frame needs to draw, with the data already resolved.
 *
 * Produced once per frame and then read-only, so the renderer does no lookups and cannot
 * see the snapshot change halfway down the layer list.
 */
data class BoundFrame(
    val theme: Theme,
    val transform: LayoutTransform,
    val mode: String?,
    /** By layer id. Decorative layers are absent. */
    val values: Map<String, BoundValue>,
    val milOn: Boolean,
    val dtcCount: Int,
    val connected: Boolean,
) {
    operator fun get(layer: Layer): BoundValue? = values[layer.id]

    /** The resolved colour for [ref], or null when the reference is unknown. */
    fun color(ref: ColorRef): Int? = theme.resolve(ref, mode)

    /** The progress colour for a gauge layer, with its thresholds applied. */
    fun progressColor(layer: Layer, style: GaugeStyle, thresholds: List<Threshold>): ColorRef {
        val v = values[layer.id]?.value ?: return style.progressColor
        return Gauges.progressColor(v, style, thresholds)
    }
}

/**
 * Joins a [Theme] to live vehicle data.
 *
 * The one rule that matters here: **a missing value never renders as a number.** A
 * dashboard showing 0 km/h because the speed PID timed out is not a blank gauge, it is a
 * lie, and the driver has no way to tell the two apart. So every unresolved key renders as
 * [NO_VALUE] and reports `value == null`, and it is the renderer's job to grey the needle
 * rather than park it at zero.
 *
 * Keys arrive from three places: `vehicle.*` from the snapshot's PID readings, two keys
 * derived from the snapshot as a whole, and everything else from the extras the app
 * supplies. Nothing here talks to a transport or a clock of its own — `now` is passed in —
 * so a whole frame can be asserted in a unit test.
 */
object ThemeBinder {

    /** What a layer shows when its key has no current value. */
    const val NO_VALUE = "--"

    /**
     * Resolve every bound layer in [theme].
     *
     * @param now the clock reading this frame is drawn at, in the same base as the
     *   snapshot's timestamps.
     * @param extras numeric values the OBD engine does not supply: trip computer, TPMS,
     *   weather.
     * @param texts strings for keys that are not numbers at all, such as `env.time`.
     *   A text entry wins over a number for the same key.
     */
    fun bind(
        theme: Theme,
        viewport: Viewport,
        snapshot: VehicleSnapshot,
        now: Long,
        mode: String? = null,
        extras: Map<String, Double> = emptyMap(),
        texts: Map<String, String> = emptyMap(),
    ): BoundFrame {
        val values = mutableMapOf<String, BoundValue>()
        for (layer in theme.layers) {
            val key = layer.bind ?: continue
            values[layer.id] = resolve(layer, key, snapshot, now, extras, texts)
        }
        return BoundFrame(
            theme = theme,
            transform = LayoutTransform(theme.canvas, viewport),
            mode = mode,
            values = values,
            milOn = snapshot.milOn,
            dtcCount = snapshot.dtcs.size,
            connected = snapshot.connectedSince != null,
        )
    }

    private fun resolve(
        layer: Layer,
        key: String,
        snapshot: VehicleSnapshot,
        now: Long,
        extras: Map<String, Double>,
        texts: Map<String, String>,
    ): BoundValue {
        // A text entry short-circuits everything: env.time is "14:32", not a number, and
        // formatting it as one would be nonsense.
        texts[key]?.let { return BoundValue(key, null, decorate(layer, it), stale = false) }

        val fromSnapshot = numberFor(key, snapshot, now)
        val value = fromSnapshot ?: extras[key]

        // Distinguish "nothing has ever been read" from "a reading exists but has aged
        // out": only the second is staleness, and only the second means the link was once
        // working.
        val stale = value == null && snapshot[key] != null

        if (value == null || !value.isFinite()) {
            return BoundValue(key, null, placeholderFor(layer), stale)
        }
        return BoundValue(key, value, decorate(layer, format(layer, key, value)), stale = false)
    }

    /**
     * The numeric value of [key] from the snapshot, respecting freshness.
     *
     * `vehicle.dtcCount` is counted from the stored codes rather than read from a PID, and
     * is always current: zero codes is a real answer, not a missing one, once a connection
     * exists.
     */
    private fun numberFor(key: String, snapshot: VehicleSnapshot, now: Long): Double? = when (key) {
        "vehicle.dtcCount" ->
            if (snapshot.connectedSince == null) null else snapshot.dtcs.size.toDouble()
        else -> snapshot.fresh(key, now)
    }

    private fun placeholderFor(layer: Layer): String =
        if (layer is Layer.TextLayer) layer.placeholder else NO_VALUE

    /** Apply the layer's prefix and suffix, where it has them. */
    private fun decorate(layer: Layer, body: String): String =
        if (layer is Layer.TextLayer) layer.prefix + body + layer.suffix else body

    /**
     * Format [value] for [layer].
     *
     * The locale is fixed to [Locale.ROOT] deliberately. On a device set to Arabic, the
     * default locale renders digits as Arabic-Indic numerals and uses a different decimal
     * separator, so the same theme would show `١٢٠` on one head unit and `120` on another,
     * and a gauge face's printed ticks would not match its readout. Localising the digits
     * is a decision for the UI layer, with the author's font in hand — not something to let
     * the platform do by accident.
     */
    private fun format(layer: Layer, key: String, value: Double): String {
        val pattern = (layer as? Layer.TextLayer)?.format ?: BindKeys.defaultFormat(key)
        return try {
            String.format(Locale.ROOT, pattern, value)
        } catch (_: IllegalArgumentException) {
            // A bad format string is the author's mistake, caught at load time by the
            // editor; at render time, show the number rather than crash the dashboard.
            String.format(Locale.ROOT, "%.1f", value)
        }
    }

    /**
     * Every key [theme] binds that nothing in [available] can fill.
     *
     * For the editor: it is the difference between a theme that will work on this car and
     * one with three dead gauges on it.
     */
    fun unsatisfiedKeys(theme: Theme, available: Set<String>): Set<String> =
        theme.boundKeys.filterNot { it in available }.toSet()
}
