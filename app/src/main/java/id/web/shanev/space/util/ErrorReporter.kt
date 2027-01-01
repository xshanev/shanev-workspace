package id.web.shanev.space.util

import android.content.Context
import android.os.Build
import androidx.webkit.WebViewCompat
import id.web.shanev.space.BuildConfig
import java.net.URLEncoder

/**
 * Builds sanitized error reports for copy/share/GitHub issues.
 *
 * Sanitization is the security boundary: reports must never carry
 * cookies, tokens, passwords, authorization headers, or URL query
 * strings (which routinely contain session/reset tokens). Everything
 * that leaves the device through here passes [sanitize] first.
 */
object ErrorReporter {

    const val ISSUES_URL =
        "https://github.com/xshanev/shanev-workspace/issues/new"

    private val SECRET_PATTERNS = listOf(
        // key=value / key: value for known secret names
        Regex(
            "(?i)(cookie|set-cookie|authorization|proxy-authorization|" +
                "x-api-key|api[-_]?key|access[-_]?token|refresh[-_]?token|" +
                "id[-_]?token|auth[-_]?token|session[-_]?id|password|" +
                "passwd|secret|private[-_]?key|bearer)\\s*[:=]\\s*[^\\s,;\"']+"
        ),
        // JWTs
        Regex("eyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{5,}"),
        // Long hex/base64 blobs that look like credentials
        Regex("\\b[A-Fa-f0-9]{40,}\\b")
    )

    /** Strips secrets and URL query/fragment from arbitrary text. */
    fun sanitize(text: String): String {
        // Whole-line redaction for headers whose value is a list
        // (Cookie: a=1; b=2) — pair-wise patterns would leak the tail.
        var out = text.lines().joinToString("\n") { line ->
            val trimmed = line.trimStart()
            val lower = trimmed.lowercase()
            if (lower.startsWith("cookie:") ||
                lower.startsWith("set-cookie:") ||
                lower.startsWith("authorization:") ||
                lower.startsWith("proxy-authorization:")
            ) {
                line.substringBefore(':') + ": <redacted>"
            } else {
                line
            }
        }
        for (pattern in SECRET_PATTERNS) {
            out = pattern.replace(out) { match ->
                val head = match.value.substringBefore('=')
                    .substringBefore(':')
                if (head.length < match.value.length &&
                    head.length <= 24
                ) {
                    "$head=<redacted>"
                } else {
                    "<redacted>"
                }
            }
        }
        // URLs: keep scheme+host+path, drop query and fragment.
        out = Regex("https?://[^\\s\"'<>]+").replace(out) { match ->
            val url = match.value
            val cut = url.indexOfAny(charArrayOf('?', '#'))
            if (cut > 0) url.substring(0, cut) + "?<redacted>" else url
        }
        return out
    }

    fun deviceInfo(context: Context): String {
        val webView = runCatching {
            WebViewCompat.getCurrentWebViewPackage(context)
        }.getOrNull()
        return buildString {
            appendLine("App: Shanev Space ${BuildConfig.VERSION_NAME} " +
                "(${BuildConfig.VERSION_CODE})")
            appendLine("Android: ${Build.VERSION.RELEASE} " +
                "(API ${Build.VERSION.SDK_INT})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine(
                "WebView: " + (webView?.let {
                    "${it.packageName} ${it.versionName}"
                } ?: "unknown")
            )
        }.trimEnd()
    }

    /** Full report: environment header + sanitized detail. */
    fun buildReport(context: Context, title: String, detail: String): String =
        buildString {
            appendLine(title)
            appendLine()
            appendLine(deviceInfo(context))
            appendLine()
            appendLine("```")
            // Tail, never head: newest lines are the evidence.
            appendLine(sanitize(detail).takeLast(60000))
            appendLine("```")
        }

    /**
     * Prefilled GitHub "new issue" URL. Body is capped so the URL stays
     * within what browsers/GitHub accept; the full text is available via
     * Copy/Export in the same dialog.
     */
    fun githubIssueUrl(context: Context, title: String, detail: String): String {
        val report = buildReport(context, title, detail)
        val body = if (report.length <= 5500) report else
            report.take(800) + "\n...[truncated, newest tail]...\n" +
                report.takeLast(4600)
        val enc = { value: String ->
            URLEncoder.encode(value, "UTF-8").replace("+", "%20")
        }
        return "$ISSUES_URL?title=${enc(title.take(120))}&body=${enc(body)}"
    }
}
