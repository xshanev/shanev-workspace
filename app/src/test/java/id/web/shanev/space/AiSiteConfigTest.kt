package id.web.shanev.space

import id.web.shanev.space.domain.AccountAutoAllowOverride
import id.web.shanev.space.domain.AiSiteConfig
import id.web.shanev.space.domain.AutoApproveBridge
import id.web.shanev.space.domain.SiteAutoAllow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiSiteConfigTest {

    @Test
    fun globalDefaultAppliesToAllAccounts() {
        val global = AiSiteConfig.encodeGlobal(
            SiteAutoAllow(microphone = true, autoApprovePrompts = true)
        )
        val a = AiSiteConfig.resolveFor(global, "", "", 1, 10)
        val b = AiSiteConfig.resolveFor(global, "", "", 1, 11)
        assertTrue(a.microphone && a.autoApprovePrompts)
        assertEquals(a, b)
    }

    @Test
    fun accountOverrideDoesNotLeak() {
        val global = AiSiteConfig.encodeGlobal(
            SiteAutoAllow(microphone = true)
        )
        val accounts = AiSiteConfig.encodeAccount(
            "", 1, 10,
            AccountAutoAllowOverride(microphone = false)
        )
        assertFalse(
            AiSiteConfig.resolveFor(global, "", accounts, 1, 10)
                .microphone
        )
        assertTrue(
            AiSiteConfig.resolveFor(global, "", accounts, 1, 11)
                .microphone
        )
        // Same account id on another website is a different key.
        assertTrue(
            AiSiteConfig.resolveFor(global, "", accounts, 2, 10)
                .microphone
        )
    }

    @Test
    fun legacyWebsiteEntryIsWebsiteDefault() {
        val legacy = AiSiteConfig.encode(
            "", 7, SiteAutoAllow(camera = true, notifications = false)
        )
        val resolved = AiSiteConfig.resolveFor("", legacy, "", 7, 1)
        assertTrue(resolved.camera)
        assertFalse(resolved.notifications)
        // Account override still wins over the website default.
        val accounts = AiSiteConfig.encodeAccount(
            "", 7, 1, AccountAutoAllowOverride(camera = false)
        )
        assertFalse(
            AiSiteConfig.resolveFor("", legacy, accounts, 7, 1).camera
        )
    }

    @Test
    fun inheritRoundTrip() {
        val encoded = AiSiteConfig.encodeAccount(
            "w1a2:mic", 1, 2, AccountAutoAllowOverride()
        )
        assertEquals("", encoded)
        assertTrue(
            AiSiteConfig.decodeAccount(encoded, 1, 2).isEmpty()
        )
    }

    @Test
    fun autoApproveScriptCoversLabelsShadowIframeAndSkipLog() {
        val script = AutoApproveBridge.startScript("muse.ai")
        // EN + ID exact labels that used to miss.
        listOf(
            "'approve once'", "'allow always'", "'setujui'",
            "'izinkan sekali'", "'ya, izinkan'", "'konfirmasi'"
        ).forEach { assertTrue(it, script.contains(it)) }
        // Shadow DOM + same-origin iframe scanning.
        assertTrue(script.contains("shadowRoot"))
        assertTrue(script.contains("contentDocument"))
        // Observer sees enabling/visibility/text changes, debounced.
        assertTrue(script.contains("characterData: true"))
        assertTrue(script.contains("attributes: true"))
        // Every skip path reports a reason for the [auto-approve] log.
        listOf(
            "text-not-exact", "not-visible",
            "no-dialog-or-reject-sibling", "danger-word",
            "cooldown", "already-clicked", "iframe-cross-origin",
            "waiting-for-host"
        ).forEach { assertTrue(it, script.contains(it)) }
        // No permanent dataset marker visible to the page.
        assertFalse(script.contains("dataset.shanevClicked"))
    }
}
