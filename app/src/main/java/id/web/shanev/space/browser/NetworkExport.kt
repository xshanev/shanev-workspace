package id.web.shanev.space.browser

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Desktop-DevTools-style network exports: Copy as cURL, Copy as fetch,
 * Copy all as cURL, and HAR 1.2 export. Headers are the ones captured from
 * the request (including the session Cookie, exactly like desktop
 * DevTools), so treat copied commands as credentials.
 */
object NetworkExport {

    private fun shellQuote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"

    fun asCurl(entry: NetworkEntry): String {
        val builder = StringBuilder()
        builder.append("curl ").append(shellQuote(entry.url))
        if (!entry.method.equals("GET", ignoreCase = true)) {
            builder.append(" \\\n  -X ").append(entry.method.uppercase())
        }
        entry.requestHeaders.forEach { (name, value) ->
            builder.append(" \\\n  -H ")
                .append(shellQuote("$name: $value"))
        }
        entry.requestBody?.takeIf { it.isNotEmpty() }?.let { body ->
            builder.append(" \\\n  --data-raw ").append(shellQuote(body))
        }
        builder.append(" \\\n  --compressed")
        return builder.toString()
    }

    fun allAsCurl(entries: List<NetworkEntry>): String =
        entries.joinToString("\n\n") { asCurl(it) }

    /** Exact request payload, or null when none was captured. */
    fun payloadText(entry: NetworkEntry): String? =
        entry.requestBody?.takeIf { it.isNotEmpty() }

    /**
     * The complete request as plain text: request line, every
     * header with its real value, then the payload. Sensitive
     * headers are masked on screen only; copies carry the real
     * values like desktop DevTools, so treat them as credentials
     * (see [hasSensitiveHeaders]).
     */
    fun fullRequest(entry: NetworkEntry): String {
        val builder = StringBuilder()
        builder.append(entry.method.uppercase()).append(' ')
            .append(entry.url)
        entry.requestHeaders.forEach { (name, value) ->
            builder.append('\n').append(name).append(": ")
                .append(value)
        }
        builder.append("\n\n")
        builder.append(payloadText(entry) ?: "(no payload)")
        if (entry.requestTruncated) {
            builder.append("\n... truncated at 32K chars")
        }
        return builder.toString()
    }

    /** Header names whose values must be treated as secrets. */
    fun sensitiveHeaderNames(entry: NetworkEntry): List<String> =
        entry.requestHeaders.keys.filter { name ->
            name.equals("Authorization", true) ||
                name.equals("Cookie", true) ||
                name.equals("Set-Cookie", true) ||
                name.contains("token", true) ||
                name.contains("api-key", true) ||
                name.contains("apikey", true) ||
                name.contains("secret", true) ||
                name.contains("password", true)
        }

    fun hasSensitiveHeaders(entry: NetworkEntry): Boolean =
        sensitiveHeaderNames(entry).isNotEmpty()

    fun asFetch(entry: NetworkEntry): String {
        val headers = entry.requestHeaders.entries.joinToString(",\n") { (name, value) ->
            "    ${JSONObject.quote(name)}: ${JSONObject.quote(value)}"
        }
        return """
            fetch(${JSONObject.quote(entry.url)}, {
              "headers": {
            $headers
              },
              "method": ${JSONObject.quote(entry.method.uppercase())},
              ${entry.requestBody?.takeIf { it.isNotEmpty() }
                  ?.let { "\"body\": " + JSONObject.quote(it) + "," } ?: ""}
              "credentials": "include"
            });
        """.trimIndent()
    }

