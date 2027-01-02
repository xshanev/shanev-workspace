package id.web.shanev.space.domain

import android.util.Base64

/**
 * User-agent presets. The default deliberately does NOT expose the
 * real device model/build (the stock WebView UA contains e.g.
 * "Infinix X6853 Build/..."): a generic Pixel 8 identity is sent
 * instead, like Chrome's reduced UA.
 */
enum class UserAgentPreset(val label: String, val userAgent: String?) {
    CHROME_ANDROID(
        "Chrome Android",
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    ),
    CHROME_DESKTOP(
        "Chrome Desktop",
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    ),
    SAFARI_IPHONE(
        "Safari iPhone",
        "Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) " +
            "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 " +
            "Mobile/15E148 Safari/604.1"
    ),
    FIREFOX_ANDROID(
        "Firefox Android",
        "Mozilla/5.0 (Android 14; Mobile; rv:131.0) " +
            "Gecko/131.0 Firefox/131.0"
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
            return UserAgentPreset.CHROME_DESKTOP.userAgent!!
        }
        val preset = siteOverride?.preset
            ?: UserAgentPreset.fromName(globalPreset)
        val custom = siteOverride?.custom ?: globalCustom
        return if (preset == UserAgentPreset.CUSTOM) {
            custom.trim().ifBlank {
                UserAgentPreset.CHROME_ANDROID.userAgent!!
            }
        } else {
            preset.userAgent!!
        }
    }

    fun labelFor(
        globalPreset: String,
        siteOverride: SiteUserAgent?
    ): String = siteOverride?.preset?.label
        ?: UserAgentPreset.fromName(globalPreset).label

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
