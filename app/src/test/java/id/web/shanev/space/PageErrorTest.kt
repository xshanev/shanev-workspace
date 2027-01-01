package id.web.shanev.space

import id.web.shanev.space.browser.PageErrorKind
import id.web.shanev.space.browser.PageErrors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageErrorTest {

    @Test
    fun http500ShowsRealStatusAndServerSideCause() {
        val e = PageErrors.http(
            "https://shanevspace.pages.dev/test", 500, null
        )
        assertEquals(PageErrorKind.HTTP, e.kind)
        assertEquals("HTTP 500 Internal Server Error", e.title)
        assertTrue(e.likelyCause.contains("site's side"))
        assertTrue(e.detailsText().contains("HTTP status: 500"))
    }

    @Test
    fun http404AndServerReasonWins() {
        assertEquals(
            "HTTP 404 Not Found",
            PageErrors.http("https://x.test/a", 404, "").title
        )
        assertEquals(
            "HTTP 403 Custom Block",
            PageErrors.http("https://x.test/a", 403, "Custom Block").title
        )
        assertEquals("Too Many Requests", PageErrors.reasonPhrase(429))
        assertEquals("Server Error", PageErrors.reasonPhrase(599))
    }

    @Test
    fun chromiumCodesMapToCauses() {
        assertTrue(
            PageErrors.chromiumCause(-2, "net::ERR_INTERNET_DISCONNECTED")
                .contains("No internet")
        )
        assertTrue(
            PageErrors.chromiumCause(-7, "net::ERR_CONNECTION_TIMED_OUT")
                .contains("timed out")
        )
        assertTrue(
            PageErrors.chromiumCause(-6, "net::ERR_CONNECTION_REFUSED")
                .contains("refused")
        )
        assertTrue(
            PageErrors.chromiumCause(-15, "net::ERR_TOO_MANY_REDIRECTS")
                .contains("loop")
        )
        assertTrue(
            PageErrors.chromiumCause(
                -1, "net::ERR_NAME_NOT_RESOLVED"
            ).contains("DNS")
        )
        assertTrue(
            PageErrors.chromiumCause(
                -1, "net::ERR_HTTP_RESPONSE_CODE_FAILURE"
            ).contains("error status")
        )
    }

    @Test
    fun subresourceNeverReplacesPage() {
        assertTrue(PageErrors.shouldShow(isForMainFrame = true))
        assertFalse(PageErrors.shouldShow(isForMainFrame = false))
    }

    @Test
    fun sslAndSafeBrowsingDetails() {
        val ssl = PageErrors.ssl("https://x.test/", 1)
        assertEquals("SSL_EXPIRED", ssl.chromiumDescription)
        assertTrue(ssl.likelyCause.contains("never bypasses"))
        val sb = PageErrors.safeBrowsing("https://x.test/", 2)
        assertEquals(
            "SAFE_BROWSING_THREAT_PHISHING", sb.chromiumDescription
        )
    }
}
