package id.web.shanev.space.browser

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import id.web.shanev.space.util.AppLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max

/**
 * Download state machine + visible progress store.
 *
 * User symptom that created this: tapping Download showed nothing at
 * all -- no size, no location, no error, no stall signal. Every
 * download path (blob streaming, DownloadManager, OkHttp replay)
 * now reports into this store from the moment the click is detected
 * (<300 ms feedback, before any approval dialog), and the UI banner
 * + Android notification render the same state. DONE is only ever
 * set after the file is actually saved to storage.
 */
enum class DownloadStatus {
    WAITING, DOWNLOADING, SAVING, STALLED, DONE, ERROR, CANCELLED;

    val active: Boolean
        get() = this == WAITING || this == DOWNLOADING ||
            this == SAVING || this == STALLED
}

data class DownloadEntry(
    val id: Long,
    val name: String,
    val status: DownloadStatus = DownloadStatus.WAITING,
    val downloadedBytes: Long = 0,
    val totalBytes: Long = -1,
    val speedBps: Long = 0,
    val stage: String = "detected",
    val error: String? = null,
    val location: String = "Downloads",
    val uri: String? = null,
    val mimeType: String = "application/octet-stream",
    val source: String = "",
    val startedAt: Long = System.currentTimeMillis(),
    val lastProgressAt: Long = System.currentTimeMillis(),
    val finishedAt: Long? = null,
    // Chunk-arrival evidence, recorded separately from byte
    // progress so the stall detector can tell "no chunk ever
    // arrived / chunks stopped" apart from "chunks are flowing
    // but the progress figure is stale" (a store/UI bug, not a
    // dead transfer).
    val chunkCount: Long = 0,
    val lastChunkAt: Long = 0,
    // Bytes copied cache -> Downloads during the saving phase
    // (blob downloads capture to app-private cache first).
    val savedBytes: Long = 0,
    // REMOVE-AFTER-PROOF: redundant-capture diagnostics. Which
    // labelled strategy (A-E) produced the complete file, and the
    // relative-timestamp event trail proving it. Removed once the
    // winning strategy is proven on device.
    val strategyWinner: String? = null,
    val diagLog: List<String> = emptyList()
) {
    val percent: Int?
        get() = if (totalBytes > 0) {
            val basis = if (status == DownloadStatus.SAVING &&
                savedBytes > 0
            ) savedBytes else downloadedBytes
            ((basis * 100) / totalBytes).toInt().coerceIn(0, 100)
        } else null
}

/** Pure transitions, unit-testable without Android. */
object DownloadStateLogic {
    const val STALL_MS = 15_000L

    enum class StallKind {
        NONE, NO_CHUNKS, CHUNKS_STOPPED, SAVING_STALLED,
        FLOWING_UI_STALE
    }

    fun isStalled(entry: DownloadEntry, now: Long): Boolean =
        // Only a transfer that started moving bytes can stall.
        // WAITING (approval/dialog) must never become "Stalled at
        // waiting": approval has its own watchdog/timeout path.
        // A recent chunk arrival also proves life even if the
        // progress figure has not moved: that is FLOWING_UI_STALE,
        // a store/UI problem, and must not label a live transfer
        // as stalled.
        (entry.status == DownloadStatus.DOWNLOADING ||
            entry.status == DownloadStatus.SAVING) &&
            now - entry.lastProgressAt >= STALL_MS &&
            now - entry.lastChunkAt >= STALL_MS

    /** Why an entry looks stuck; NONE when it is healthy/finished. */
    fun stallKind(entry: DownloadEntry, now: Long): StallKind {
        if (entry.status != DownloadStatus.DOWNLOADING &&
            entry.status != DownloadStatus.SAVING
        ) return StallKind.NONE
        val progressStale = now - entry.lastProgressAt >= STALL_MS
        if (!progressStale) return StallKind.NONE
        if (now - entry.lastChunkAt < STALL_MS) {
            return StallKind.FLOWING_UI_STALE
        }
        return when {
            entry.status == DownloadStatus.SAVING ->
                StallKind.SAVING_STALLED
            entry.chunkCount == 0L && entry.downloadedBytes == 0L ->
                StallKind.NO_CHUNKS
            else -> StallKind.CHUNKS_STOPPED
        }
    }

