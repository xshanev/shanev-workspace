package id.web.shanev.space.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import id.web.shanev.space.domain.UrlValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Downloads a website's own favicon into app-private storage.
 *
 * Strategy: fetch the page HTML (capped), look for <link rel="icon">, fall
 * back to /favicon.ico on the same origin. No third-party favicon service is
 * used, so the list of sites a user adds is never sent anywhere else.
 */
object FaviconFetcher {

    private const val MAX_HTML_BYTES = 256 * 1024
    private const val MAX_ICON_BYTES = 512 * 1024

    suspend fun fetch(context: Context, websiteId: Long, siteUrl: String): String? =
        withContext(Dispatchers.IO) {
            val origin = UrlValidator.originOf(siteUrl) ?: return@withContext null
            val candidates = mutableListOf<String>()
            fetchHtml(siteUrl)?.let { html ->
                candidates += parseIconLinks(html, origin)
            }
            candidates += "$origin/favicon.ico"
            candidates += "$origin/favicon.png"

            for (candidate in candidates.distinct()) {
                val bitmap = downloadBitmap(candidate) ?: continue
                val dir = File(context.filesDir, "favicons").apply { mkdirs() }
                val file = File(dir, "site_$websiteId.png")
                file.outputStream().use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                return@withContext file.absolutePath
            }
            null
        }

    fun delete(path: String?) {
        if (path != null) runCatching { File(path).delete() }
    }

    internal fun parseIconLinks(html: String, origin: String): List<String> {
        val linkRegex = Regex("<link[^>]+>", RegexOption.IGNORE_CASE)
        val relRegex = Regex("""rel\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        val hrefRegex = Regex("""href\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        val sizesRegex = Regex("""sizes\s*=\s*["'](\d+)x\d+["']""", RegexOption.IGNORE_CASE)
        data class Icon(val url: String, val size: Int, val apple: Boolean)
        val icons = mutableListOf<Icon>()
        for (tag in linkRegex.findAll(html)) {
            val rel = relRegex.find(tag.value)?.groupValues?.get(1)?.lowercase() ?: continue
            if ("icon" !in rel) continue
            val href = hrefRegex.find(tag.value)?.groupValues?.get(1) ?: continue
            if (href.startsWith("data:")) continue
            val absolute = when {
                href.startsWith("http://") || href.startsWith("https://") -> href
                href.startsWith("//") -> "https:$href"
                href.startsWith("/") -> origin + href
                else -> "$origin/$href"
            }
            val size = sizesRegex.find(tag.value)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            icons += Icon(absolute, size, "apple" in rel)
        }
        // Prefer a reasonably large icon, apple-touch-icon is usually 180px.
        return icons
            .sortedWith(compareByDescending<Icon> { it.apple }.thenByDescending { it.size })
            .map { it.url }
    }

    private fun fetchHtml(url: String): String? = runCatching {
        val connection = open(url)
        try {
            if (connection.responseCode !in 200..299) return null
            val contentType = connection.contentType ?: ""
            if ("html" !in contentType && contentType.isNotEmpty()) return null
            connection.inputStream.use { input ->
                val buffer = ByteArray(MAX_HTML_BYTES)
                var read = 0
                while (read < buffer.size) {
                    val n = input.read(buffer, read, buffer.size - read)
                    if (n == -1) break
                    read += n
                }
                String(buffer, 0, read, Charsets.UTF_8)
            }
        } finally {
            connection.disconnect()
        }
    }.getOrNull()

    private fun downloadBitmap(url: String): Bitmap? = runCatching {
        val connection = open(url)
        try {
            if (connection.responseCode !in 200..299) return null
            val bytes = connection.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = input.read(chunk)
                    if (n == -1) break
                    total += n
                    if (total > MAX_ICON_BYTES) return null
                    out.write(chunk, 0, n)
                }
                out.toByteArray()
            }
            // ICO files: BitmapFactory cannot decode them on all versions;
            // extract the largest PNG/BMP entry when needed.
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?: decodeIco(bytes)
        } finally {
            connection.disconnect()
        }
    }.getOrNull()

    /** Minimal ICO reader: returns the largest embedded PNG image, if any. */
    internal fun decodeIco(bytes: ByteArray): Bitmap? {
        if (bytes.size < 6) return null
        fun u16(offset: Int): Int =
            (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
        fun u32(offset: Int): Int =
            (bytes[offset].toInt() and 0xFF) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 3].toInt() and 0xFF) shl 24)
        if (u16(0) != 0 || u16(2) != 1) return null
        val count = u16(4)
        var best: Bitmap? = null
        var bestSize = -1
        for (i in 0 until count) {
            val entry = 6 + i * 16
            if (entry + 16 > bytes.size) break
            val width = bytes[entry].toInt() and 0xFF
            val size = u32(entry + 8)
            val offset = u32(entry + 12)
            if (offset < 0 || size <= 0 || offset + size > bytes.size) continue
            val isPng = size > 8 &&
                bytes[offset] == 0x89.toByte() && bytes[offset + 1] == 'P'.code.toByte()
            if (!isPng) continue
            val bitmap = BitmapFactory.decodeByteArray(bytes, offset, size) ?: continue
            val effectiveWidth = if (width == 0) 256 else width
            if (effectiveWidth > bestSize) {
                bestSize = effectiveWidth
                best = bitmap
            }
        }
        return best
    }

    private fun open(url: String): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 8_000
        connection.readTimeout = 8_000
        connection.instanceFollowRedirects = true
        connection.setRequestProperty(
            "User-Agent",
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36 ShanevSpace/1.0"
        )
        connection.setRequestProperty("Accept", "text/html,image/*,*/*;q=0.8")
        return connection
    }
}
