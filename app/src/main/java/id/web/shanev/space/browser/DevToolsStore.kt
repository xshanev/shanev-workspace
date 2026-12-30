package id.web.shanev.space.browser

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshots.SnapshotStateList

/** One captured network request. Status/timing fill in when known. */
data class NetworkEntry(
    val id: Long,
    val method: String,
    val url: String,
    val isMainFrame: Boolean,
    val requestHeaders: Map<String, String> = emptyMap(),
    val startedAt: Long = System.currentTimeMillis(),
    @Volatile var statusCode: Int? = null,
    @Volatile var durationMs: Long? = null,
    @Volatile var transferSize: Long? = null,
    @Volatile var initiatorType: String? = null
)

/**
 * Preserved devtools logs, keyed by session ("account:<id>" or "browser").
 * Entries live in native memory, so they survive page navigations, SPA
 * route changes, and switching away and back — the equivalent of
 * "Preserve log" in desktop DevTools. Capped to keep memory bounded.
 */
data class WebDiagnostic(
    val lastLifecycle: String = "-",
    val lastMainFrameError: String = "-",
    val progress: Int = 0,
    val currentUrl: String = "-"
)

object DevToolsStore {

    private val diagnostics =
        mutableMapOf<String, androidx.compose.runtime.MutableState<WebDiagnostic>>()

    fun diagnosticState(
        key: String
    ): androidx.compose.runtime.MutableState<WebDiagnostic> =
        synchronized(this) {
            diagnostics.getOrPut(key) {
                androidx.compose.runtime.mutableStateOf(WebDiagnostic())
            }
        }

    fun updateDiagnostic(key: String, update: (WebDiagnostic) -> WebDiagnostic) {
        val state = diagnosticState(key)
        state.value = update(state.value)
    }


    private const val MAX_ENTRIES = 500
    private var nextId = 1L

    private val consoleByKey = mutableMapOf<String, SnapshotStateList<ConsoleEntry>>()
    private val networkByKey = mutableMapOf<String, SnapshotStateList<NetworkEntry>>()

    private val pending = mutableListOf<Pair<String, NetworkEntry>>()
    private val mainHandler =
        android.os.Handler(android.os.Looper.getMainLooper())
    private var flushScheduled = false

    private fun scheduleFlush() {
        synchronized(pending) {
            if (flushScheduled) return
            flushScheduled = true
        }
        mainHandler.postDelayed({
            val batch = synchronized(pending) {
                flushScheduled = false
                pending.toList().also { pending.clear() }
            }
            for ((key, entry) in batch) {
                val list = network(key)
                synchronized(list) {
                    if (list.size >= MAX_ENTRIES) list.removeAt(0)
                    list.add(entry)
                }
            }
        }, 500)
    }

    @Synchronized
    fun console(key: String): SnapshotStateList<ConsoleEntry> =
        consoleByKey.getOrPut(key) { mutableStateListOf() }

    @Synchronized
    fun network(key: String): SnapshotStateList<NetworkEntry> =
        networkByKey.getOrPut(key) { mutableStateListOf() }

    fun addConsole(key: String, entry: ConsoleEntry) {
        val list = console(key)
        synchronized(list) {
            if (list.size >= MAX_ENTRIES) list.removeAt(0)
            list.add(entry)
        }
    }

    fun addRequest(
        key: String,
        method: String,
        url: String,
        isMainFrame: Boolean,
        requestHeaders: Map<String, String> = emptyMap()
    ): NetworkEntry? {
        // Never record inline/generated resources; they are not network
        // traffic and recording them only adds work on the network thread
        // that shouldInterceptRequest runs on.
        if (url.startsWith("data:") || url.startsWith("blob:") ||
            url.startsWith("about:")
        ) {
            return null
        }
        val entry = synchronized(this) {
            NetworkEntry(
                id = nextId++,
                method = method,
                url = url,
                isMainFrame = isMainFrame,
                requestHeaders = requestHeaders
            )
        }
        // Queue instead of writing the Compose snapshot list on the
        // network thread per request; flush in batches on the main
        // thread so streaming pages are not churned by recomposition.
        synchronized(pending) { pending.add(key to entry) }
        scheduleFlush()
        return entry
    }