    /** Speed EMA from a progress sample; 0 when no time elapsed. */
    fun speed(prev: DownloadEntry, downloaded: Long, now: Long): Long {
        val dt = now - prev.lastProgressAt
        if (dt <= 0 || downloaded <= prev.downloadedBytes) {
            return if (downloaded > prev.downloadedBytes) prev.speedBps else 0
        }
        val instant = (downloaded - prev.downloadedBytes) * 1000 / dt
        return if (prev.speedBps == 0L) instant
        else (prev.speedBps * 2 + instant) / 3
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 0) return "?"
        if (bytes < 1024) return "$bytes B"
        val units = listOf("KB", "MB", "GB")
        var value = bytes / 1024.0
        var unit = units[0]
        for (u in units) {
            unit = u
            if (value < 1024) break
            value /= 1024
        }
        return if (value >= 100) "${value.toInt()} $unit"
        else String.format(java.util.Locale.US, "%.1f %s", value, unit)
    }

    fun statusLabel(entry: DownloadEntry): String = when (entry.status) {
        DownloadStatus.WAITING -> "Waiting"
        DownloadStatus.DOWNLOADING -> "Downloading"
        DownloadStatus.SAVING -> "Saving"
        DownloadStatus.STALLED -> "Stalled — no progress for 15s"
        DownloadStatus.DONE -> "Saved"
        DownloadStatus.ERROR -> "Failed"
        DownloadStatus.CANCELLED -> "Cancelled"
    }
}

object DownloadStore {
    private val ids = AtomicLong(System.currentTimeMillis() % 1_000_000)
    private val _entries = MutableStateFlow<List<DownloadEntry>>(emptyList())
    val entries: StateFlow<List<DownloadEntry>> = _entries

    private val cancelActions = ConcurrentHashMap<Long, () -> Unit>()
    private val retryActions = ConcurrentHashMap<Long, () -> Unit>()
    private val lastNotifyAt = ConcurrentHashMap<Long, Long>()
    private val lastNotifySignature = ConcurrentHashMap<Long, String>()
    private val lastStaleDiagAt = ConcurrentHashMap<Long, Long>()
    private var appContext: Context? = null
    private val main = Handler(Looper.getMainLooper())
    private var stallLoopRunning = false

    fun init(context: Context) {
        if (appContext != null) return
        appContext = context.applicationContext
        loadHistory()
        startStallLoop()
    }

    // ---- lifecycle -------------------------------------------------

    /** Immediate WAITING entry at click detection time. */
    fun detected(name: String, source: String, totalBytes: Long = -1): Long {
        val clean = name.ifBlank { "file" }
        // Reuse a just-detected entry for the same name so click +
        // listener + bridge do not stack duplicates.
        val now = System.currentTimeMillis()
        _entries.value.firstOrNull {
            it.status == DownloadStatus.WAITING &&
                (it.stage == "detected" || it.stage == "waiting") &&
                now - it.lastProgressAt < 5_000 &&
                (it.name == clean || it.name == "file" || clean == "file")
        }?.let { existing ->
            update(existing.id) {
                it.copy(
                    name = if (clean != "file") clean else it.name,
                    totalBytes = if (totalBytes > 0) totalBytes
                        else it.totalBytes,
                    location = if (clean != "file") "Downloads/$clean"
                        else it.location
                )
            }
            return existing.id
        }
        val entry = DownloadEntry(
            id = ids.incrementAndGet(), name = clean, source = source,
            totalBytes = totalBytes,
            location = if (clean != "file") "Downloads/$clean"
                else "Downloads"
        )
        _entries.value = (listOf(entry) + _entries.value).take(40)
        notify(entry, force = true)
        return entry.id
    }

    fun begin(
        name: String, source: String, location: String = "Downloads",
        totalBytes: Long = -1
    ): Long {
        val id = detected(name, source, totalBytes)
        update(id) {
            it.copy(
                status = DownloadStatus.WAITING, stage = "waiting",
                location = if (location == "Downloads" && name != "file")
                    "Downloads/$name" else location,
                totalBytes = if (totalBytes > 0) totalBytes
                    else it.totalBytes,
                lastProgressAt = System.currentTimeMillis()
            )
        }
        return id
    }

    fun rename(id: Long, name: String, mimeType: String? = null) {
        if (name.isBlank()) return
        update(id) {
            it.copy(name = name, mimeType = mimeType ?: it.mimeType)
        }
    }

