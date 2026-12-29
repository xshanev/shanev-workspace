package id.web.shanev.space

import id.web.shanev.space.browser.profile.ProfileManager
import id.web.shanev.space.domain.BadgeParser
import id.web.shanev.space.domain.UsernameDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BadgeAndUsernameTest {

    @Test
    fun `parses parenthesised badge`() {
        assertEquals(3, BadgeParser.parseTitle("(3) GitHub"))
        assertEquals(12, BadgeParser.parseTitle("Inbox (12) - Mail"))
        assertEquals(99, BadgeParser.parseTitle("(99+) Discord"))
    }

    @Test
    fun `parses labelled badge`() {
        assertEquals(4, BadgeParser.parseTitle("4 new notifications"))
        assertEquals(1, BadgeParser.parseTitle("1 unread message"))
    }

    @Test
    fun `no badge returns null`() {
        assertNull(BadgeParser.parseTitle("GitHub"))
        assertNull(BadgeParser.parseTitle(""))
        assertNull(BadgeParser.parseTitle(null))
    }

    @Test
    fun `extracts title from html`() {
        assertEquals(
            "(5) GitHub",
            BadgeParser.extractTitle(
                "<html><head><title>(5) GitHub</title></head></html>"
            )
        )
        assertNull(BadgeParser.extractTitle("<html><body>hi</body></html>"))
    }

    @Test
    fun `username result parsing`() {
        assertEquals("shanev", UsernameDetector.parseResult("\"shanev\""))
        assertEquals("shanev", UsernameDetector.parseResult("\"@shanev\""))
        assertNull(UsernameDetector.parseResult("\"\""))
        assertNull(UsernameDetector.parseResult("null"))
        assertNull(UsernameDetector.parseResult(null))
        assertNull(UsernameDetector.parseResult("\"two words\""))
    }

    @Test
    fun `profile ids are unique and prefixed`() {
        val first = ProfileManager.newProfileId()
        val second = ProfileManager.newProfileId()
        assertNotEquals(first, second)
        assertTrue(ProfileManager.isShanevProfile(first))
        assertTrue(ProfileManager.isShanevProfile(second))
    }
}
