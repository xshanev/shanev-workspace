package id.web.shanev.space.browser.profile

/**
 * Pure helpers for copying a session between two WebView profiles.
 *
 * Android's [android.webkit.CookieManager.getCookie] only returns
 * `name=value` pairs for a URL: the original Domain, Path, Expires,
 * HttpOnly and SameSite attributes are not exposed and cannot be
 * restored. A copied cookie is therefore re-set host-only for the
 * website origin with `Path=/` (plus `Secure` on https, which
 * `__Host-`/`__Secure-` prefixed cookies require to be accepted at
 * all). Cookies that only worked on a parent domain or a sibling
 * subdomain, and sites that keep their session in localStorage /
 * IndexedDB, may still ask the user to sign in after a copy.
 *
 * Cookie names and values handled here are credentials: callers must
 * never log them, only counts.
 */
object SessionCookieCopy {

    // RFC 6265 cookie-name is an RFC 7230 token.
    private val NAME_SEPARATORS = setOf(
        '(', ')', '<', '>', '@', ',', ';', ':', '\\', '"',
        '/', '[', ']', '?', '=', '{', '}', ' ', '\t'
    )

    /**
     * Parses a `getCookie()` header into name/value pairs. Values may
     * contain `=` (e.g. base64 padding) and may be empty. When the
     * same name appears more than once (the source profile held it
     * for several paths/domains) the first occurrence wins, matching
     * the order servers see in a Cookie header. Malformed pairs are
     * dropped instead of being re-set into the other profile.
     */
    fun parse(header: String?): List<Pair<String, String>> {
        if (header.isNullOrBlank()) return emptyList()
        val seen = HashSet<String>()
        val pairs = ArrayList<Pair<String, String>>()
        for (part in header.split(';')) {
            val pair = part.trim()
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val name = pair.substring(0, eq).trim()
            val value = pair.substring(eq + 1).trim()
            if (!isValidName(name)) continue
            if (value.any { it.isISOControl() }) continue
            if (!seen.add(name)) continue
            pairs += name to value
        }
        return pairs
    }

    fun isValidName(name: String): Boolean =
        name.isNotEmpty() && name.none {
            it.isISOControl() || it in NAME_SEPARATORS
        }

    /** Set-Cookie value used to plant [pair] in the target profile. */
    fun setCookieValue(pair: Pair<String, String>, isHttps: Boolean): String {
        val base = "${pair.first}=${pair.second}; Path=/"
        return if (isHttps) "$base; Secure" else base
    }
}
