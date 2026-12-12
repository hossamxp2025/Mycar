package dev.mycaropen.theme

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/** A theme container that was read successfully. */
data class McthPackage(
    val theme: Theme,
    val warnings: List<ThemeError>,
    /** Every non-manifest file, by its path inside the container. */
    val assets: Map<String, ByteArray>,
    /** `preview.png` if the container carried one. */
    val preview: ByteArray?,
    /** Total uncompressed size of everything read, in bytes. */
    val uncompressedBytes: Long,
) {
    fun asset(path: String): ByteArray? = assets[path]

    val imageNames: List<String> get() = assets.keys.filter { it.startsWith("images/") }.sorted()
    val fontNames: List<String> get() = assets.keys.filter { it.startsWith("fonts/") }.sorted()
}

/** The outcome of reading a `.mcth` file. */
sealed interface McthResult {
    data class Ok(val pkg: McthPackage) : McthResult
    data class Failed(val errors: List<ThemeError>) : McthResult {
        val summary: String get() = errors.joinToString("\n") { it.toString() }
    }
}

/**
 * Reader for the `.mcth` theme container: a ZIP holding `theme.json` and its assets.
 *
 * A theme is a file a stranger published, so this is parsing untrusted input, and the
 * limits below are the point of the class rather than trimmings on it:
 *
 * - [MAX_CONTAINER_BYTES] caps the file on disk (format rule 10).
 * - [MAX_UNCOMPRESSED_BYTES] caps what it expands to, which the file size does not bound:
 *   a few kilobytes of zeros compress to almost nothing and expand to gigabytes, and a
 *   reader that trusts the file size happily fills the heap.
 * - [MAX_ENTRIES] caps the entry count, against a container of a million empty files.
 * - Entry names are checked for path traversal even though nothing is written to disk,
 *   because an asset named `../../theme.json` would otherwise shadow the real manifest in
 *   the asset map.
 *
 * Declared sizes in the ZIP header are not trusted; bytes are counted as they are read.
 */
object McthReader {

    /** Format rule 10. */
    const val MAX_CONTAINER_BYTES: Long = 20L * 1024 * 1024

    /** What the container may expand to. Generous for images, far short of a zip bomb. */
    const val MAX_UNCOMPRESSED_BYTES: Long = 64L * 1024 * 1024

    const val MAX_ENTRIES = 512

    const val MANIFEST = "theme.json"
    const val PREVIEW = "preview.png"

    /** Recommended preview dimensions, for the editor to check against. */
    const val PREVIEW_WIDTH = 480
    const val PREVIEW_HEIGHT = 270

    fun read(file: File): McthResult {
        if (!file.isFile) {
            return McthResult.Failed(listOf(ThemeError(file.name, "not a file")))
        }
        if (file.length() > MAX_CONTAINER_BYTES) {
            return McthResult.Failed(
                listOf(
                    ThemeError(
                        file.name,
                        "container is ${file.length()} bytes; the limit is $MAX_CONTAINER_BYTES",
                    ),
                ),
            )
        }
        return file.inputStream().buffered().use { read(it) }
    }

    fun read(bytes: ByteArray): McthResult {
        if (bytes.size > MAX_CONTAINER_BYTES) {
            return McthResult.Failed(
                listOf(
                    ThemeError(
                        "container",
                        "container is ${bytes.size} bytes; the limit is $MAX_CONTAINER_BYTES",
                    ),
                ),
            )
        }
        return read(ByteArrayInputStream(bytes))
    }

