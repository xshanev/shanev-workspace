package id.web.shanev.space.browser.proxy

import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/**
 * On-demand Mihomo core download. The binary is NOT bundled in the APK
 * (keeps the release small); it is fetched once from MetaCubeX/mihomo
 * GitHub Releases into app-private storage when the user first enables
 * the proxy, then reused.
 */
object CoreDownloader {

    data class Progress(
        val percent: Int,
        val downloadedBytes: Long,
        val totalBytes: Long
    )

    private val _progress = MutableStateFlow<Progress?>(null)
    val progress: StateFlow<Progress?> = _progress

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    fun binaryFile(context: Context): File =
        File(context.filesDir, "libmihomo.so")

    private fun versionFile(context: Context): File =
        File(context.filesDir, "mihomo-core.version")

    fun isDownloaded(context: Context): Boolean {
        val binary = binaryFile(context)
        return binary.exists() && binary.length() > 1_000_000 &&
            versionFile(context).exists()
    }

    fun downloadedVersion(context: Context): String? =
        runCatching { versionFile(context).readText().trim() }
            .getOrNull()?.takeIf { it.isNotBlank() }

    /** Asset name prefix for this device's primary ABI, or null. */
    fun assetPrefix(): String? = when (Build.SUPPORTED_ABIS.firstOrNull()) {
        "arm64-v8a" -> "mihomo-android-arm64-v8"
        "armeabi-v7a", "armeabi" -> "mihomo-android-armv7"
        "x86_64" -> "mihomo-android-amd64"
        else -> null
    }

    /**
     * Ensures the core binary exists, downloading it with progress if
     * needed. Blocking; call from a background thread. Throws with a
     * user-readable message on failure.
     */
    fun ensureCore(context: Context): File {
        val binary = binaryFile(context)
        if (isDownloaded(context)) {
            binary.setExecutable(true, false)
            return binary
        }
        val prefix = assetPrefix()
            ?: throw IllegalStateException(
                "No Mihomo core for this device architecture " +
                    "(${Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"})"
            )
        val (tag, url) = latestAsset(prefix)
        downloadAndExtract(context, url, binary)
        check(binary.exists() && binary.length() > 1_000_000) {
            "Downloaded Mihomo core looks corrupt; try again"
        }
        binary.setExecutable(true, false)
        versionFile(context).writeText(tag)
        return binary
    }

    private fun latestAsset(prefix: String): Pair<String, String> {
        val request = Request.Builder()
            .url(
                "https://api.github.com/repos/MetaCubeX/mihomo" +
                    "/releases/latest"
            )
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "ShanevSpace")
            .build()
        val body = client.newCall(request).execute().use { response ->
            check(response.isSuccessful) {
                "Could not check Mihomo releases (HTTP ${response.code})"
            }
            response.body?.string().orEmpty()
        }
        val json = JSONObject(body)
        val tag = json.optString("tag_name")
        val assets = json.optJSONArray("assets")
            ?: throw IllegalStateException("Mihomo release has no assets")
        for (i in 0 until assets.length()) {
            val asset = assets.getJSONObject(i)
            val name = asset.optString("name")
            if (name.startsWith(prefix) && name.endsWith(".gz")) {
                return tag to asset.optString("browser_download_url")
            }
        }
        throw IllegalStateException(
            "No Mihomo Android core ($prefix) in release $tag"
        )
    }

    private fun downloadAndExtract(
        context: Context,
        url: String,
        binary: File
    ) {
        val request = Request.Builder().url(url)
            .header("User-Agent", "ShanevSpace")
            .build()
        val tempGz = File(context.filesDir, "libmihomo.so.gz.tmp")
        val tempOut = File(context.filesDir, "libmihomo.so.tmp")
        try {
            client.newCall(request).execute().use { response ->
                check(response.isSuccessful) {
                    "Mihomo download failed (HTTP ${response.code})"
                }
                val responseBody = response.body
                    ?: throw IllegalStateException("Empty Mihomo download")
                val total = responseBody.contentLength()
                var downloaded = 0L
                _progress.value = Progress(0, 0, total)
                responseBody.byteStream().use { input ->
                    FileOutputStream(tempGz).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            val percent = if (total > 0) {
                                (downloaded * 100 / total).toInt()
                                    .coerceIn(0, 100)
                            } else 0
                            _progress.value =
                                Progress(percent, downloaded, total)
                        }
                    }
                }
            }
            GZIPInputStream(tempGz.inputStream()).use { gzip ->
                FileOutputStream(tempOut).use { output ->
                    gzip.copyTo(output, 64 * 1024)
                }
            }
            if (binary.exists()) binary.delete()
            check(tempOut.renameTo(binary)) {
                "Could not install Mihomo core"
            }
        } finally {
            _progress.value = null
            tempGz.delete()
            tempOut.delete()
        }
    }
}
