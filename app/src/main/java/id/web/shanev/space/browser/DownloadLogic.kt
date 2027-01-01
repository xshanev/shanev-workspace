package id.web.shanev.space.browser

import java.net.URLDecoder
import java.nio.charset.Charset

/** Pure, unit-testable download metadata / policy logic. No Android types. */
object DownloadLogic {

    // REMOVE-AFTER-PROOF: redundant blob-capture strategies raced
    // in parallel until device evidence shows which one actually
    // delivers complete files; losers are then deleted.
    // A transfer-to-top-frame, B origin-frame stream,
    // C independent fetch(blobUrl), D registry object stream,
    // E anchor-click intercept (detection only).
    val CAPTURE_STRATEGIES = listOf("A", "B", "C", "D", "E")

    fun parseStrategies(raw: String?): Set<String> =
        (raw ?: "").split(",").map { it.trim().uppercase() }
            .filter { it in CAPTURE_STRATEGIES }.toSet()
            .ifEmpty { setOf("B", "C") }

    // ---- preview vs download intent ----
    //
    // A blob:/data: URL is not a download by itself. Sites use blob
    // URLs for in-page previews (iframe src, PDF/image viewer,
    // artifact panel) at least as often as for saving files, and
    // treating every blob navigation/anchor as a download hijacks
    // the site's own preview (device 2027-01-01: preview click
    // auto-downloaded). Download only on an explicit signal:
    // download attribute, explicit save/download/export control,
    // Content-Disposition: attachment, save picker, retry, or the
    // user choosing download. Everything else is preview/navigation
    // and the WebView displays it; if the content genuinely cannot
    // be displayed, DownloadListener fires and that is the fallback.
    enum class BlobIntent { PREVIEW, DOWNLOAD }

    data class IntentDecision(
        val intent: BlobIntent,
        val reason: String
    )

