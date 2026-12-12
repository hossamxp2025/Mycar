package dev.mycaropen.theme

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ColorsTest {

    @Test
    fun `six digits are opaque`() {
        assertEquals(Colors.argb(255, 0x35, 0xC4, 0xF0), Colors.parse("#35C4F0"))
    }

    @Test
    fun `eight digits carry their own alpha`() {
        assertEquals(Colors.argb(0x80, 0x11, 0x22, 0x33), Colors.parse("#80112233"))
    }

    @Test
    fun `three digits expand each nibble`() {
        assertEquals(Colors.parse("#FFFFFF"), Colors.parse("#FFF"))
        assertEquals(Colors.parse("#AABBCC"), Colors.parse("#ABC"))
    }

    @Test
    fun `the hash is optional and case does not matter`() {
        assertEquals(Colors.parse("#35c4f0"), Colors.parse("35C4F0"))
    }

    @Test
    fun `a bad colour is null rather than a silent default`() {
        // A typo in a theme belongs in a message to its author, not rendered as black.
        for (bad in listOf("", "#", "#GGGGGG", "#12345", "rebeccapurple", "#1234567890")) {
            assertNull(Colors.parse(bad), "expected \"$bad\" to be refused")
        }
    }

    @Test
    fun `round trips through hex`() {
        val argb = Colors.parse("#80112233")!!
        assertEquals("#80112233", Colors.toHex(argb))
    }

    @Test
    fun `a colour reference knows its token`() {
        assertTrue(ColorRef("@accent").isReference)
        assertEquals("accent", ColorRef("@accent").token)
        assertTrue(!ColorRef("#35C4F0").isReference)
        assertNull(ColorRef("#35C4F0").token)
    }

    @Test
    fun `every palette token in the fixture resolves in every mode`() {
        val t = Fixtures.loaded()
        for (mode in listOf(null, "day", "night")) {
            for (token in t.palette.keys) {
                assertTrue(
                    t.resolve(ColorRef("@$token"), mode) != null,
                    "@$token did not resolve in mode ${mode ?: "base"}",
                )
            }
        }
    }
}