    fun stage(id: Long, stage: String, location: String? = null) {
        update(id) {
            it.copy(
                stage = stage,
                status = when (stage) {
                    "waiting" -> DownloadStatus.WAITING
                    "saving", "storage" -> DownloadStatus.SAVING
                    "capture" -> DownloadStatus.DOWNLOADING
                    else -> if (it.status == DownloadStatus.WAITING ||
                        it.status == DownloadStatus.STALLED
                    ) DownloadStatus.DOWNLOADING else it.status
                },
                location = location ?: it.location,
                lastProgressAt = System.currentTimeMillis()
            )
        }
    }

    fun progress(
        id: Long, downloaded: Long, total: Long, stage: String = "data"
    ) {
        val now = System.currentTimeMillis()
        update(id) { prev ->
            if (!prev.status.active) prev else prev.copy(
                status = DownloadStatus.DOWNLOADING,
                stage = stage,
                downloadedBytes = max(prev.downloadedBytes, downloaded),
                totalBytes = if (total > 0) total else prev.totalBytes,
                speedBps = DownloadStateLogic.speed(prev, downloaded, now),
                lastProgressAt = if (downloaded > prev.downloadedBytes) {
                    now
                } else prev.lastProgressAt
            )
        }
    }

    /**
     * A chunk physically arrived from the page. Recorded apart
     * from [progress] so stall diagnosis can distinguish a dead
     * chunk stream from a stale progress figure.
     */
    fun chunkSeen(id: Long) {
        val now = System.currentTimeMillis()
        update(id) { prev ->
            if (!prev.status.active) prev else prev.copy(
                chunkCount = prev.chunkCount + 1,
                lastChunkAt = now
            )
        }
    }

    /**
     * REMOVE-AFTER-PROOF: append one diagnostic event with a
     * relative timestamp (+ms since detection) to the entry and
     * latest.log. No URL/query/credentials ever pass through here.
     */
    fun diag(id: Long, event: String) {
        val entry = entry(id) ?: return
        val rel = System.currentTimeMillis() - entry.startedAt
        val line = "+${rel}ms $event"
        AppLog.log("download", "diag id=$id $line")
        update(id) { it.copy(diagLog = (it.diagLog + line).takeLast(80)) }
    }

    fun strategyWinner(id: Long, strategy: String) {
        update(id) { it.copy(strategyWinner = strategy) }
    }

    /** Cache -> Downloads copy progress (blob saving phase). */
    fun savingProgress(id: Long, copied: Long, total: Long) {
        val now = System.currentTimeMillis()
        update(id) { prev ->
            if (!prev.status.active) prev else prev.copy(
                status = DownloadStatus.SAVING,
                stage = "saving",
                // Capture already completed: downloaded == total.
                downloadedBytes = if (total > 0) total
                    else prev.downloadedBytes,
                totalBytes = if (total > 0) total else prev.totalBytes,
                savedBytes = max(prev.savedBytes, copied),
                speedBps = 0,
                lastProgressAt = now
            )
        }
    }

    fun done(
        id: Long, location: String, uri: Uri?, mimeType: String,
        sizeBytes: Long
    ) {
        update(id) {
            it.copy(
                status = DownloadStatus.DONE, stage = "saved",
                location = location, uri = uri?.toString(),
                mimeType = mimeType,
                downloadedBytes = if (sizeBytes > 0) {
                    sizeBytes
                } else it.downloadedBytes,
                totalBytes = if (sizeBytes > 0) sizeBytes else it.totalBytes,
                speedBps = 0, error = null,
                finishedAt = System.currentTimeMillis()
            )
        }
        cancelActions.remove(id)
        persistHistory()
        entry(id)?.let { notify(it, force = true) }
    }

    fun error(id: Long, stage: String, message: String) {
        update(id) {
            if (it.status == DownloadStatus.DONE ||
                it.status == DownloadStatus.CANCELLED
            ) it else it.copy(
                status = DownloadStatus.ERROR, stage = stage,
                error = message, speedBps = 0,
                finishedAt = System.currentTimeMillis()
            )
        }
        AppLog.log("download", "failed:$stage id=$id $message")
        persistHistory()
        entry(id)?.let { notify(it, force = true) }
    }

    fun cancelled(id: Long) {
        update(id) {
            if (!it.status.active) it else it.copy(
                status = DownloadStatus.CANCELLED, stage = "cancelled",
                speedBps = 0, finishedAt = System.currentTimeMillis()
            )
        }
        cancelActions.remove(id)
        persistHistory()
        entry(id)?.let { notify(it, force = true) }
    }

    fun dismiss(id: Long) {
        _entries.value = _entries.value.filterNot {
            it.id == id && !it.status.active
        }
        appContext?.let { ctx ->
            cancelNotification(ctx, id)
        }
    }

