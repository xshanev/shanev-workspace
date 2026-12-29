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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class AppUpdate(
    val versionName: String,
    val releaseNotes: String,
    val apkUrl: String,
    val apkSizeBytes: Long
)

/**
 * In-app updates from GitHub Releases. The repository must be public for
 * the unauthenticated Releases API to answer; no token is embedded.
 */
object UpdateChecker {

    private const val RELEASES_API =
        "https://api.github.com/repos/xshanev/shanev-workspace/releases/latest"

    suspend fun check(currentVersion: String): AppUpdate? =
        withContext(Dispatchers.IO) {
            val connection = URL(RELEASES_API).openConnection() as HttpURLConnection
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "ShanevSpace")
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            if (connection.responseCode != 200) return@withContext null
            val json = JSONObject(
                connection.inputStream.bufferedReader().readText()
            )
            val tag = json.optString("tag_name").removePrefix("v")
            if (tag.isBlank() || !isNewer(tag, currentVersion)) {
                return@withContext null
            }
            val assets = json.optJSONArray("assets") ?: return@withContext null
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                val name = asset.optString("name")
                if (name.endsWith(".apk", ignoreCase = true)) {
                    return@withContext AppUpdate(
                        versionName = tag,
                        releaseNotes = json.optString("body"),
                        apkUrl = asset.optString("browser_download_url"),
                        apkSizeBytes = asset.optLong("size")
                    )
                }
            }
            null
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

    /** Downloads the APK, then opens the system installer. */
    fun downloadAndInstall(context: Context, update: AppUpdate) {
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
