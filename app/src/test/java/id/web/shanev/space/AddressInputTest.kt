package id.web.shanev.space

import id.web.shanev.space.domain.AddressAction
import id.web.shanev.space.domain.AddressInput
import id.web.shanev.space.domain.UrlResult
import id.web.shanev.space.domain.UrlValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AddressInputTest {

    private fun load(input: String): String {
        val action = AddressInput.resolve(input)
        assertTrue("$input -> $action", action is AddressAction.Load)
        return (action as AddressAction.Load).url
    }

    @Test
    fun `domain path query fragment`() {
        assertEquals(
            "https://example.com/a/b?x=1#frag",
            load("example.com/a/b?x=1#frag")
        )
    }

    @Test
    fun `localhost and private ip default to http with port`() {
        assertEquals("http://localhost:8080/app", load("localhost:8080/app"))
        assertEquals("http://192.168.1.5:3000/", load("192.168.1.5:3000"))
        assertEquals("http://127.0.0.1:11434/", load("127.0.0.1:11434"))
    }

    @Test
    fun `public ip and ipv6`() {
        assertEquals("https://8.8.8.8/", load("8.8.8.8"))
        assertEquals("http://[::1]:8080/", load("[::1]:8080"))
    }

    @Test
    fun `scheme relative and explicit schemes`() {
        assertEquals("https://example.com/x", load("//example.com/x"))
        assertEquals("http://example.com/", load("http://example.com"))
    }

    @Test
    fun `idn becomes punycode`() {
        val url = load("münchen.de")
        assertTrue(url, url.startsWith("https://xn--"))
    }

    @Test
    fun `custom schemes go external`() {
        assertTrue(
            AddressInput.resolve("tel:+628123") is AddressAction.External
        )
        assertTrue(
            AddressInput.resolve("whatsapp://send?phone=1")
                is AddressAction.External
        )
        assertTrue(
            AddressInput.resolve("intent://x#Intent;scheme=https;end")
                is AddressAction.External
        )
    }

    @Test
    fun `phrases search, dangerous schemes search`() {
        assertTrue(
            AddressInput.resolve("cara membuat kopi")
                is AddressAction.Search
        )
        assertTrue(
            AddressInput.resolve("javascript:alert(1)")
                is AddressAction.Search
        )
        assertTrue(
            AddressInput.resolve("file:///etc/passwd")
                is AddressAction.Search
        )
    }

    @Test
    fun `extract url from shared text`() {
        assertEquals(
            "https://example.com/a?b=1",
            AddressInput.extractUrl("lihat ini https://example.com/a?b=1.")
        )
        assertEquals(null, AddressInput.extractUrl("tidak ada link"))
    }

    @Test
    fun `validator preserves fragment and encodes spaces`() {
        val result = UrlValidator.normalize("example.com/a b?x=é#frag")
        assertTrue(result is UrlResult.Valid)
        assertEquals(
            "https://example.com/a%20b?x=%C3%A9#frag",
            (result as UrlResult.Valid).url
        )
    }
}