    private fun normalisedLabel(label: String?): String =
        (label ?: "").lowercase()
            .replace(Regex("[_-]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    fun isPreviewLabel(label: String?): Boolean =
        Regex(
            "\\b(preview|pratinjau|view|lihat|open|buka|" +
                "tampilkan|show)\\b"
        ).containsMatchIn(normalisedLabel(label))

    fun isExplicitDownloadLabel(label: String?): Boolean =
        Regex(
            "\\b(download|unduh|save|simpan|export|ekspor)\\b"
        ).containsMatchIn(normalisedLabel(label))

    fun isAttachmentDisposition(
        contentDisposition: String?
    ): Boolean = contentDisposition?.trim()
        ?.startsWith("attachment", ignoreCase = true) == true

    /** MIME types a WebView can normally render as a preview. */
    fun isPreviewableMime(mimeType: String?): Boolean {
        val mime = mimeType?.substringBefore(';')?.trim()
            ?.lowercase().orEmpty()
        return mime.startsWith("image/") ||
            mime.startsWith("video/") ||
            mime.startsWith("audio/") ||
            mime in setOf(
                "text/html", "text/plain", "text/csv",
                "application/json", "application/pdf",
                "image/svg+xml"
            )
    }

    /**
     * Classify one blob/data action. [via] is the mechanism that
     * surfaced it (click, anchor-click, dispatch, window-open,
     * location, navigation, iframe-src, download-listener,
     * save-picker, retry). Recent explicit intent is the label of
     * the control the user just tapped, for sites whose save flow
     * creates a bare blob anchor/navigation asynchronously.
     */
    fun classifyBlobIntent(
        via: String,
        hasDownloadAttribute: Boolean = false,
        label: String? = null,
        target: String? = null,
        isSubframe: Boolean = false,
        contentDisposition: String? = null,
        recentExplicitDownload: Boolean = false,
        recentPreview: Boolean = false,
        userChoseDownload: Boolean = false
    ): IntentDecision = when {
        userChoseDownload -> IntentDecision(
            BlobIntent.DOWNLOAD, "user-choice"
        )
        isAttachmentDisposition(contentDisposition) ->
            IntentDecision(
                BlobIntent.DOWNLOAD,
                "content-disposition-attachment"
            )
        hasDownloadAttribute -> IntentDecision(
            BlobIntent.DOWNLOAD, "download-attribute"
        )
        via == "save-picker" -> IntentDecision(
            BlobIntent.DOWNLOAD, "save-picker"
        )
        via == "retry" -> IntentDecision(
            BlobIntent.DOWNLOAD, "retry"
        )
        isPreviewLabel(label) -> IntentDecision(
            BlobIntent.PREVIEW, "preview-label"
        )
        isExplicitDownloadLabel(label) -> IntentDecision(
            BlobIntent.DOWNLOAD, "explicit-label"
        )
        isSubframe || via == "iframe-src" ||
            via == "embed-src" -> IntentDecision(
            BlobIntent.PREVIEW, "iframe-src"
        )
        recentExplicitDownload -> IntentDecision(
            BlobIntent.DOWNLOAD, "recent-explicit-download"
        )
        recentPreview -> IntentDecision(
            BlobIntent.PREVIEW, "recent-preview"
        )
        target == "_blank" || via == "window-open" ->
            IntentDecision(BlobIntent.PREVIEW, "window-open")
        via == "download-listener" -> IntentDecision(
            // WebView itself decided this cannot be displayed
            // inline (non-viewable type or attachment): the
            // browser-standard fallback is a download.
            BlobIntent.DOWNLOAD, "download-listener"
        )
        else -> IntentDecision(
            BlobIntent.PREVIEW,
            when (via) {
                "click" -> "plain-anchor"
                "anchor-click", "dispatch" ->
                    "plain-programmatic-anchor"
                "location", "navigation" -> "plain-navigation"
                else -> "plain-$via"
            }
        )
    }

    /** Reasons allowed to start a blob download via requestBlob. */
    fun isExplicitDownloadReason(reason: String?): Boolean =
        reason in setOf(
            "explicit-download", "recent-explicit-download",
            "download-attribute", "explicit-label",
            "content-disposition-attachment", "save-picker",
            "retry", "user-choice"
        )

    /** Final failure only when every expected strategy failed. */
    fun allStrategiesFailed(
        expected: Set<String>, failed: Set<String>,
        activeAttempts: Int, hasWinner: Boolean
    ): Boolean = !hasWinner && activeAttempts == 0 &&
        expected.isNotEmpty() && failed.containsAll(expected)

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

    // ---- multipart/form-data form capture (download replay) ----

    /**
     * Hard cap on the total File bytes captured from one multipart
     * form so it can be replayed once for a download. Above this the
     * capture is refused honestly (never replayed incomplete): the
     * original submission still reaches the site untouched, only the
     * attachment-download replay is unavailable.
     */
    const val MULTIPART_CAPTURE_CAP_BYTES: Long = 32L * 1024 * 1024

    /** One file part of a captured multipart form (name + size only). */
    data class CapturedFilePart(val fileName: String, val sizeBytes: Long)

    fun isMultipartEnctype(enctype: String?): Boolean =
        enctype?.substringBefore(';')?.trim()
            ?.equals("multipart/form-data", ignoreCase = true) == true

    /** Total declared File bytes fit the capture cap (0 is allowed). */
    fun multipartCaptureAllowed(totalFileBytes: Long): Boolean =
        totalFileBytes in 0..MULTIPART_CAPTURE_CAP_BYTES

    /**
     * One incoming base64 chunk fits both the part's declared size
     * and the capture cap. Guards native cache writes against a page
     * streaming more than it declared at capture time.
     */
    fun multipartChunkFits(
        partReceivedBytes: Long, chunkBytes: Long,
        partDeclaredBytes: Long, totalReceivedBytes: Long
    ): Boolean =
        chunkBytes >= 0 && partDeclaredBytes >= 0 &&
            partReceivedBytes >= 0 && totalReceivedBytes >= 0 &&
            partReceivedBytes + chunkBytes <= partDeclaredBytes &&
            totalReceivedBytes + chunkBytes <= MULTIPART_CAPTURE_CAP_BYTES

    /**
     * File name for a replayed multipart part. A blank name stays
     * blank: that is exactly what a browser sends for a file input
     * with nothing selected, and servers distinguish it. Path
     * separators, quotes and control characters are stripped so the
     * name can never break out of the Content-Disposition header.
     */
    fun sanitiseMultipartFileName(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val cleaned = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[\\u0000-\\u001f\"\\\\]"), "_")
            .trim().trim('.')
        return cleaned.ifBlank { "file" }.take(180)
    }

    /** Human size for the replay confirmation dialog. */
    fun formatCaptureBytes(bytes: Long): String = when {
        bytes < 0 -> "?"
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 ->
            String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
        else ->
            String.format(
                java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024)
            )
    }