    fun entry(id: Long): DownloadEntry? =
        _entries.value.firstOrNull { it.id == id }

    // ---- cancel / retry --------------------------------------------

    fun registerCancel(id: Long, action: () -> Unit) {
        cancelActions[id] = action
    }

    fun registerRetry(id: Long, action: () -> Unit) {
        retryActions[id] = action
    }

    fun canRetry(id: Long): Boolean = retryActions.containsKey(id)

    fun cancel(id: Long) {
        val action = cancelActions.remove(id)
        cancelled(id)
        runCatching { action?.invoke() }
    }

    fun retry(id: Long) {
        val action = retryActions[id] ?: return
        update(id) {
            it.copy(
                status = DownloadStatus.WAITING, stage = "waiting",
                downloadedBytes = 0, speedBps = 0, error = null,
                chunkCount = 0, lastChunkAt = 0, savedBytes = 0,
                finishedAt = null,
                lastProgressAt = System.currentTimeMillis()
            )
        }
        runCatching { action.invoke() }
            .onFailure { error(id, "retry", it.message ?: "retry failed") }
    }

    // ---- stall detection --------------------------------------------

    private fun startStallLoop() {
        if (stallLoopRunning) return
        stallLoopRunning = true
        main.postDelayed(object : Runnable {
            override fun run() {
                val now = System.currentTimeMillis()
                // Click detected but no download ever adopted it: the
                // site handled saving itself. Remove quietly instead
                // of showing a phantom stalled download.
                val expired = _entries.value.filter {
                    it.status == DownloadStatus.WAITING &&
                        it.stage == "detected" &&
                        now - it.startedAt > 6_000
                }
                if (expired.isNotEmpty()) {
                    _entries.value = _entries.value - expired.toSet()
                    appContext?.let { ctx ->
                        expired.forEach { cancelNotification(ctx, it.id) }
                    }
                }
                // Chunks flowing but progress figure stale: log
                // the distinction (throttled) instead of stalling
                // a live transfer; the chunk log lines in
                // FileDownloads prove which side is broken.
                _entries.value.filter {
                    DownloadStateLogic.stallKind(it, now) ==
                        DownloadStateLogic.StallKind.FLOWING_UI_STALE
                }.forEach { flowing ->
                    if (now - (lastStaleDiagAt[flowing.id] ?: 0) >=
                        DownloadStateLogic.STALL_MS
                    ) {
                        lastStaleDiagAt[flowing.id] = now
                        AppLog.log(
                            "download",
                            "flowing-ui-stale id=${flowing.id} " +
                                "stage=${flowing.stage} " +
                                "bytes=${flowing.downloadedBytes}/" +
                                "${flowing.totalBytes} " +
                                "chunks=${flowing.chunkCount} " +
                                "msSinceChunk=" +
                                "${now - flowing.lastChunkAt} " +
                                "msSinceProgress=" +
                                "${now - flowing.lastProgressAt}"
                        )
                    }
                }
                _entries.value.filter {
                    DownloadStateLogic.isStalled(it, now)
                }.forEach { stalled ->
                    update(stalled.id) {
                        it.copy(status = DownloadStatus.STALLED, speedBps = 0)
                    }
                    AppLog.log(
                        "download",
                        "stalled id=${stalled.id} " +
                            "kind=" +
                            "${DownloadStateLogic.stallKind(stalled, now)} " +
                            "stage=${stalled.stage} " +
                            "bytes=${stalled.downloadedBytes}/" +
                            "${stalled.totalBytes} " +
                            "saved=${stalled.savedBytes} " +
                            "chunks=${stalled.chunkCount} " +
                            "msSinceChunk=" +
                            "${if (stalled.lastChunkAt > 0) now - stalled.lastChunkAt else -1} " +
                            "msSinceProgress=" +
                            "${now - stalled.lastProgressAt}"
                    )
                    entry(stalled.id)?.let { notify(it, force = true) }
                }
                main.postDelayed(this, 2_000)
            }
        }, 2_000)
    }

    // ---- internals ---------------------------------------------------

    private fun update(id: Long, transform: (DownloadEntry) -> DownloadEntry) {
        var changed: DownloadEntry? = null
        _entries.value = _entries.value.map {
            if (it.id == id) transform(it).also { e -> changed = e } else it
        }
        changed?.let { notify(it) }
    }

