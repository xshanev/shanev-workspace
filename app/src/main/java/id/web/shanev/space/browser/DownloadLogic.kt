package id.web.shanev.space.browser

import java.net.URLDecoder
import java.nio.charset.Charset

/** Pure, unit-testable download metadata / policy logic. No Android types. */
object DownloadLogic {

    private val mimeExtensions = mapOf(
        "application/pdf" to "pdf", "application/zip" to "zip",
        "application/x-zip-compressed" to "zip",
        "application/json" to "json", "text/plain" to "txt",
        "text/html" to "html", "text/csv" to "csv",
        "image/png" to "png", "image/jpeg" to "jpg",
        "image/gif" to "gif", "image/webp" to "webp",
        "image/svg+xml" to "svg", "image/avif" to "avif",
        "audio/mpeg" to "mp3", "audio/ogg" to "ogg",
        "audio/wav" to "wav", "video/mp4" to "mp4",
        "video/webm" to "webm", "video/quicktime" to "mov",
        "application/msword" to "doc",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
        "application/vnd.ms-excel" to "xls",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to "xlsx",
        "application/vnd.ms-powerpoint" to "ppt",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation" to "pptx",
        "application/octet-stream" to "bin",
        "application/gzip" to "gz", "application/x-tar" to "tar",
        "application/vnd.android.package-archive" to "apk"
    )

    fun extensionForMime(mimeType: String?): String? =
        mimeType?.substringBefore(';')?.trim()?.lowercase()
            ?.let { mimeExtensions[it] }

    /** RFC 6266 / 5987: filename*=UTF-8''... wins over filename=. */
    fun parseContentDisposition(header: String?): String? {
        if (header.isNullOrBlank()) return null
        val star = Regex(
            """filename\*\s*=\s*([^;]+)""", RegexOption.IGNORE_CASE
        ).find(header)?.groupValues?.get(1)?.trim()?.trim('"')
        if (!star.isNullOrBlank()) {
            val parts = star.split("'", limit = 3)
            if (parts.size == 3) {
                val charset = runCatching { Charset.forName(parts[0]) }
                    .getOrDefault(Charsets.UTF_8)
                runCatching {
                    return URLDecoder.decode(
                        parts[2].replace("+", "%2B"), charset.name()
                    )
                }
            }
            return star
        }
        return Regex(
            """filename\s*=\s*("[^"]*"|[^;]+)""", RegexOption.IGNORE_CASE
        ).find(header)?.groupValues?.get(1)?.trim()?.trim('"')
            ?.takeIf { it.isNotBlank() }
    }

    fun sanitiseFileName(raw: String?, mimeType: String?): String {
        var name = (raw ?: "")
            .substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[\\u0000-\\u001f<>:\"|?*]"), "_")
            .trim().trim('.')
        val ext = extensionForMime(mimeType)
        val generic = name.isBlank() || name == "downloadfile" ||
            name == "download" || name == "downloadfile.bin" ||
            name == "download.bin"
        if (generic) {
            name = if (ext == null || ext == "bin") "download"
            else "download.$ext"
        } else if (ext != null && ext != "bin") {
            val current = name.substringAfterLast('.', "")
            // Correct a wrong/generic extension (PDF saved as .bin);
            // keep a real differing extension the site chose.
            if (current.isBlank() || current.equals("bin", true)) {
                name = name.substringBeforeLast('.', name) + "." + ext
            }
        }
        if (name.length > 180) {
            val e = name.substringAfterLast('.', "")
            name = if (e.isNotEmpty() && e.length <= 10) {
                name.take(179 - e.length) + "." + e
            } else name.take(180)
        }
        return name
    }

    /** Filename from URL path segment, percent-decoded. */
    fun fileNameFromUrl(url: String): String? {
        val path = url.substringBefore('?').substringBefore('#')
        val segment = path.substringAfterLast('/')
        if (segment.isBlank() || !segment.contains('.')) return null
        return runCatching {
            URLDecoder.decode(segment.replace("+", "%2B"), "UTF-8")
        }.getOrDefault(segment)
    }

    fun resolveFileName(
        suggested: String?,
        url: String?,
        contentDisposition: String?,
        mimeType: String?
    ): String = sanitiseFileName(
        parseContentDisposition(contentDisposition)
            ?: suggested?.takeIf { it.isNotBlank() }
            ?: url?.let { fileNameFromUrl(it) },
        mimeType
    )

    data class Origin(val scheme: String, val host: String, val port: Int)

    fun originOf(url: String): Origin? {
        val m = Regex("""^([a-zA-Z][a-zA-Z0-9+.-]*)://([^/:?#]+)(?::(\d+))?""")
            .find(url) ?: return null
        val scheme = m.groupValues[1].lowercase()
        val host = m.groupValues[2].lowercase()
        val port = m.groupValues[3].toIntOrNull()
            ?: if (scheme == "https") 443 else 80
        return Origin(scheme, host, port)
    }

    fun sameOrigin(a: String, b: String): Boolean {
        val oa = originOf(a) ?: return false
        val ob = originOf(b) ?: return false
        return oa == ob
    }

    /**
     * Authorization/custom headers captured from a page request may only
     * be replayed to the exact origin that received them originally.
     * Cookies are re-read per-URL from the profile cookie jar, which is
     * domain-scoped by construction.
     */
    fun mayForwardAuthHeaders(originalUrl: String, targetUrl: String): Boolean =
        sameOrigin(originalUrl, targetUrl)
}
