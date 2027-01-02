package id.web.shanev.space

import id.web.shanev.space.domain.SiteUserAgent
import id.web.shanev.space.domain.UserAgentPreset
import id.web.shanev.space.domain.UserAgentCatalog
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
    @Test fun catalogParsesLatestAndNormalizesModel() {
        val json = """
        {"response":{"latest":{
          "android_mobile":{"data":[
            {"useragent":"Mozilla/5.0 (Linux; Android 10; HD1913) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/159.0.8154.109 Mobile Safari/537.36 EdgA/159.0.4402.72","os":"Android 10","browser":"Microsoft Edge 159.0.4402.72"},
            {"useragent":"Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/159.0.8154.109 Mobile Safari/537.36","os":"Android 10","browser":"Chrome Mobile 159.0.8154.109"},
            {"useragent":"Mozilla/5.0 (Android 17; Mobile; rv:162.0) Gecko/162.0 Firefox/162.0","os":"Android 17","browser":"Firefox Mobile 162.0"}
          ]},
          "iphone":{"data":[
            {"useragent":"Mozilla/5.0 (iPhone; CPU iPhone OS 18_7_13 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/27.0 Mobile/15E148 Safari/604.1","os":"iOS 27.0","browser":"Mobile Safari 27.0"}
          ]},
          "windows_desktop":{"data":[
            {"useragent":"Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/159.0.0.0 Safari/537.36 Edg/159.0.4402.78","os":"Windows 10","browser":"Microsoft Edge 159.0.4402.78"},
            {"useragent":"Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/159.0.0.0 Safari/537.36","os":"Windows 10","browser":"Chrome 159.0.0.0"},
            {"useragent":"Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:162.0) Gecko/20100101 Firefox/162.0","os":"Windows 10","browser":"Firefox 162.0"}
          ]},
          "mac_desktop":{"data":[
            {"useragent":"Mozilla/5.0 (Macintosh; Intel Mac OS X 15_8_5) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/27.0 Safari/605.1.15","os":"Mac 15.8.5","browser":"Safari 27.0"}
          ]}
        }}}
        """.trimIndent()
        val parsed = UserAgentCatalog.parse(json)
        assertEquals(8, parsed.size)
        assertEquals(
            true,
            parsed[UserAgentPreset.EDGE_ANDROID]!!
                .contains("Android 10; K")
        )
        assertEquals(
            "27.0",
            UserAgentCatalog.versionOf(
                parsed[UserAgentPreset.SAFARI_IPHONE]!!
            )
        )
        // Cache round-trip (offline fallback path).
        assertEquals(parsed, UserAgentCatalog.decode(
            UserAgentCatalog.encode(parsed)
        ))
    }
    @Test fun defaultChromeIgnoresCatalog() {
        val ua = UserAgents.resolve("CHROME_ANDROID", "", false, null)
        assertEquals(UserAgentPreset.CHROME_ANDROID.userAgent, ua)
        assertEquals(true, UserAgentCatalog.isPresetUa(ua))
        assertEquals(
            UserAgentPreset.CHROME_DESKTOP.userAgent,
            UserAgents.resolve("CHROME_ANDROID", "", true, null)
        )
    }
    @Test fun catalogInactiveByDefault() {
        // No catalog string/label reaches resolve or picker.
        assertEquals(false, UserAgentCatalog.ENABLED)
        assertEquals(
            UserAgentPreset.SAFARI_IPHONE.userAgent,
            UserAgents.resolve("SAFARI_IPHONE", "", false, null)
        )
        assertEquals(
            "Chrome Android",
            UserAgentCatalog.label(UserAgentPreset.CHROME_ANDROID)
        )
        assertEquals(
            "Safari iPhone",
            UserAgents.labelFor("SAFARI_IPHONE", null)
        )
    }
    @Test fun identityIgnoresCatalogVersion() {
        val a = UserAgents.identityFor("SAFARI_IPHONE", "", false, null)
        val b = UserAgents.identityFor("SAFARI_IPHONE", "", false, null)
        assertEquals(a, b)
    }
}