    /**
     * Read a container from [stream].
     *
     * The caller owns the stream; it is read to its end but not closed.
     */
    fun read(stream: InputStream): McthResult {
        val errors = mutableListOf<ThemeError>()
        val assets = mutableMapOf<String, ByteArray>()
        var manifest: String? = null
        var preview: ByteArray? = null
        var total = 0L
        var count = 0

        try {
            val zip = ZipInputStream(stream)
            while (true) {
                val entry: ZipEntry = zip.nextEntry ?: break
                if (entry.isDirectory) {
                    zip.closeEntry()
                    continue
                }
                if (++count > MAX_ENTRIES) {
                    errors += ThemeError("container", "more than $MAX_ENTRIES files in the container")
                    break
                }
                val name = entry.name.replace('\\', '/')
                val problem = ThemeJson.pathProblem(name)
                if (problem != null) {
                    errors += ThemeError("container/$name", problem)
                    zip.closeEntry()
                    continue
                }
                if (name in assets || name == manifest) {
                    errors += ThemeError("container/$name", "appears twice in the container")
                    zip.closeEntry()
                    continue
                }

                val remaining = MAX_UNCOMPRESSED_BYTES - total
                val data = readCapped(zip, remaining)
                if (data == null) {
                    errors += ThemeError(
                        "container",
                        "contents expand past $MAX_UNCOMPRESSED_BYTES bytes; refusing to read further",
                    )
                    break
                }
                total += data.size
                zip.closeEntry()

                when (name) {
                    MANIFEST -> manifest = data.toString(Charsets.UTF_8)
                    PREVIEW -> {
                        preview = data
                        assets[name] = data
                    }
                    else -> assets[name] = data
                }
            }
        } catch (e: Exception) {
            // A truncated or corrupt ZIP lands here. Report it as a container problem
            // rather than letting the exception out: a bad download should not take the
            // app down with it.
            errors += ThemeError("container", "cannot be read as a ZIP: ${e.message}")
        }

        // Rule 1, the half of it this class owns: the manifest has to be there.
        if (manifest == null) {
            errors += ThemeError("container", "no $MANIFEST in the container")
        }
        if (errors.isNotEmpty()) return McthResult.Failed(errors)

        return when (val load = ThemeJson.parse(manifest!!, assets.keys)) {
            is ThemeLoad.Invalid -> McthResult.Failed(load.errors)
            is ThemeLoad.Loaded -> {
                val warnings = load.warnings.toMutableList()
                if (preview == null) {
                    warnings += ThemeError(
                        "container",
                        "no $PREVIEW; the theme will have no thumbnail in the picker",
                    )
                }
                // Assets nobody references are dead weight in a file that has a size limit.
                val referenced = referencedAssets(load.theme)
                assets.keys
                    .filter { it != PREVIEW && it !in referenced }
                    .sorted()
                    .forEach { warnings += ThemeError("container/$it", "not referenced by any layer") }
                McthResult.Ok(
                    McthPackage(load.theme, warnings, assets, preview, total),
                )
            }
        }
    }

    /** Every asset path the theme points at, including fonts named by a layer's style. */
    fun referencedAssets(theme: Theme): Set<String> {
        val out = mutableSetOf<String>()
        (theme.background as? Background.Image)?.let { out += it.src }
        for (l in theme.layers) {
            when (l) {
                is Layer.ImageLayer -> out += l.src
                is Layer.TextLayer -> l.style.family?.let { out += it }
                is Layer.ArcGauge -> out += fontsOf(l.style)
                is Layer.RingGauge -> out += fontsOf(l.style)
                is Layer.BarGauge -> out += fontsOf(l.style)
                else -> Unit
            }
        }
        return out
    }

    private fun fontsOf(style: GaugeStyle): Set<String> =
        setOfNotNull(style.valueFont.family, style.labelFont.family)

    /**
     * Read at most [limit] bytes, or null if the entry is larger.
     *
     * Deliberately ignores `ZipEntry.getSize()`: that value comes from the archive and a
     * hostile one can lie about it.
     */
    private fun readCapped(stream: InputStream, limit: Long): ByteArray? {
        if (limit <= 0) return null
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var read = 0L
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            read += n
            if (read > limit) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /**
     * Load a bare `theme.json`, with no container.
     *
     * For tests and for the editor's own preview, where the assets are not packed yet.
     * Rule 8 cannot be checked without a container and is reported as a warning.
     */
    fun readManifest(text: String): ThemeLoad = ThemeJson.parse(text, assets = null)
}