    private fun notificationId(id: Long): Int = 15
    private fun notificationTag(id: Long): String = "shanev:download:$id"

    /** Remove a download notification from the shade. */
    fun cancelNotification(context: Context, id: Long) {
        runCatching {
            context.getSystemService(NotificationManager::class.java)
                .cancel(notificationTag(id), notificationId(id))
        }
        // Legacy untagged id from before tags were introduced.
        runCatching {
            context.getSystemService(NotificationManager::class.java)
                .cancel(70_000 + (id % 10_000).toInt())
        }
        lastNotifySignature.remove(id)
        lastNotifyAt.remove(id)
    }

    private fun notify(entry: DownloadEntry, force: Boolean = false) {
        val context = appContext ?: return
        val now = System.currentTimeMillis()
        // One notification per download, updated in place under a
        // stable (tag,id): identical content never re-posts, and
        // progress posts at most every 1.5 s. Only real status
        // transitions force through. (Spam symptom: a fresh shade
        // entry / re-alert on every progress tick.)
        val signature = listOf(
            entry.status.name, entry.stage,
            (entry.percent ?: -1).toString(),
            (entry.downloadedBytes / (1024 * 1024)).toString(),
            entry.location, entry.error ?: ""
        ).joinToString("|")
        if (!DownloadLogic.shouldPostDownloadNotification(
                lastNotifySignature[entry.id], signature,
                lastNotifyAt[entry.id] ?: 0, now, force
            )
        ) return
        lastNotifySignature[entry.id] = signature
        lastNotifyAt[entry.id] = now
        runCatching {
            val manager =
                context.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        "shanev_downloads", "Downloads",
                        NotificationManager.IMPORTANCE_DEFAULT
                    )
                )
            }
            val sizeText = buildString {
                append(DownloadStateLogic.formatBytes(entry.downloadedBytes))
                if (entry.totalBytes > 0) {
                    append(" / ")
                    append(DownloadStateLogic.formatBytes(entry.totalBytes))
                    entry.percent?.let { append(" ($it%)") }
                }
                if (entry.speedBps > 0 && entry.status.active) {
                    append(" · ")
                    append(DownloadStateLogic.formatBytes(entry.speedBps))
                    append("/s")
                }
            }
            val builder = NotificationCompat.Builder(context, "shanev_downloads")
                .setSmallIcon(
                    if (entry.status == DownloadStatus.DONE) {
                        android.R.drawable.stat_sys_download_done
                    } else android.R.drawable.stat_sys_download
                )
                .setContentTitle(
                    when (entry.status) {
                        DownloadStatus.DONE -> "Download complete"
                        DownloadStatus.ERROR -> "Download failed"
                        DownloadStatus.STALLED -> "Download stalled"
                        DownloadStatus.CANCELLED -> "Download cancelled"
                        else -> "Downloading ${entry.name}"
                    }
                )
                .setContentText(
                    when (entry.status) {
                        DownloadStatus.DONE -> "${entry.name} · ${entry.location}"
                        DownloadStatus.ERROR ->
                            "${entry.name} · ${entry.error ?: entry.stage}"
                        else -> "${entry.name} · $sizeText · ${entry.location}"
                    }
                )
                .setOnlyAlertOnce(true)
                .setSilent(entry.status.active)
                .setOngoing(entry.status.active)
                .setAutoCancel(!entry.status.active)
                .apply {
                    // Finished entries replace the progress one
                    // under the same tag, then expire instead of
                    // piling up in the shade forever.
                    if (!entry.status.active) {
                        setTimeoutAfter(120_000)
                    }
                }
            if (entry.status.active) {
                val pct = entry.percent
                if (pct != null) builder.setProgress(100, pct, false)
                else builder.setProgress(0, 0, true)
                val cancelIntent = Intent(
                    context, DownloadActionReceiver::class.java
                ).apply {
                    action = DownloadActionReceiver.ACTION_CANCEL
                    putExtra(DownloadActionReceiver.EXTRA_ID, entry.id)
                }
                builder.addAction(
                    android.R.drawable.ic_menu_close_clear_cancel, "Cancel",
                    PendingIntent.getBroadcast(
                        context, (entry.id % 100_000).toInt() * 2, cancelIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or
                            PendingIntent.FLAG_IMMUTABLE
                    )
                )
            }
            if (entry.status == DownloadStatus.DONE && entry.uri != null) {
                val open = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(Uri.parse(entry.uri), entry.mimeType)
                    addFlags(
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_ACTIVITY_NEW_TASK
                    )
                }
                builder.setContentIntent(
                    PendingIntent.getActivity(
                        context, (entry.id % 100_000).toInt(), open,
                        PendingIntent.FLAG_UPDATE_CURRENT or
                            PendingIntent.FLAG_IMMUTABLE
                    )
                )
                val openViaReceiver = Intent(
                    context, DownloadActionReceiver::class.java
                ).apply {
                    action = DownloadActionReceiver.ACTION_OPEN
                    putExtra(DownloadActionReceiver.EXTRA_ID, entry.id)
                    putExtra(
                        DownloadActionReceiver.EXTRA_URI, entry.uri
                    )
                    putExtra(
                        DownloadActionReceiver.EXTRA_MIME, entry.mimeType
                    )
                }
                builder.addAction(
                    android.R.drawable.ic_menu_view, "Open",
                    PendingIntent.getBroadcast(
                        context, (entry.id % 100_000).toInt() * 2 + 1,
                        openViaReceiver,
                        PendingIntent.FLAG_UPDATE_CURRENT or
                            PendingIntent.FLAG_IMMUTABLE
                    )
                )
            }
            manager.notify(
                notificationTag(entry.id),
                notificationId(entry.id), builder.build()
            )
        }
    }

    // ---- history persistence ------------------------------------------

    private fun prefs() = appContext?.getSharedPreferences(
        "download_history", Context.MODE_PRIVATE
    )

    private fun persistHistory() {
        val finished = _entries.value.filter { !it.status.active }.take(30)
        val array = JSONArray()
        finished.forEach { e ->
            array.put(JSONObject().apply {
                put("id", e.id); put("name", e.name)
                put("status", e.status.name)
                put("size", e.downloadedBytes)
                put("location", e.location)
                put("uri", e.uri ?: JSONObject.NULL)
                put("mime", e.mimeType); put("source", e.source)
                put("error", e.error ?: JSONObject.NULL)
                put("stage", e.stage)
                put("strategy", e.strategyWinner ?: JSONObject.NULL)
                put("diag", JSONArray(e.diagLog))
                put("finishedAt", e.finishedAt ?: e.startedAt)
            })
        }
        prefs()?.edit()?.putString("entries", array.toString())?.apply()
    }

    private fun loadHistory() {
        runCatching {
            val raw = prefs()?.getString("entries", null) ?: return
            val array = JSONArray(raw)
            val loaded = mutableListOf<DownloadEntry>()
            for (i in 0 until array.length()) {
                val o = array.getJSONObject(i)
                loaded += DownloadEntry(
                    id = o.optLong("id"),
                    name = o.optString("name", "file"),
                    status = runCatching {
                        DownloadStatus.valueOf(o.optString("status"))
                    }.getOrDefault(DownloadStatus.DONE),
                    downloadedBytes = o.optLong("size"),
                    totalBytes = o.optLong("size"),
                    stage = o.optString("stage", "saved"),
                    error = o.optString("error").ifBlank { null },
                    location = o.optString("location", "Downloads"),
                    uri = o.optString("uri").ifBlank { null },
                    mimeType = o.optString(
                        "mime", "application/octet-stream"
                    ),
                    source = o.optString("source"),
                    startedAt = o.optLong("finishedAt"),
                    lastProgressAt = o.optLong("finishedAt"),
                    finishedAt = o.optLong("finishedAt"),
                    strategyWinner = o.optString("strategy")
                        .ifBlank { null },
                    diagLog = o.optJSONArray("diag")?.let { arr ->
                        List(arr.length()) { arr.optString(it) }
                    } ?: emptyList()
                )
            }
            if (loaded.isNotEmpty()) _entries.value = loaded
        }
    }

    /** Open the saved file; returns false when no app can handle it. */
    fun openFile(context: Context, entry: DownloadEntry): Boolean {
        val uri = entry.uri ?: return false
        return runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(Uri.parse(uri), entry.mimeType)
                    addFlags(
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_ACTIVITY_NEW_TASK
                    )
                }
            )
            true
        }.getOrDefault(false)
    }

    /** Open the Downloads folder (best effort across OEM file apps). */
    fun openFolder(context: Context): Boolean {
        val attempts = listOf(
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(
                    Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADownload"),
                    "vnd.android.document/directory"
                )
            },
            Intent("android.intent.action.VIEW_DOWNLOADS"),
            Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        )
        for (intent in attempts) {
            val ok = runCatching {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }
}