    /**
     * Dialog lines naming every attached file that would be sent
     * again, so consent is informed. Empty-file parts (nothing
     * selected) are counted, not named. At most [maxListed] names
     * are spelled out; the rest collapse into one line.
     */
    fun multipartAttachmentSummary(
        files: List<CapturedFilePart>, maxListed: Int = 5
    ): String {
        val named = files.filter { it.fileName.isNotBlank() }
        val emptyCount = files.size - named.size
        val lines = mutableListOf<String>()
        named.take(maxListed).forEach {
            lines += "• ${it.fileName} (${formatCaptureBytes(it.sizeBytes)})"
        }
        if (named.size > maxListed) {
            lines += "• …and ${named.size - maxListed} more file(s)"
        }
        if (emptyCount > 0) {
            lines += "• $emptyCount empty file field(s)"
        }
        return lines.joinToString("\n")
    }

    // ---- save destination + notification dedupe (pure) ----

    enum class SaveAttempt {
        CHOSEN_DOCUMENT, CHOSEN_FOLDER, MEDIASTORE_DOWNLOADS,
        APP_EXTERNAL_DOWNLOADS, ASK_USER
    }

    /**
     * Ordered save fallbacks. A captured file is never thrown away
     * because one destination refused it: chosen SAF document /
     * folder first when the user picked one, then MediaStore
     * Downloads, then app-external Downloads (always writable, no
     * permission), and only then ask the user with the cache file
     * still intact. ASK mode asks first by design.
     */
    fun saveAttempts(
        mode: String, hasChosenDocument: Boolean,
        hasChosenFolder: Boolean
    ): List<SaveAttempt> = when {
        hasChosenDocument -> listOf(
            SaveAttempt.CHOSEN_DOCUMENT,
            SaveAttempt.MEDIASTORE_DOWNLOADS,
            SaveAttempt.APP_EXTERNAL_DOWNLOADS,
            SaveAttempt.ASK_USER
        )
        mode == "ASK" -> listOf(
            SaveAttempt.ASK_USER,
            SaveAttempt.MEDIASTORE_DOWNLOADS,
            SaveAttempt.APP_EXTERNAL_DOWNLOADS
        )
        mode == "FOLDER" && hasChosenFolder -> listOf(
            SaveAttempt.CHOSEN_FOLDER,
            SaveAttempt.MEDIASTORE_DOWNLOADS,
            SaveAttempt.APP_EXTERNAL_DOWNLOADS,
            SaveAttempt.ASK_USER
        )
        else -> listOf(
            SaveAttempt.MEDIASTORE_DOWNLOADS,
            SaveAttempt.APP_EXTERNAL_DOWNLOADS,
            SaveAttempt.ASK_USER
        )
    }

    /** MIME safe for MediaStore insert; parameters/wildcards dropped. */
    fun mediaStoreMime(mimeType: String?): String {
        val clean = mimeType?.substringBefore(';')?.trim()?.lowercase()
            .orEmpty()
        return if (clean.matches(
                Regex("[a-z0-9!#$&^_.+-]+/[a-z0-9!#$&^_.+-]+")
            )
        ) clean else "application/octet-stream"
    }

    /** Identical site notifications inside this window collapse. */
    const val NOTIFICATION_DEDUPE_WINDOW_MS: Long = 10 * 60 * 1000L

    fun isDuplicateNotification(
        existingAt: Long, now: Long,
        windowMs: Long = NOTIFICATION_DEDUPE_WINDOW_MS
    ): Boolean = existingAt > 0 && now >= existingAt &&
        now - existingAt <= windowMs

    /**
     * Progress notifications update in place at most this often;
     * status transitions (done/error/stalled) always go through.
     */
    const val DOWNLOAD_NOTIFY_THROTTLE_MS: Long = 1_500L

    fun shouldPostDownloadNotification(
        lastSignature: String?, signature: String,
        lastAt: Long, now: Long, force: Boolean
    ): Boolean {
        if (signature == lastSignature) return false
        if (force) return true
        return now - lastAt >= DOWNLOAD_NOTIFY_THROTTLE_MS
    }
}
