package id.web.shanev.space

import id.web.shanev.space.util.ErrorReporter
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ErrorReporterTest {

    @Test
    fun sanitizeStripsSecretsAndQueryStrings() {
        val dirty = """
            Cookie: session=abc123; other=xyz
            Authorization: Bearer secrettokenvalue
            password=hunter2
            GET https://example.com/callback?token=abc123&next=/home
            jwt eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.signaturepart
        """.trimIndent()
        val clean = ErrorReporter.sanitize(dirty)
        assertFalse(clean.contains("abc123"))
        assertFalse(clean.contains("secrettokenvalue"))
        assertFalse(clean.contains("hunter2"))
        assertFalse(clean.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertTrue(clean.contains("https://example.com/callback"))
        assertTrue(clean.contains("<redacted>"))
    }

    @Test
    fun sanitizeKeepsStackTraceReadable() {
        val trace = "java.lang.IllegalStateException: boom\n" +
            "\tat id.web.shanev.space.MainActivity.onCreate(MainActivity.kt:1)"
        val clean = ErrorReporter.sanitize(trace)
        assertTrue(clean.contains("IllegalStateException: boom"))
        assertTrue(clean.contains("MainActivity.onCreate"))
    }
}