    fun asHar(entries: List<NetworkEntry>): String {
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
        val harEntries = JSONArray()
        entries.forEach { entry ->
            val uri = Uri.parse(entry.url)
            val query = JSONArray()
            uri.queryParameterNames.forEach { name ->
                query.put(
                    JSONObject()
                        .put("name", name)
                        .put("value", uri.getQueryParameter(name) ?: "")
                )
            }
            val requestHeaders = JSONArray()
            entry.requestHeaders.forEach { (name, value) ->
                requestHeaders.put(
                    JSONObject().put("name", name).put("value", value)
                )
            }
            val cookies = JSONArray()
            entry.requestHeaders.entries
                .firstOrNull { it.key.equals("Cookie", ignoreCase = true) }
                ?.value
                ?.split(";")
                ?.map { it.trim() }
                ?.filter { it.contains("=") }
                ?.forEach { pair ->
                    cookies.put(
                        JSONObject()
                            .put("name", pair.substringBefore("="))
                            .put("value", pair.substringAfter("="))
                    )
                }
            harEntries.put(
                JSONObject()
                    .put("startedDateTime", iso.format(Date(entry.startedAt)))
                    .put("time", (entry.durationMs ?: 0).toDouble())
                    .put(
                        "request", JSONObject()
                            .put("method", entry.method.uppercase())
                            .put("url", entry.url)
                            .put("httpVersion", "HTTP/1.1")
                            .put("cookies", cookies)
                            .put("headers", requestHeaders)
                            .put("queryString", query)
                            .put("headersSize", -1)
                            .put("bodySize",
                                entry.requestBody?.length ?: -1)
                            .apply {
                                entry.requestBody?.let { body ->
                                    put("postData", JSONObject()
                                        .put("mimeType",
                                            entry.requestHeaders.entries
                                                .firstOrNull {
                                                    it.key.equals(
                                                        "Content-Type", true)
                                                }?.value ?: "")
                                        .put("text", body))
                                }
                            }
                    )
                    .put(
                        "response", JSONObject()
                            .put("status", entry.statusCode ?: 0)
                            .put("statusText", entry.statusText ?: "")
                            .put("httpVersion",
                                entry.protocol ?: "HTTP/1.1")
                            .put("cookies", JSONArray())
                            .put("headers", JSONArray().apply {
                                entry.responseHeaders.forEach { (n, v) ->
                                    put(JSONObject().put("name", n)
                                        .put("value", v))
                                }
                            })
                            .put(
                                "content", JSONObject()
                                    .put("size",
                                        entry.decodedSize
                                            ?: entry.transferSize ?: 0)
                                    .put("compression",
                                        if (entry.decodedSize != null &&
                                            entry.encodedSize != null)
                                            entry.decodedSize!! -
                                                entry.encodedSize!!
                                        else 0)
                                    .put("mimeType", entry.mimeType ?: "")
                                    .apply {
                                        entry.responseBody?.let {
                                            put("text", it)
                                        }
                                    }
                            )
                            .put("redirectURL", "")
                            .put("headersSize", -1)
                            .put("bodySize", entry.transferSize ?: -1)
                    )
                    .put("cache", if (entry.fromCache) JSONObject()
                        .put("afterRequest", JSONObject()
                            .put("comment", "served from cache"))
                        else JSONObject())
                    .put(
                        "timings", JSONObject()
                            .put("send", 0)
                            .put("wait", (entry.durationMs ?: 0).toDouble())
                            .put("receive", 0)
                    )
                    .put("_initiatorType", entry.initiatorType ?: "")
                    .put("_resourceType", entry.displayType)
                    .put("_fromCache", entry.fromCache)
                    .put("_timingDetail", entry.timingDetail ?: "")
                    .put("_initiatorStack", entry.initiatorStack ?: "")
                    .put("_error", entry.error ?: "")
                    .put("_isMainFrame", entry.isMainFrame)
            )
        }
        return JSONObject()
            .put(
                "log", JSONObject()
                    .put("version", "1.2")
                    .put(
                        "creator", JSONObject()
                            .put("name", "Shanev Space")
                            .put("version", "1.0.0")
                    )
                    .put("entries", harEntries)
            )
            .toString(2)
    }

    /** Saves arbitrary text (console log, page source) to Downloads. */
    fun saveTextToDownloads(
        context: Context,
        fileName: String,
        content: String
    ): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = context.contentResolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
            ) ?: error("Could not create file in Downloads")
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(content.toByteArray(Charsets.UTF_8))
            } ?: error("Could not write file")
            return "Downloads/$fileName"
        }
        val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: context.filesDir
        val file = File(dir, fileName)
        file.writeText(content, Charsets.UTF_8)
        return file.absolutePath
    }

    /** Saves the HAR to Downloads (API 29+) or app external files. */
    fun saveHarToDownloads(context: Context, entries: List<NetworkEntry>): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val fileName = "shanev-space-$stamp.har"
        val content = asHar(entries)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, "application/json")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = context.contentResolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
            ) ?: error("Could not create file in Downloads")
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(content.toByteArray(Charsets.UTF_8))
            } ?: error("Could not write HAR file")
            return "Downloads/$fileName"
        }
        val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: context.filesDir
        val file = File(dir, fileName)
        file.writeText(content, Charsets.UTF_8)
        return file.absolutePath
    }
}