    /** Fill status/timing from Resource Timing or HTTP error callbacks. */
    fun completeRequest(
        key: String,
        url: String,
        statusCode: Int?,
        durationMs: Long?,
        transferSize: Long?,
        initiatorType: String?
    ) {
        val list = network(key)
        synchronized(list) {
            val entry = list.lastOrNull {
                it.url == url && it.durationMs == null
            } ?: synchronized(pending) {
                pending.lastOrNull {
                    it.first == key && it.second.url == url
                }?.second
            } ?: list.lastOrNull { it.url == url } ?: return
            if (statusCode != null && statusCode > 0) entry.statusCode = statusCode
            if (durationMs != null) entry.durationMs = durationMs
            if (transferSize != null && transferSize > 0) {
                entry.transferSize = transferSize
            }
            if (!initiatorType.isNullOrBlank()) entry.initiatorType = initiatorType
            // No snapshot-list write here: completeRequest runs on bridge/
            // network threads, and mutating Compose snapshot state per
            // resource during streaming (AI chat) causes recomposition
            // churn that can stall the page. The devtools panel re-reads
            // entries when opened/refreshed; fields are @Volatile.
        }
    }

    fun clearConsole(key: String) {
        val list = console(key)
        synchronized(list) { list.clear() }
    }

    fun clearNetwork(key: String) {
        val list = network(key)
        synchronized(list) { list.clear() }
    }

    /**
     * Resource Timing observer injected after page load. Reports each
     * finished resource (status, duration, size) back through the
     * ShanevDevTools bridge so the native network log can complete entries
     * that shouldInterceptRequest only saw starting.
     */
    val RESOURCE_TIMING_SCRIPT: String = """
        (function() {
          if (window.__shanevNetObserver) return;
          window.__shanevNetObserver = true;
          // Batch reports: during streaming pages this observer can fire
          // constantly, and one bridge call per resource floods the
          // native side. Flush at most once per second, cap the queue.
          var queue = [];
          var timer = null;
          function flush() {
            timer = null;
            var batch = queue.splice(0, queue.length);
            batch.forEach(function(entry) {
              try {
                ShanevDevTools.postResource(
                  String(entry.name || ''),
                  Number(entry.responseStatus || 0),
                  Math.round(entry.duration || 0),
                  Number(entry.transferSize || 0),
                  String(entry.initiatorType || '')
                );
              } catch (e) {}
            });
          }
          function report(entry) {
            if (queue.length < 200) queue.push(entry);
            if (!timer) timer = setTimeout(flush, 1000);
          }
          try {
            var observer = new PerformanceObserver(function(list) {
              list.getEntries().forEach(report);
            });
            observer.observe({ type: 'resource', buffered: true });
          } catch (e) {}
        })();
    """.trimIndent()
}

/**
 * Bridge exposed as `ShanevDevTools` for Resource Timing reports only.
 * Accepts timing numbers for URLs the page itself loaded; exposes nothing.
 */
class DevToolsBridge(private val storeKey: String) {

    @android.webkit.JavascriptInterface
    fun postResource(
        url: String?,
        statusCode: Int,
        durationMs: Int,
        transferSize: Double,
        initiatorType: String?
    ) {
        val cleanUrl = url?.take(2048) ?: return
        DevToolsStore.completeRequest(
            key = storeKey,
            url = cleanUrl,
            statusCode = statusCode,
            durationMs = durationMs.toLong(),
            transferSize = transferSize.toLong(),
            initiatorType = initiatorType
        )
    }

    companion object {
        const val BRIDGE_NAME = "ShanevDevTools"
    }
}
