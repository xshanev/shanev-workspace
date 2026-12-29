package id.web.shanev.space.domain

import java.net.IDN
import java.net.URI

/** Result of normalising user-typed website input. */
sealed interface UrlResult {
    data class Valid(val url: String, val host: String, val isHttps: Boolean) : UrlResult
    data class Invalid(val reason: String) : UrlResult
}

/**
 * Validates and normalises website URLs.
 *
 * Rules: HTTPS is added when no scheme is typed; only http/https are allowed;
 * credentials embedded in the URL are rejected (they would leak into history
 * and logs); the host must be a plausible DNS name or IP literal.
 */
object UrlValidator {

    fun normalize(rawInput: String): UrlResult {
        val input = rawInput.trim()
        if (input.isEmpty()) return UrlResult.Invalid("Enter a website address.")
        if (input.any { it.isWhitespace() }) {
            return UrlResult.Invalid("The address cannot contain spaces.")
        }
        val withScheme = when {
            input.startsWith("https://", ignoreCase = true) -> input
            input.startsWith("http://", ignoreCase = true) -> input
            "://" in input -> return UrlResult.Invalid("Only http and https websites are supported.")
            else -> "https://$input"
        }
        val uri = try {
            URI(withScheme)
        } catch (e: Exception) {
            return UrlResult.Invalid("That does not look like a valid address.")
        }
        val scheme = uri.scheme?.lowercase()
        if (scheme != "https" && scheme != "http") {
            return UrlResult.Invalid("Only http and https websites are supported.")
        }
        if (uri.userInfo != null) {
            return UrlResult.Invalid("Remove the username/password from the address.")
        }
        val rawHost = uri.host ?: return UrlResult.Invalid("The address is missing a host name.")
        val host = try {
            IDN.toASCII(rawHost).lowercase()
        } catch (e: Exception) {
            return UrlResult.Invalid("That host name is not valid.")
        }
        if (!isPlausibleHost(host)) {
            return UrlResult.Invalid("That host name is not valid.")
        }
        val port = uri.port
        if (port != -1 && port !in 1..65535) {
            return UrlResult.Invalid("That port is not valid.")
        }
        val path = uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
        val query = uri.rawQuery?.let { "?$it" } ?: ""
        val portPart = if (port == -1) "" else ":$port"
        return UrlResult.Valid(
            url = "$scheme://$host$portPart$path$query",
            host = host,
            isHttps = scheme == "https"
        )
    }

    fun hostOf(url: String?): String? =
        url?.let { runCatching { URI(it).host }.getOrNull() }

    fun originOf(url: String?): String? {
        if (url == null) return null
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val scheme = uri.scheme ?: return null
        val host = uri.host ?: return null
        val portPart = if (uri.port == -1) "" else ":${uri.port}"
        return "$scheme://$host$portPart"
    }

    /** True when [url] belongs to the same site (host or a subdomain of it). */
    fun isSameSite(url: String?, siteUrl: String): Boolean {
        val a = hostOf(url) ?: return false
        val b = hostOf(siteUrl) ?: return false
        return a == b || a.endsWith(".$b") || b.endsWith(".$a")
    }

    private fun isPlausibleHost(host: String): Boolean {
        if (host.length > 253) return false
        if (host == "localhost") return true
        // IPv4 literal
        if (host.all { it.isDigit() || it == '.' }) {
            val parts = host.split('.')
            return parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }
        }
        val labels = host.split('.')
        if (labels.size < 2) return false
        return labels.all { label ->
            label.isNotEmpty() && label.length <= 63 &&
                !label.startsWith('-') && !label.endsWith('-') &&
                label.all { it.isLetterOrDigit() || it == '-' }
        } && labels.last().length >= 2 && labels.last().all { it.isLetter() }
    }
}
