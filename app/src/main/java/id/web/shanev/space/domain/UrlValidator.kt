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
        var input = rawInput.trim()
        if (input.isEmpty()) return UrlResult.Invalid("Enter a website address.")
        if (input.startsWith("//")) input = "https:$input"
        val schemeMatch = Regex(
            "^([a-zA-Z][a-zA-Z0-9+.-]*)://(.*)$", RegexOption.DOT_MATCHES_ALL
        ).find(input)
        val explicitScheme = schemeMatch?.groupValues?.get(1)?.lowercase()
        if (explicitScheme != null && explicitScheme != "http" &&
            explicitScheme != "https"
        ) {
            return UrlResult.Invalid("Only http and https websites are supported.")
        }
        if (explicitScheme == null &&
            Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(input) &&
            !looksLikeHostPort(input)
        ) {
            return UrlResult.Invalid("Only http and https websites are supported.")
        }
        val rest = schemeMatch?.groupValues?.get(2) ?: input
        val authority = rest.substringBefore('/').substringBefore('?')
            .substringBefore('#')
        val tail = rest.removePrefix(authority)
        if (authority.contains('@')) {
            return UrlResult.Invalid("Remove the username/password from the address.")
        }
        val isIpv6 = authority.startsWith("[")
        val hostRaw: String
        val port: Int
        if (isIpv6) {
            val close = authority.indexOf(']')
            if (close < 0) return UrlResult.Invalid("That host name is not valid.")
            hostRaw = authority.substring(1, close)
            val portPart = authority.substring(close + 1)
            port = when {
                portPart.isEmpty() -> -1
                portPart.startsWith(":") ->
                    portPart.drop(1).toIntOrNull()
                        ?: return UrlResult.Invalid("That port is not valid.")
                else -> return UrlResult.Invalid("That address is not valid.")
            }
        } else {
            hostRaw = authority.substringBeforeLast(':')
                .ifEmpty { authority }
            val portPart = if (authority.contains(':')) {
                authority.substringAfterLast(':')
            } else ""
            port = when {
                portPart.isEmpty() -> -1
                else -> portPart.toIntOrNull()
                    ?: return UrlResult.Invalid("That port is not valid.")
            }
        }
        if (port != -1 && port !in 1..65535) {
            return UrlResult.Invalid("That port is not valid.")
        }
        val host = try {
            IDN.toASCII(hostRaw.trimEnd('.')).lowercase()
        } catch (e: Exception) {
            return UrlResult.Invalid("That host name is not valid.")
        }
        val hasPortOrPath = port != -1 || tail.startsWith("/")
        if (!isPlausibleHost(host, isIpv6, hasPortOrPath)) {
            return UrlResult.Invalid("That host name is not valid.")
        }
        // Local / private targets default to http like Chrome; public
        // hosts default to https.
        val scheme = explicitScheme ?: if (isLocalHost(host)) "http" else "https"
        val hostPart = if (isIpv6) "[$host]" else host
        val portPart = if (port == -1) "" else ":$port"
        val pathAndQuery = encodeTail(
            when {
                tail.isEmpty() -> "/"
                tail.startsWith("?") || tail.startsWith("#") -> "/$tail"
                else -> tail
            }
        )
        return UrlResult.Valid(
            url = "$scheme://$hostPart$portPart$pathAndQuery",
            host = host,
            isHttps = scheme == "https"
        )
    }

    private fun looksLikeHostPort(input: String): Boolean {
        val beforeColon = input.substringBefore(':')
        val afterColon = input.substringAfter(':', "")
        return afterColon.firstOrNull()?.isDigit() == true &&
            (beforeColon.equals("localhost", ignoreCase = true) ||
                beforeColon.contains('.') ||
                beforeColon.all { it.isDigit() || it == '.' })
    }

    private fun isLocalHost(host: String): Boolean {
        if (host == "localhost" || host == "::1" || host.endsWith(".local")) {
            return true
        }
        val parts = host.split('.').map { it.toIntOrNull() }
        if (parts.size == 4 && parts.all { it != null }) {
            val a = parts[0]!!; val b = parts[1]!!
            return a == 127 || a == 10 || (a == 172 && b in 16..31) ||
                (a == 192 && b == 168) || a == 0
        }
        return !host.contains('.')
    }

    /** Percent-encode spaces / non-ASCII in path, query and fragment. */
    private fun encodeTail(tail: String): String {
        val sb = StringBuilder()
        for (ch in tail) {
            when {
                ch == ' ' -> sb.append("%20")
                ch.code > 127 || ch == '"' || ch == '<' || ch == '>' -> {
                    for (byte in ch.toString().toByteArray(Charsets.UTF_8)) {
                        sb.append('%')
                        sb.append(
                            (byte.toInt() and 0xFF).toString(16)
                                .uppercase().padStart(2, '0')
                        )
                    }
                }
                else -> sb.append(ch)
            }
        }
        return sb.toString()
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

    private fun isPlausibleHost(
        host: String,
        isIpv6: Boolean = false,
        hasPortOrPath: Boolean = false
    ): Boolean {
        if (host.length > 253 || host.isEmpty()) return false
        if (isIpv6) return host.contains(':') &&
            host.all { it.isLetterOrDigit() || it in ":." }
        if (host == "localhost") return true
        // IPv4 literal
        if (host.all { it.isDigit() || it == '.' }) {
            val parts = host.split('.')
            return parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }
        }
        val labels = host.split('.')
        if (labels.size < 2) {
            // Intranet single-label host only with port/path, so a bare
            // word in the address bar still becomes a search.
            return hasPortOrPath && host.all {
                it.isLetterOrDigit() || it == '-' || it == '_'
            }
        }
        return labels.all { label ->
            label.isNotEmpty() && label.length <= 63 &&
                !label.startsWith('-') && !label.endsWith('-') &&
                label.all { it.isLetterOrDigit() || it == '-' || it == '_' }
        } && labels.last().length >= 2 && labels.last().all { it.isLetter() }
    }
}
