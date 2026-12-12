package dev.mycaropen.theme

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class McthReaderTest {

    private fun ok(bytes: ByteArray): McthPackage {
        val r = McthReader.read(bytes)
        assertIs<McthResult.Ok>(r, "expected the container to load")
        return r.pkg
    }

    private fun failed(bytes: ByteArray): List<ThemeError> {
        val r = McthReader.read(bytes)
        assertIs<McthResult.Failed>(r, "expected the container to be refused")
        return r.errors
    }

    private val goodContainer = Fixtures.container(
        mapOf(
            "theme.json" to Fixtures.bytes(Fixtures.THEME_WITH_IMAGE),
            "preview.png" to Fixtures.fakePng(1024),
            "images/logo.png" to Fixtures.fakePng(512),
        ),
    )

    // ── the happy path ──────────────────────────────────────────────────────

    @Test
    fun `a well formed container loads with its assets`() {
        val pkg = ok(goodContainer)
        assertEquals("with-logo", pkg.theme.id)
        assertNotNull(pkg.preview)
        assertEquals(listOf("images/logo.png"), pkg.imageNames)
        assertEquals(512, pkg.asset("images/logo.png")!!.size)
        assertTrue(pkg.uncompressedBytes > 0)
    }

    @Test
    fun `assets satisfy rule 8 from inside the container`() {
        // The same manifest without the image present must fail; with it, it loads.
        val withoutImage = Fixtures.container(
            mapOf("theme.json" to Fixtures.bytes(Fixtures.THEME_WITH_IMAGE)),
        )
        assertTrue(failed(withoutImage).any { it.message.contains("images/logo.png") })
        ok(goodContainer)
    }

    @Test
    fun `a bare manifest can be read without a container`() {
        val r = McthReader.readManifest(Fixtures.MINIMAL)
        assertIs<ThemeLoad.Loaded>(r)
    }

    // ── rule 1, the container's half ────────────────────────────────────────

    @Test
    fun `a container with no manifest is refused`() {
        val bytes = Fixtures.container(mapOf("preview.png" to Fixtures.fakePng()))
        assertContains(failed(bytes).single().message, "no theme.json")
    }

    @Test
    fun `a file that is not a ZIP is refused rather than thrown out of`() {
        // A truncated download should not take the app down with it.
        val errs = failed("not a zip at all, just text".toByteArray())
        assertTrue(errs.isNotEmpty())
    }

    // ── rule 10 and the limits around it ────────────────────────────────────

    @Test
    fun `a container past the size cap is refused before it is parsed`() {
        val oversize = ByteArray((McthReader.MAX_CONTAINER_BYTES + 1).toInt())
        val errs = failed(oversize)
        assertContains(errs.single().message, "the limit is ${McthReader.MAX_CONTAINER_BYTES}")
    }

    @Test
    fun `a zip bomb is refused on what it expands to, not on its file size`() {
        // ~40 MB of zeros compresses to a few tens of kilobytes. A reader that trusts the
        // file size reads all of it into the heap.
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("theme.json"))
            zip.write(Fixtures.bytes(Fixtures.MINIMAL))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("images/huge.png"))
            val chunk = ByteArray(1024 * 1024)
            repeat(80) { zip.write(chunk) }
            zip.closeEntry()
        }
        val bytes = out.toByteArray()
        assertTrue(
            bytes.size < McthReader.MAX_CONTAINER_BYTES,
            "the compressed file is small, which is the whole problem",
        )
        assertTrue(failed(bytes).any { it.message.contains("expand past") })
    }

    @Test
    fun `a container with too many entries is refused`() {
        val entries = buildMap {
            put("theme.json", Fixtures.bytes(Fixtures.MINIMAL))
            repeat(McthReader.MAX_ENTRIES + 10) { put("images/f$it.png", ByteArray(4)) }
        }
        assertTrue(failed(Fixtures.container(entries)).any { it.message.contains("more than") })
    }

    // ── rule 9, enforced on entry names too ─────────────────────────────────

    @Test
    fun `an entry whose name escapes the container is refused`() {
        // Nothing is written to disk here, but an entry named ../../theme.json would
        // otherwise shadow the real manifest in the asset map.
        val bytes = Fixtures.container(
            mapOf(
                "theme.json" to Fixtures.bytes(Fixtures.MINIMAL),
                "../escaped.png" to Fixtures.fakePng(),
            ),
        )
        assertTrue(failed(bytes).any { it.message.contains("escapes the container") })
    }

    @Test
    fun `an absolute entry name is refused`() {
        val bytes = Fixtures.container(
            mapOf(
                "theme.json" to Fixtures.bytes(Fixtures.MINIMAL),
                "/tmp/evil.png" to Fixtures.fakePng(),
            ),
        )
        assertTrue(failed(bytes).any { it.path.contains("evil.png") })
    }

    // ── warnings ────────────────────────────────────────────────────────────

    @Test
    fun `a container with no preview loads with a warning`() {
        val bytes = Fixtures.container(
            mapOf(
                "theme.json" to Fixtures.bytes(Fixtures.THEME_WITH_IMAGE),
                "images/logo.png" to Fixtures.fakePng(),
            ),
        )
        val pkg = ok(bytes)
        assertNull(pkg.preview)
        assertTrue(pkg.warnings.any { it.message.contains("no preview.png") })
    }

    @Test
    fun `an asset nothing references is reported as dead weight`() {
        val bytes = Fixtures.container(
            mapOf(
                "theme.json" to Fixtures.bytes(Fixtures.THEME_WITH_IMAGE),
                "preview.png" to Fixtures.fakePng(),
                "images/logo.png" to Fixtures.fakePng(),
                "images/unused.png" to Fixtures.fakePng(),
            ),
        )
        val pkg = ok(bytes)
        assertTrue(pkg.warnings.any { it.path.contains("unused.png") && it.message.contains("not referenced") })
        assertTrue(
            pkg.warnings.none { it.path.contains("preview.png") && it.message.contains("not referenced") },
            "the preview is referenced by the picker, not by a layer",
        )
    }

    // ── what the theme points at ────────────────────────────────────────────

    @Test
    fun `referenced assets include backgrounds, images and fonts`() {
        val text = Fixtures.VALID_THEME
            .replace(
                "\"background\": { \"type\": \"gradient\", \"from\": \"@bg\", \"to\": \"@surface\", \"angle\": 160 }",
                "\"background\": { \"type\": \"image\", \"src\": \"images/bg.jpg\", \"fit\": \"cover\" }",
            )
            .replace(
                "\"valueFont\": { \"size\": 96, \"weight\": 700, \"color\": \"@text\", \"align\": \"center\" }",
                "\"valueFont\": { \"size\": 96, \"color\": \"@text\", \"family\": \"fonts/Display.ttf\" }",
            )
        val theme = Fixtures.loaded(text)
        val refs = McthReader.referencedAssets(theme)
        assertTrue("images/bg.jpg" in refs)
        assertTrue("fonts/Display.ttf" in refs)
    }
}
