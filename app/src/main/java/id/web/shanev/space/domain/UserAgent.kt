package id.web.shanev.space.domain

import android.util.Base64

/**
 * User-agent presets. The default deliberately does NOT expose the
 * real device model/build (the stock WebView UA contains e.g.
 * "Infinix X6853 Build/..."): a generic Pixel 8 identity is sent
 * instead, like Chrome's reduced UA.
 */
enum class UserAgentPreset(val label: String, val userAgent: String?) {
    // Built-in preset strings only. The useragents.me catalog
    // is inactive by default (UserAgentCatalog.ENABLED=false)
    // after the 2027-01-02 captcha regression; nothing fetches
    // or applies catalog strings.
    CHROME_ANDROID(
        "Chrome Android",
        "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/159.0.8154.109 " +
            "Mobile Safari/537.36"
    ),
    CHROME_DESKTOP(
        "Chrome Desktop",
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/159.0.0.0 Safari/537.36"
    ),
    SAFARI_IPHONE(
        "Safari iPhone",
        "Mozilla/5.0 (iPhone; CPU iPhone OS 18_7_13 like Mac OS X) " +
            "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/27.0 " +
            "Mobile/15E148 Safari/604.1"
    ),
    SAFARI_DESKTOP(
        "Safari Desktop",
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_8_5) " +
            "AppleWebKit/605.1.15 (KHTML, like Gecko) " +
            "Version/27.0 Safari/605.1.15"
    ),
    FIREFOX_ANDROID(
        "Firefox Android",
        "Mozilla/5.0 (Android 17; Mobile; rv:162.0) " +
            "Gecko/162.0 Firefox/162.0"
    ),
    FIREFOX_DESKTOP(
        "Firefox Desktop",
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:162.0) " +
            "Gecko/20100101 Firefox/162.0"
    ),
    EDGE_ANDROID(
        "Edge Android",
        "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/159.0.8154.109 " +
            "Mobile Safari/537.36 EdgA/159.0.4402.72"
    ),
    EDGE_DESKTOP(
        "Edge Desktop",
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/159.0.0.0 Safari/537.36 Edg/159.0.4402.78"
    ),
    CUSTOM("Custom", null);

    companion object {
        fun fromName(name: String?): UserAgentPreset =
            entries.firstOrNull { it.name == name } ?: CHROME_ANDROID
    }
}

data class SiteUserAgent(
    val preset: UserAgentPreset,
    val custom: String = ""
)

object UserAgents {

    /** Effective UA: per-website override > desktop toggle > global. */
    fun resolve(
        globalPreset: String,
        globalCustom: String,
        desktopMode: Boolean,
        siteOverride: SiteUserAgent?
    ): String {
        // Per-website picker choice beats the desktop toggle, as
        // documented; desktop only overrides the global preset.
        if (desktopMode && siteOverride == null) {
            // Desktop Chrome likewise static (see below): only
            // explicit non-Chrome/Edge presets use the catalog.
            return UserAgentPreset.CHROME_DESKTOP.userAgent!!
        }
        val preset = siteOverride?.preset
            ?: UserAgentPreset.fromName(globalPreset)
        val custom = siteOverride?.custom ?: globalCustom
        return if (preset == UserAgentPreset.CUSTOM) {
            custom.trim().ifBlank {
                UserAgentPreset.CHROME_ANDROID.userAgent!!
            }
        } else if (preset == UserAgentPreset.CHROME_ANDROID ||
            preset == UserAgentPreset.CHROME_DESKTOP
        ) {
            // Default identity is NOT catalog-driven (catalog
            // inactive entirely). The build
            // that passed Turnstile/reCAPTCHA on device
            // (2027-01-02) sent the engine-consistent reduced UA
            // built in WebViewSetup from this fallback form;
            // catalog strings (Android 10; K, Chrome build
            // differing from the real engine) regressed captcha
            // to 600010. Catalog applies only to explicit
            // non-default preset choices.
            preset.userAgent!!
        } else {
            UserAgentCatalog.userAgent(preset)
        }
    }

    fun labelFor(
        globalPreset: String,
        siteOverride: SiteUserAgent?
    ): String {
        val preset = siteOverride?.preset
            ?: UserAgentPreset.fromName(globalPreset)
        return UserAgentCatalog.label(preset)
    }

    /** Identity of the choice, independent of catalog version. */
    fun identityFor(
        globalPreset: String,
        globalCustom: String,
        desktopMode: Boolean,
        siteOverride: SiteUserAgent?
    ): String = when {
        desktopMode && siteOverride == null -> "desktop"
        siteOverride != null ->
            "site:" + siteOverride.preset.name + ":" + siteOverride.custom
        else -> "global:" + globalPreset + ":" + globalCustom
    }

    // Per-website overrides in one DataStore string:
    // "websiteId=PRESET;websiteId=CUSTOM~base64url(ua)"
    fun decodeSite(encoded: String, websiteId: Long): SiteUserAgent? {
        val entry = encoded.split(';')
            .firstOrNull { it.substringBefore('=') == websiteId.toString() }
            ?: return null
        val value = entry.substringAfter('=', "")
        val presetName = value.substringBefore('~')
        val preset = UserAgentPreset.entries
            .firstOrNull { it.name == presetName } ?: return null
        val custom = if (preset == UserAgentPreset.CUSTOM) {
            runCatching {
                String(
                    Base64.decode(
                        value.substringAfter('~', ""),
                        Base64.URL_SAFE or Base64.NO_WRAP
                    ),
                    Charsets.UTF_8
                )
            }.getOrDefault("")
        } else ""
        return SiteUserAgent(preset, custom)
    }

    /** Pass null value to clear the override (back to global). */
    fun encodeSite(
        encoded: String,
        websiteId: Long,
        value: SiteUserAgent?
    ): String {
        val rest = encoded.split(';')
            .filter {
                it.isNotBlank() &&
                    it.substringBefore('=') != websiteId.toString()
            }
        val mine = if (value == null) {
            emptyList()
        } else if (value.preset == UserAgentPreset.CUSTOM) {
            val encodedUa = Base64.encodeToString(
                value.custom.trim().toByteArray(Charsets.UTF_8),
                Base64.URL_SAFE or Base64.NO_WRAP
            )
            listOf("$websiteId=CUSTOM~$encodedUa")
        } else {
            listOf("$websiteId=${value.preset.name}")
        }
        return (rest + mine).joinToString(";")
    }
}
