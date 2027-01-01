package id.web.shanev.space

import id.web.shanev.space.browser.profile.SessionCookieCopy
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionCookieCopyTest {

    @Test
    fun `parses name value pairs`() {
        assertEquals(
            listOf("session" to "abc", "theme" to "dark"),
            SessionCookieCopy.parse("session=abc; theme=dark")
        )
    }

    @Test
    fun `keeps equals signs inside values and empty values`() {
        assertEquals(
            listOf("token" to "a=b==", "flag" to ""),
            SessionCookieCopy.parse("token=a=b==; flag=")
        )
    }

    @Test
    fun `first duplicate name wins`() {
        assertEquals(
            listOf("session" to "specific"),
            SessionCookieCopy.parse("session=specific; session=general")
        )
    }

    @Test
    fun `drops malformed pairs`() {
        assertEquals(
            listOf("ok" to "1"),
            SessionCookieCopy.parse(
                "no-equals; =orphan; bad name=2; ok=1"
            )
        )
        assertEquals(emptyList<Pair<String, String>>(),
            SessionCookieCopy.parse(null))
        assertEquals(emptyList<Pair<String, String>>(),
            SessionCookieCopy.parse("  "))
    }

    @Test
    fun `set cookie value is host only at root path`() {
        assertEquals(
            "session=abc; Path=/; Secure",
            SessionCookieCopy.setCookieValue(
                "session" to "abc", isHttps = true
            )
        )
        assertEquals(
            "session=abc; Path=/",
            SessionCookieCopy.setCookieValue(
                "session" to "abc", isHttps = false
            )
        )
    }
}
