package id.web.shanev.space.browser

/**
 * Honest page-load error model. Chromium's built-in error page hides the
 * real cause behind "Webpage not available / ERR_HTTP_RESPONSE_CODE_FAILURE",
 * so every surface renders [PageErrorInfo] natively instead: the real HTTP
 * status + reason phrase, the Chromium description, the URL, and a plain
 * likely-cause line. Pure logic, unit-tested.
 */
enum class PageErrorKind { HTTP, NETWORK, SSL, SAFE_BROWSING }

data class PageErrorInfo(
    val kind: PageErrorKind,
    val url: String,
    /** Real HTTP status for [PageErrorKind.HTTP], else null. */
    val httpStatus: Int? = null,
    /** Reason phrase from the server, or the standard phrase for the code. */
    val reasonPhrase: String? = null,
    /** Chromium WebResourceError code (negative), when there is one. */
    val chromiumCode: Int? = null,
    /** Chromium description verbatim, e.g. "net::ERR_NAME_NOT_RESOLVED". */
    val chromiumDescription: String? = null,
    /** Plain-language likely cause. */
    val likelyCause: String
) {
    val title: String
        get() = when (kind) {
            PageErrorKind.HTTP ->
                "HTTP ${httpStatus ?: ""} ${reasonPhrase.orEmpty()}".trim()
            PageErrorKind.SSL -> "Connection is not private"
            PageErrorKind.SAFE_BROWSING -> "Blocked by Safe Browsing"
            PageErrorKind.NETWORK -> "Page could not be loaded"
        }

    fun detailsText(): String = buildString {
        appendLine(title)
        appendLine("URL: $url")
        if (httpStatus != null) {
            appendLine("HTTP status: $httpStatus ${reasonPhrase.orEmpty()}".trim())
        }
        if (chromiumCode != null) appendLine("Chromium error code: $chromiumCode")
        if (!chromiumDescription.isNullOrBlank()) {
            appendLine("Chromium description: $chromiumDescription")
        }
        appendLine("Likely cause: $likelyCause")
        append("Source: Shanev Space")
    }
}

object PageErrors {

    /** Standard reason phrases; server phrase wins when it sends one. */
    fun reasonPhrase(status: Int): String = when (status) {
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        406 -> "Not Acceptable"
        407 -> "Proxy Authentication Required"
        408 -> "Request Timeout"
        409 -> "Conflict"
        410 -> "Gone"
        411 -> "Length Required"
        413 -> "Payload Too Large"
        414 -> "URI Too Long"
        415 -> "Unsupported Media Type"
        418 -> "I'm a teapot"
        421 -> "Misdirected Request"
        422 -> "Unprocessable Content"
        425 -> "Too Early"
        426 -> "Upgrade Required"
        428 -> "Precondition Required"
        429 -> "Too Many Requests"
        431 -> "Request Header Fields Too Large"
        451 -> "Unavailable For Legal Reasons"
        500 -> "Internal Server Error"
        501 -> "Not Implemented"
        502 -> "Bad Gateway"
        503 -> "Service Unavailable"
        504 -> "Gateway Timeout"
        505 -> "HTTP Version Not Supported"
        507 -> "Insufficient Storage"
        511 -> "Network Authentication Required"
        520 -> "Web Server Returned an Unknown Error"
        521 -> "Web Server Is Down"
        522 -> "Connection Timed Out"
        523 -> "Origin Is Unreachable"
        524 -> "A Timeout Occurred"
        525 -> "SSL Handshake Failed"
        526 -> "Invalid SSL Certificate"
        530 -> "Origin DNS Error"
        else -> if (status in 400..499) "Client Error" else "Server Error"
    }

    fun httpCause(status: Int): String = when (status) {
        400 -> "The server rejected the request as malformed."
        401 -> "The page needs sign-in credentials the server did not accept."
        403 -> "The server understood the request but refuses to serve this page. " +
            "It may block this network, region, or automated access."
        404 -> "The server answered, but this exact page does not exist there. " +
            "The link may be wrong or the page was removed."
        405 -> "The server does not allow this kind of request on that address."
        408 -> "The server gave up waiting for the request to complete."
        410 -> "The page existed before and was permanently removed."
        413 -> "The request was larger than the server accepts."
        414 -> "The address was longer than the server accepts."
        421 -> "The request reached a server that cannot answer for this site."
        425 -> "The server refuses to process the request this early; retry."
        426 -> "The server requires a different protocol to serve this page."
        429 -> "Too many requests from this connection. Wait a bit, then retry."
        451 -> "The page is unavailable for legal reasons in this region."
        500 -> "The server hit an internal error and sent no page. " +
            "This is a problem on the site's side, not your connection."
        501 -> "The server does not support what this page needs."
        502 -> "A gateway or CDN in front of the site got a bad response " +
            "from the origin server."
        503 -> "The server is temporarily unavailable, overloaded, or in " +
            "maintenance. Retry later."
        504 -> "A gateway or CDN waited too long for the origin server."
        511 -> "The network requires sign-in (captive portal) before browsing."
        in 520..530 -> "Cloudflare reached the site's server but the origin " +
            "failed, timed out, or has a broken TLS/DNS setup."
        in 400..499 -> "The server rejected this request."
        else -> "The server failed while producing this page."
    }

