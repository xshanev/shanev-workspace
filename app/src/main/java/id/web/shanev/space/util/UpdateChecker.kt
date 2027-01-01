package id.web.shanev.space.util

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

data class AppUpdate(
    val versionName: String,
    val releaseNotes: String,
    val apkUrl: String,
    val apkSizeBytes: Long,
    val deltaUrl: String? = null,
    val deltaSizeBytes: Long = 0,
    val publishedAt: String = "",
    val fromVersion: String = ""
) {
    fun meta(): UpdateMeta = UpdateMeta(
        versionName = versionName,
        fromVersion = fromVersion,
        publishedAt = publishedAt,
        apkSizeBytes = apkSizeBytes,
        deltaSizeBytes = if (deltaUrl != null) deltaSizeBytes else 0
    )
    /** Bytes the user actually downloads (delta when available). */
    val downloadSizeBytes: Long
        get() = if (deltaUrl != null && deltaSizeBytes > 0) {
            deltaSizeBytes
        } else {
            apkSizeBytes
        }
}

/**
 * In-app updates from GitHub Releases. The repository must be public for
 * the unauthenticated Releases API to answer; no token is embedded.
 */
object UpdateChecker {

    /**
     * Repo name candidates, newest first. The repository may be
     * renamed shanev-workspace -> Shanev-Space; GitHub redirects
     * the old name, but trying the new name first keeps updates
     * working even if that redirect ever stops, and falling back
     * to the old name keeps this build working before the rename
     * happens (the new name 404s until then). Never create a new
     * repository under the old name: that breaks the redirect and
     * strands every installed version on a dead update URL.
     */
    internal val REPO_CANDIDATES = listOf(
        "xshanev/Shanev-Space",
        "xshanev/shanev-workspace"
    )

    /** GET JSON from the first repo candidate that answers 200. */
    private fun fetchRepoJson(path: String): JSONObject {
        var lastCode = 0
        for (repo in REPO_CANDIDATES) {
            val connection = URL(
                "https://api.github.com/repos/$repo/$path"
            ).openConnection() as HttpURLConnection
            connection.setRequestProperty(
                "Accept", "application/vnd.github+json"
            )
            connection.setRequestProperty("User-Agent", "ShanevSpace")
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            // HttpURLConnection follows the 301 GitHub sends for a
            // renamed repository on GET, so the legacy candidate
            // also resolves after the rename.
            lastCode = connection.responseCode
            if (lastCode == 200) {
                return JSONObject(
                    connection.inputStream.bufferedReader().readText()
                )
            }
            connection.disconnect()
        }
        error("GitHub releases HTTP $lastCode")
    }

    suspend fun check(currentVersion: String): AppUpdate? =
        checkDetailed(currentVersion).getOrNull()

