package id.web.shanev.space.util

import android.app.usage.StorageStatsManager
import android.content.Context
import android.os.Process
import android.os.storage.StorageManager as AndroidStorageManager
import id.web.shanev.space.browser.session.WebViewPool
import java.io.File
import java.util.Locale

/**
 * Storage accounting and cache trimming.
 *
 * Totals come from [StorageStatsManager] (the same numbers Android Settings
 * shows: app / user data / cache). Per-account sizes are estimates from the
 * WebView profile directories on disk (`app_webview/<profile>`), because the
 * platform exposes no per-profile accounting API.
 *
 * Clearing cache NEVER touches cookies, localStorage or IndexedDB, so nobody
 * gets logged out. Only HTTP/code/GPU cache directories and the app cache
 * dirs are deleted.
 */
object StorageManager {

    data class Breakdown(
        val appBytes: Long,
        val dataBytes: Long,
        val cacheBytes: Long,
        /** Bytes under app_webview (all profiles + browser), estimate. */
        val webViewBytes: Long
    ) {
        val totalBytes: Long get() = appBytes + dataBytes + cacheBytes
    }

    data class AccountStorage(
        val accountId: Long,
        /** Total profile directory size, estimate; -1 when not found. */
        val totalBytes: Long,
        /** Cache portion inside the profile directory, estimate. */
        val cacheBytes: Long
    )

    private val CACHE_DIR_NAMES = setOf(
        "Cache", "Code Cache", "GPUCache", "Service Worker/CacheStorage",
        "CacheStorage", "blob_storage"
    )

    fun breakdown(context: Context): Breakdown {
        var app = -1L
        var data = -1L
        var cache = -1L
        runCatching {
            val stats = context.getSystemService(StorageStatsManager::class.java)
            val uuid = AndroidStorageManager.UUID_DEFAULT
            val result = stats.queryStatsForUid(uuid, Process.myUid())
            app = result.appBytes
            data = result.dataBytes
            cache = result.cacheBytes
        }
        if (app < 0) {
            // Fallback: walk our own directories.
            val base = context.filesDir.parentFile
            app = runCatching {
                File(context.applicationInfo.sourceDir).length()
            }.getOrDefault(0)
            cache = dirSize(context.cacheDir) +
                (context.externalCacheDir?.let { dirSize(it) } ?: 0)
            data = (base?.let { dirSize(it) } ?: 0) - cache
            if (data < 0) data = 0
        }
        return Breakdown(app, data, cache, dirSize(webViewDir(context)))
    }

    fun webViewDir(context: Context): File =
        File(context.filesDir.parentFile, "app_webview")

    /**
     * Profile directories live directly under app_webview, named after the
     * profile (Chromium also prefixes some builds). Match by exact name or
     * suffix so estimates survive platform layout differences.
     */
    fun profileDirs(context: Context, profileId: String): List<File> {
        val root = webViewDir(context)
        val children = root.listFiles()?.filter { it.isDirectory } ?: return emptyList()
        val exact = children.filter { it.name == profileId }
        if (exact.isNotEmpty()) return exact
        return children.filter { it.name.endsWith(profileId) || it.name.contains(profileId) }
    }

    fun accountStorage(context: Context, accountId: Long, profileId: String): AccountStorage {
        val dirs = profileDirs(context, profileId)
        if (dirs.isEmpty()) return AccountStorage(accountId, -1, -1)
        var total = 0L
        var cache = 0L
        for (dir in dirs) {
            total += dirSize(dir)
            cache += cacheBytesIn(dir)
        }
        return AccountStorage(accountId, total, cache)
    }

    private fun cacheBytesIn(profileDir: File): Long {
        var sum = 0L
        profileDir.walkTopDown().maxDepth(3).forEach { file ->
            if (file.isDirectory && file.name in CACHE_DIR_NAMES) {
                sum += dirSize(file)
            }
        }
        return sum
    }

    /**
     * Clears cache for every account/profile without logging anyone out:
     * pooled WebViews clear their HTTP cache, on-disk cache directories of
     * all profiles (including accounts not currently pooled) are deleted,
     * plus the app cache dirs. Cookies/storage are untouched.
     * Call on main thread for the WebView part; file deletion is fast enough
     * but callers should still prefer a background dispatcher after.
     */
    fun clearAllCache(context: Context) {
        // WebView methods are main-thread only; file deletion can run anywhere.
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            WebViewPool.clearAllCaches()
        } else {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                WebViewPool.clearAllCaches()
            }
        }
        runCatching {
            context.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
            context.externalCacheDir?.listFiles()?.forEach { it.deleteRecursively() }
        }
        deleteCacheDirs(webViewDir(context))
    }

    /** Cache-only clear for one account; session stays signed in. */
    fun clearAccountCache(context: Context, accountId: Long, profileId: String) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            WebViewPool.peek(accountId)?.clearCache(true)
        } else {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                WebViewPool.peek(accountId)?.clearCache(true)
            }
        }
        profileDirs(context, profileId).forEach { deleteCacheDirs(it) }
    }

    private fun deleteCacheDirs(root: File) {
        if (!root.exists()) return
        // Collect first: deleting while walking breaks traversal.
        val targets = mutableListOf<File>()
        root.walkTopDown().maxDepth(4).forEach { file ->
            if (file.isDirectory && file.name in CACHE_DIR_NAMES) targets += file
        }
        targets.forEach { runCatching { it.deleteRecursively() } }
    }

    fun dirSize(file: File?): Long {
        if (file == null || !file.exists()) return 0
        if (file.isFile) return file.length()
        var sum = 0L
        file.walkTopDown().forEach { if (it.isFile) sum += it.length() }
        return sum
    }

    /** Auto-trim: returns true when cache was cleared. */
    fun trimCacheIfNeeded(context: Context, enabled: Boolean, limitMb: Int): Boolean {
        if (!enabled || limitMb <= 0) return false
        val cache = breakdown(context).cacheBytes
        if (cache <= limitMb.toLong() * 1024 * 1024) return false
        clearAllCache(context)
        AppLog.log("storage", "auto cache trim cleared ${formatBytes(cache)}")
        return true
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 0) return "—"
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format(Locale.US, "%.0f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format(Locale.US, "%.0f MB", mb)
        return String.format(Locale.US, "%.2f GB", mb / 1024.0)
    }
}
