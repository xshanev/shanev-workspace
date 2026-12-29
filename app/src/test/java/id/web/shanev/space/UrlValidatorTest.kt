package id.web.shanev.space

import id.web.shanev.space.domain.UrlResult
import id.web.shanev.space.domain.UrlValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlValidatorTest {

    @Test
    fun `adds https when scheme is missing`() {
        val result = UrlValidator.normalize("github.com")
        assertTrue(result is UrlResult.Valid)
        result as UrlResult.Valid
        assertEquals("https://github.com/", result.url)
        assertEquals("github.com", result.host)
        assertTrue(result.isHttps)
    }

    @Test
    fun `keeps path and query`() {
        val result = UrlValidator.normalize("https://discord.com/channels/@me?x=1")
        assertTrue(result is UrlResult.Valid)
        assertEquals(
            "https://discord.com/channels/@me?x=1",
            (result as UrlResult.Valid).url
        )
    }

    @Test
    fun `http is valid but flagged insecure`() {
        val result = UrlValidator.normalize("http://example.com")
        assertTrue(result is UrlResult.Valid)
        assertEquals(false, (result as UrlResult.Valid).isHttps)
    }

    @Test
    fun `rejects non http schemes`() {
        assertTrue(UrlValidator.normalize("ftp://example.com") is UrlResult.Invalid)
        assertTrue(UrlValidator.normalize("javascript:alert(1)") is UrlResult.Invalid)
        assertTrue(UrlValidator.normalize("file:///etc/passwd") is UrlResult.Invalid)
    }

    @Test
    fun `rejects embedded credentials`() {
        assertTrue(
            UrlValidator.normalize("https://user:pass@example.com") is UrlResult.Invalid
        )
    }

    @Test
    fun `rejects empty and malformed input`() {
        assertTrue(UrlValidator.normalize("") is UrlResult.Invalid)
        assertTrue(UrlValidator.normalize("not a url") is UrlResult.Invalid)
        assertTrue(UrlValidator.normalize("https://") is UrlResult.Invalid)
        assertTrue(UrlValidator.normalize("example") is UrlResult.Invalid)
    }

    @Test
    fun `same site includes subdomains`() {
        assertTrue(
            UrlValidator.isSameSite(
                "https://api.github.com/user",
                "https://github.com"
            )
        )
        assertEquals(
            false,
            UrlValidator.isSameSite("https://evilgithub.com", "https://github.com")
        )
    }
}