    /**
     * Like [check] but distinguishes "no update" (success, null)
     * from "check failed" (failure), so the background worker can
     * retry instead of silently giving up until the next period.
     * GitHub's unauthenticated API is rate-limited per IP, so a
     * 403/429 here is a real, retryable outcome.
     */
    suspend fun checkDetailed(
        currentVersion: String
    ): Result<AppUpdate?> = runCatching {
        withContext(Dispatchers.IO) {
            val json = fetchRepoJson("releases/latest")
            val tag = json.optString("tag_name").removePrefix("v")
            if (tag.isBlank() || !isNewer(tag, currentVersion)) {
                return@withContext null
            }
            val assets = json.optJSONArray("assets") ?: return@withContext null
            var apk: AppUpdate? = null
            var deltaUrl: String? = null
            var deltaSize = 0L
            // Delta asset naming: shanev-space-v<new>-from-<current>.delta
            val deltaSuffix = "-from-$currentVersion.delta"
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                val name = asset.optString("name")
                when {
                    name.endsWith(".apk", ignoreCase = true) -> apk = AppUpdate(
                        versionName = tag,
                        releaseNotes = json.optString("body"),
                        apkUrl = asset.optString("browser_download_url"),
                        apkSizeBytes = asset.optLong("size"),
                        publishedAt = json.optString("published_at"),
                        fromVersion = currentVersion
                    )
                    name.endsWith(deltaSuffix, ignoreCase = true) -> {
                        deltaUrl = asset.optString("browser_download_url")
                        deltaSize = asset.optLong("size")
                    }
                }
            }
            apk?.copy(deltaUrl = deltaUrl, deltaSizeBytes = deltaSize)
        }
    }

    /**
     * Release notes for an already-installed version (What's New),
     * from its GitHub tag. Null when offline or the tag is unknown;
     * the caller falls back to cached or local text.
     */
    data class ReleaseInfo(
        val notes: String,
        val meta: UpdateMeta
    )

    /** Notes + asset metadata for an installed version. */
    suspend fun fetchReleaseInfo(
        versionName: String,
        fromVersion: String = ""
    ): ReleaseInfo? =
        withContext(Dispatchers.IO) {
            runCatching {
                val json = fetchRepoJson(
                    "releases/tags/v$versionName"
                )
                var apkSize = 0L
                var deltaSize = 0L
                val assets = json.optJSONArray("assets")
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.getJSONObject(i)
                        val name = asset.optString("name")
                        when {
                            name.endsWith(".apk", true) ->
                                apkSize = asset.optLong("size")
                            name.endsWith(
                                "-from-$fromVersion.delta", true
                            ) && fromVersion.isNotBlank() ->
                                deltaSize = asset.optLong("size")
                        }
                    }
                }
                ReleaseInfo(
                    notes = json.optString("body"),
                    meta = UpdateMeta(
                        versionName = versionName,
                        fromVersion = fromVersion,
                        publishedAt = json.optString("published_at"),
                        apkSizeBytes = apkSize,
                        deltaSizeBytes = deltaSize
                    )
                )
            }.getOrNull()
        }

    suspend fun fetchReleaseNotes(versionName: String): String? =
        withContext(Dispatchers.IO) {
            runCatching {
                fetchRepoJson("releases/tags/v$versionName")
                    .optString("body").takeIf { it.isNotBlank() }
            }.getOrNull()
        }

    internal fun isNewer(candidate: String, current: String): Boolean {
        val a = candidate.split(".").map { it.toIntOrNull() ?: 0 }
        val b = current.split(".").map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    enum class DownloadPhase { DOWNLOADING, INSTALLING, FAILED }

    data class DownloadState(
        val versionName: String,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val speedBytesPerSec: Long,
        val phase: DownloadPhase,
        val error: String? = null
    ) {
        val percent: Int
            get() = if (totalBytes > 0) {
                ((downloadedBytes * 100) / totalBytes)
                    .toInt().coerceIn(0, 100)
            } else 0
    }

    private val _downloadState = MutableStateFlow<DownloadState?>(null)
    val downloadState: StateFlow<DownloadState?> = _downloadState

    private val downloadScope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var downloadJob: Job? = null
    @Volatile
    private var activeCall: okhttp3.Call? = null

    fun dismissDownloadState() {
        if (_downloadState.value?.phase != DownloadPhase.DOWNLOADING) {
            _downloadState.value = null
        }
    }

    fun cancelDownload() {
        activeCall?.cancel()
        downloadJob?.cancel()
        downloadJob = null
        _downloadState.value = null
    }

    /**
     * Downloads the APK with visible progress (MB, percent, speed),
     * then opens the system installer. The old DownloadManager path
     * gave no in-app sign that anything was happening.
     */
    fun downloadAndInstall(context: Context, update: AppUpdate) {
        if (_downloadState.value?.phase == DownloadPhase.DOWNLOADING) {
            return
        }
        val appContext = context.applicationContext
        _downloadState.value = DownloadState(
            versionName = update.versionName,
            downloadedBytes = 0,
            // Delta size when patching, never the full APK size:
            // the first frame must already show the final total.
            totalBytes = update.downloadSizeBytes,
            speedBytesPerSec = 0,
            phase = DownloadPhase.DOWNLOADING
        )
        downloadJob = downloadScope.launch {
            val result = runCatching {
                val dir = File(appContext.cacheDir, "updates")
                    .apply { mkdirs() }
                val partFile = File(
                    dir, "shanev-space-${update.versionName}.apk.part"
                )
                val apkFile = File(
                    dir, "shanev-space-${update.versionName}.apk"
                )
                val client = OkHttpClient.Builder()
                    .connectTimeout(15, TimeUnit.SECONDS)
                    .readTimeout(30, TimeUnit.SECONDS)
                    .build()
                val call = client.newCall(
                    Request.Builder()
                        .url(update.deltaUrl ?: update.apkUrl)
                        .header("User-Agent", "ShanevSpace")
                        .build()
                )
                activeCall = call
                call.execute().use { response ->
                    check(response.isSuccessful) {
                        "Download failed (HTTP ${response.code})"
                    }
                    val body = response.body
                        ?: error("Download failed (empty response)")
                    val responseTotal = body.contentLength()
                    val total = UpdateDownloadSize.confirmed(
                        knownBytes = update.downloadSizeBytes,
                        contentLength = responseTotal
                    )
                    var downloaded = 0L
                    var lastReportAt = System.currentTimeMillis()
                    var lastReportBytes = 0L
                    var speed = 0L
                    body.byteStream().use { input ->
                        partFile.outputStream().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val read = input.read(buffer)
                                if (read == -1) break
                                output.write(buffer, 0, read)
                                downloaded += read
                                val now = System.currentTimeMillis()
                                if (now - lastReportAt >= 250) {
                                    val instant = (downloaded -
                                        lastReportBytes) * 1000 /
                                        (now - lastReportAt)
                                    speed = if (speed == 0L) instant
                                    else (speed * 2 + instant) / 3
                                    lastReportAt = now
                                    lastReportBytes = downloaded
                                    _downloadState.value = DownloadState(
                                        versionName = update.versionName,
                                        downloadedBytes = downloaded,
                                        totalBytes = total,
                                        speedBytesPerSec = speed,
                                        phase = DownloadPhase.DOWNLOADING
                                    )
                                }
                            }
                        }
                    }
                    check(
                        responseTotal <= 0 ||
                            downloaded >= responseTotal
                    ) {
                        "Download incomplete " +
                            "($downloaded of $responseTotal bytes)"
                    }
                    _downloadState.value = DownloadState(
                        versionName = update.versionName,
                        downloadedBytes = downloaded,
                        totalBytes = total,
                        speedBytesPerSec = speed,
                        phase = DownloadPhase.INSTALLING
                    )
                }
                if (apkFile.exists()) apkFile.delete()
                if (update.deltaUrl != null) {
                    // Reconstruct the byte-identical APK from the
                    // installed one; hash-verified inside assemble().
                    val installed = File(
                        appContext.applicationInfo.sourceDir
                    )
                    DeltaUpdate.assemble(installed, partFile, apkFile)
                    partFile.delete()
                } else {
                    check(partFile.renameTo(apkFile)) {
                        "Could not prepare the downloaded APK"
                    }
                }
                val uri = FileProvider.getUriForFile(
                    appContext,
                    appContext.packageName + ".fileprovider",
                    apkFile
                )
                val install = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(
                        uri, "application/vnd.android.package-archive"
                    )
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appContext.startActivity(install)
            }
            activeCall = null
            if (result.isFailure) {
                val failure = result.exceptionOrNull()
                if (update.deltaUrl != null &&
                    failure !is kotlinx.coroutines.CancellationException
                ) {
                    // Delta base mismatch/corrupt patch: fall back to
                    // the full APK instead of failing the update.
                    _downloadState.value = null
                    downloadAndInstall(
                        appContext, update.copy(deltaUrl = null)
                    )
                    return@launch
                }
                if (failure is kotlinx.coroutines.CancellationException ||
                    failure?.message?.contains("Canceled") == true
                ) {
                    _downloadState.value = null
                } else {
                    _downloadState.value = DownloadState(
                        versionName = update.versionName,
                        downloadedBytes = _downloadState.value
                            ?.downloadedBytes ?: 0,
                        totalBytes = _downloadState.value
                            ?.totalBytes
                            ?.takeIf { it > 0 }
                            ?: update.downloadSizeBytes,
                        speedBytesPerSec = 0,
                        phase = DownloadPhase.FAILED,
                        error = failure?.message
                            ?: "Download failed"
                    )
                }
            }
        }
    }

    /** Fallback: system DownloadManager, no in-app progress. */
    fun downloadAndInstallViaManager(context: Context, update: AppUpdate) {
        _downloadState.value = null
        val fileName = "shanev-space-${update.versionName}.apk"
        val request = DownloadManager.Request(Uri.parse(update.apkUrl))
            .setTitle("Shanev Space ${update.versionName}")
            .setDescription("Downloading update")
            .setNotificationVisibility(
                DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
            )
            .setDestinationInExternalFilesDir(
                context, Environment.DIRECTORY_DOWNLOADS, fileName
            )
        val manager = context.getSystemService(DownloadManager::class.java)
        val downloadId = manager.enqueue(request)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                val id = intent.getLongExtra(
                    DownloadManager.EXTRA_DOWNLOAD_ID, -1
                )
                if (id != downloadId) return
                runCatching { ctx.unregisterReceiver(this) }
                val uri = manager.getUriForDownloadedFile(downloadId)
                    ?: return
                val install = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching { ctx.startActivity(install) }
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
            ContextCompat.RECEIVER_EXPORTED
        )
    }
}
