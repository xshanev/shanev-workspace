package id.web.shanev.space

import id.web.shanev.space.browser.NetworkEntry
import id.web.shanev.space.browser.NetworkExport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkExportTest {

    private fun entry(body: String?) = NetworkEntry(
        id = 1,
        method = "post",
        url = "https://example.com/api?q=1",
        isMainFrame = false,
        requestHeaders = linkedMapOf(
            "Content-Type" to "application/json",
            "Authorization" to "Bearer secret-token",
            "Cookie" to "session=abc"
        ),
        requestBody = body
    )

    @Test
    fun payloadExactOrNull() {
        assertEquals(
            """{"a":1}""",
            NetworkExport.payloadText(entry("""{"a":1}"""))
        )
        assertNull(NetworkExport.payloadText(entry(null)))
        assertNull(NetworkExport.payloadText(entry("")))
    }

    @Test
    fun fullRequestComplete() {
        val text = NetworkExport.fullRequest(entry("""{"a":1}"""))
        assertTrue(text.startsWith("POST https://example.com/api?q=1"))
        assertTrue(text.contains("Content-Type: application/json"))
        // Real values in copies; masking is display-only.
        assertTrue(text.contains("Authorization: Bearer secret-token"))
        assertTrue(text.contains("Cookie: session=abc"))
        assertTrue(text.endsWith("""{"a":1}"""))
    }

    @Test
    fun fullRequestNoPayloadHonest() {
        assertTrue(
            NetworkExport.fullRequest(entry(null))
                .endsWith("(no payload)")
        )
    }

    @Test
    fun sensitiveHeadersDetected() {
        assertTrue(NetworkExport.hasSensitiveHeaders(entry(null)))
        assertEquals(
            listOf("Authorization", "Cookie"),
            NetworkExport.sensitiveHeaderNames(entry(null))
        )
        val plain = NetworkEntry(
            id = 2, method = "GET", url = "https://example.com",
            isMainFrame = true,
            requestHeaders = mapOf("Accept" to "text/html")
        )
        assertFalse(NetworkExport.hasSensitiveHeaders(plain))
    }
}
