package id.web.shanev.space

import id.web.shanev.space.domain.SiteUserAgent
import id.web.shanev.space.domain.UserAgentPreset
import id.web.shanev.space.domain.UserAgents
import org.junit.Assert.assertEquals
import org.junit.Test

class UserAgentTest {
    @Test fun sitePresetBeatsDesktopAndGlobal() {
        val ua = UserAgents.resolve(
            globalPreset = "FIREFOX_ANDROID", globalCustom = "",
            desktopMode = true,
            siteOverride = SiteUserAgent(UserAgentPreset.SAFARI_IPHONE)
        )
        assertEquals(UserAgentPreset.SAFARI_IPHONE.userAgent, ua)
    }
    @Test fun desktopBeatsGlobalOnly() {
        val ua = UserAgents.resolve("FIREFOX_ANDROID", "", true, null)
        assertEquals(UserAgentPreset.CHROME_DESKTOP.userAgent, ua)
    }
    @Test fun globalPresetUsed() {
        val ua = UserAgents.resolve("SAFARI_IPHONE", "", false, null)
        assertEquals(UserAgentPreset.SAFARI_IPHONE.userAgent, ua)
    }
}
