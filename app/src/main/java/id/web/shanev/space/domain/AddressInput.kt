package id.web.shanev.space.domain

/** What typed address-bar input should do. */
sealed interface AddressAction {
    data class Load(val url: String) : AddressAction
    /** Hand to the system / another app (tel:, mailto:, intent:, …). */
    data class External(val uri: String) : AddressAction
    data class Search(val query: String) : AddressAction
}

/**
 * Address-bar resolver: domains, localhost, IPs, ports, paths, queries,
 * fragments, IDN/punycode, scheme-relative and custom schemes all open
 * the way a browser would; only genuine phrases become searches.
 */
object AddressInput {

    private val SCHEME = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*):(.*)$", RegexOption.DOT_MATCHES_ALL)

    /** Schemes a browser hands to the OS instead of loading. */
    val EXTERNAL_SCHEMES = setOf(
        "tel", "mailto", "sms", "smsto", "geo", "market", "intent",
        "whatsapp", "tg", "signal", "zoommtg", "zoomus", "skype",
        "facetime", "bitcoin", "ethereum", "upi", "paytmmp", "phonepe",
        "gpay", "shopeeid", "tokopedia", "gojek", "grab", "ovo", "dana",
        "spotify", "youtube", "vnd.youtube", "fb", "instagram",
        "twitter", "x", "line", "viber", "weixin", "alipays",
        "mqqapi", "sinaweibo", "kakao", "naver", "intent"
    )

    /** Never loadable from the address bar. */
    private val BLOCKED_SCHEMES = setOf(
        "javascript", "file", "content", "chrome", "devtools",
        "view-source", "filesystem", "about"
    )

    fun resolve(rawInput: String): AddressAction {
        val input = rawInput.trim()
        if (input.isEmpty()) return AddressAction.Search(input)
        if (input.startsWith("//")) {
            return when (val r = UrlValidator.normalize("https:$input")) {
                is UrlResult.Valid -> AddressAction.Load(r.url)
                is UrlResult.Invalid -> AddressAction.Search(input)
            }
        }
        val schemeMatch = SCHEME.find(input)
        if (schemeMatch != null) {
            val scheme = schemeMatch.groupValues[1].lowercase()
            val rest = schemeMatch.groupValues[2]
            // "localhost:8080/path" and "example.com:8443" look like a
            // scheme to the regex but are host:port.
            val looksLikeHostPort = rest.isNotEmpty() &&
                rest.first().isDigit() &&
                (scheme == "localhost" || scheme.contains('.') ||
                    scheme.all { it.isDigit() || it == '.' })
            if (!looksLikeHostPort) {
                return when {
                    scheme == "http" || scheme == "https" ->
                        when (val r = UrlValidator.normalize(input)) {
                            is UrlResult.Valid -> AddressAction.Load(r.url)
                            is UrlResult.Invalid -> AddressAction.Search(input)
                        }
                    scheme == "blob" || scheme == "data" ->
                        AddressAction.Load(input)
                    scheme in BLOCKED_SCHEMES -> AddressAction.Search(input)
                    else -> AddressAction.External(input)
                }
            }
        }
        // No scheme: URL if it normalizes and looks like a host, else search.
        if (!input.contains(' ') && looksLikeHost(input)) {
            val r = UrlValidator.normalize(input)
            if (r is UrlResult.Valid) return AddressAction.Load(r.url)
        }
        return AddressAction.Search(input)
    }

    private fun looksLikeHost(input: String): Boolean {
        val authority = input.substringBefore('/').substringBefore('?')
            .substringBefore('#')
        val host = authority.substringBeforeLast(':')
            .removePrefix("[").removeSuffix("]")
        if (host.equals("localhost", ignoreCase = true)) return true
        if (host.contains(':')) return true // IPv6 literal
        if (host.all { it.isDigit() || it == '.' } && host.contains('.')) return true
        if (host.contains('.')) {
            val tld = host.substringAfterLast('.')
            return tld.length >= 2 && tld.all { it.isLetter() || it.code > 127 }
        }
        // Single label only counts with a port or path (intranet host).
        return authority.contains(':') || input.contains('/')
    }

    /** First http(s) URL inside shared text, if any. */
    fun extractUrl(text: String?): String? {
        if (text.isNullOrBlank()) return null
        val match = Regex(
            "https?://[^\\s<>\"'\\])}]+", RegexOption.IGNORE_CASE
        ).find(text) ?: return null
        return match.value.trimEnd('.', ',', ';', '!', '?', ')', ']')
    }
}