    fun http(url: String, status: Int, serverReason: String?): PageErrorInfo =
        PageErrorInfo(
            kind = PageErrorKind.HTTP,
            url = url,
            httpStatus = status,
            reasonPhrase = serverReason?.takeIf { it.isNotBlank() }
                ?: reasonPhrase(status),
            likelyCause = httpCause(status)
        )

    /**
     * WebViewClient error codes (android.webkit.WebViewClient constants).
     * Kept as raw ints so this file stays pure and unit-testable.
     */
    fun chromiumCause(code: Int, description: String?): String {
        val desc = description.orEmpty().uppercase()
        return when {
            code == -2 || "ERR_INTERNET_DISCONNECTED" in desc ->
                "No internet connection. Check Wi-Fi/mobile data, then retry."
            code == -6 || "ERR_CONNECTION_REFUSED" in desc ->
                "The server refused the connection. It may be down, or a " +
                    "firewall/proxy is blocking it."
            code == -7 || "ERR_CONNECTION_TIMED_OUT" in desc ||
                "ERR_TIMED_OUT" in desc ->
                "The connection timed out. The network or server is too slow."
            code == -8 || "ERR_CONNECTION_RESET" in desc ->
                "The connection was reset mid-load, often by the network, " +
                    "a proxy, or the server closing it."
            code == -11 || "ERR_SSL" in desc || "ERR_CERT" in desc ->
                "The TLS/SSL handshake or certificate failed. The page was " +
                    "stopped rather than loaded insecurely."
            code == -12 || "ERR_INVALID_URL" in desc ->
                "The address itself is not a valid URL."
            code == -14 || "ERR_FILE_NOT_FOUND" in desc ->
                "The requested file does not exist at that address."
            code == -15 || "ERR_TOO_MANY_REDIRECTS" in desc ->
                "The site redirected in a loop and never settled on a page."
            code == -10 || "ERR_UNSUPPORTED_SCHEME" in desc ->
                "This link type is not supported in the page view."
            code == -9 || "ERR_REDIRECT_LOOP" in desc ->
                "The site redirected in a loop and never settled on a page."
            "ERR_NAME_NOT_RESOLVED" in desc || "ERR_DNS" in desc ->
                "DNS could not resolve this hostname. The domain may not " +
                    "exist, or DNS/the network is failing."
            "ERR_HTTP_RESPONSE_CODE_FAILURE" in desc ->
                "The server answered with an error status and no page body. " +
                    "The real status is shown when the server sends one."
            "ERR_ABORTED" in desc ->
                "The load was aborted, usually by a redirect, a download, " +
                    "or navigating away."
            "ERR_EMPTY_RESPONSE" in desc ->
                "The server closed the connection without sending anything."
            "ERR_PROXY" in desc ->
                "The proxy connection failed. Check the proxy/VPN setting."
            "ERR_NETWORK_CHANGED" in desc ->
                "The network changed during loading (Wi-Fi/mobile switch)."
            "ERR_BLOCKED_BY_CLIENT" in desc ->
                "The request was blocked on this device before it loaded."
            code == -1 || "ERR_UNKNOWN" in desc ->
                "Chromium reported a generic load failure without a specific " +
                    "reason. Retry; if it repeats, copy the details."
            else ->
                "The page failed to load for the reason Chromium reported above."
        }
    }

    fun network(url: String, code: Int, description: String?): PageErrorInfo =
        PageErrorInfo(
            kind = PageErrorKind.NETWORK,
            url = url,
            chromiumCode = code,
            chromiumDescription = description,
            likelyCause = chromiumCause(code, description)
        )

    fun ssl(url: String, primaryError: Int): PageErrorInfo = PageErrorInfo(
        kind = PageErrorKind.SSL,
        url = url,
        chromiumCode = primaryError,
        chromiumDescription = when (primaryError) {
            0 -> "SSL_NOTYETVALID"
            1 -> "SSL_EXPIRED"
            2 -> "SSL_IDMISMATCH"
            3 -> "SSL_UNTRUSTED"
            4 -> "SSL_DATE_INVALID"
            5 -> "SSL_INVALID"
            else -> "SSL_ERROR_$primaryError"
        },
        likelyCause = "The site's certificate is expired, for another host, " +
            "or not trusted. Shanev Space never bypasses certificate checks."
    )

    fun safeBrowsing(url: String, threatType: Int): PageErrorInfo =
        PageErrorInfo(
            kind = PageErrorKind.SAFE_BROWSING,
            url = url,
            chromiumCode = threatType,
            chromiumDescription = when (threatType) {
                1 -> "SAFE_BROWSING_THREAT_MALWARE"
                2 -> "SAFE_BROWSING_THREAT_PHISHING"
                3 -> "SAFE_BROWSING_THREAT_UNWANTED_SOFTWARE"
                4 -> "SAFE_BROWSING_THREAT_BILLING"
                else -> "SAFE_BROWSING_THREAT_$threatType"
            },
            likelyCause = "Google Safe Browsing flagged this page as " +
                "dangerous, so it was stopped before loading."
        )

    /**
     * Only main-frame failures replace the page. A failed image/script/font
     * must never blank a page that otherwise loaded.
     */
    fun shouldShow(isForMainFrame: Boolean): Boolean = isForMainFrame
}
