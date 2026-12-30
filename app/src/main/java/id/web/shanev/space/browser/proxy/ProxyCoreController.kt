package id.web.shanev.space.browser.proxy

import android.content.Context
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Orchestrates the in-app proxy: download Mihomo core on first use ->
 * fetch free SG/JP nodes (or parse custom import) -> write config ->
 * start core -> health-check -> only then route WebView traffic
 * through 127.0.0.1:10809, so the real IP is not leaked to pages
 * loaded after enabling. No system VpnService involved.
 *
 * ProxyController is global: every WebView in the app (all accounts,
 * the Browser tab, link previews) shares the proxy while it is on.
 * Account session isolation is unaffected. Free public nodes are
 * untrusted third-party servers; the UI warns about that.
 */
object ProxyCoreController {

    enum class State { OFF, STARTING, ON, ERROR }

    private val _state = MutableStateFlow(State.OFF)
    val state: StateFlow<State> = _state

    /** Human-readable progress while starting, e.g. download percent. */
    private val _statusText = MutableStateFlow<String?>(null)
    val statusText: StateFlow<String?> = _statusText

    private val _exitInfo = MutableStateFlow<String?>(null)
    val exitInfo: StateFlow<String?> = _exitInfo

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private val _connectedSince = MutableStateFlow<Long?>(null)
    val connectedSince: StateFlow<Long?> = _connectedSince

    data class ExitDetails(
        val ip: String,
        val countryCode: String?,
        val city: String?,
        val nodeName: String?,
        val nodeType: String?
    )

    private val _exitDetails = MutableStateFlow<ExitDetails?>(null)
    val exitDetails: StateFlow<ExitDetails?> = _exitDetails

    private val _realIp = MutableStateFlow<String?>(null)
    val realIp: StateFlow<String?> = _realIp

    @Volatile
    private var currentNodes: List<ProxyNode> = emptyList()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val callbackExecutor = Executors.newSingleThreadExecutor()

    fun isSupported(): Boolean =
        WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)

    fun enable(
        context: Context,
        location: ProxyLocation,
        customText: String,
        onDone: (Boolean) -> Unit = {}
    ) {
        if (_state.value == State.STARTING) {
            onDone(false)
            return
        }
        if (!isSupported()) {
            _state.value = State.ERROR
            _error.value = "This WebView version does not support proxy override"
            onDone(false)
            return
        }
        _state.value = State.STARTING
        _error.value = null
        val appContext = context.applicationContext
        scope.launch {
            val ok = runCatching {
                if (!CoreDownloader.isDownloaded(appContext)) {
                    _statusText.value = "Downloading Mihomo core…"
                    val progressJob = launch {
                        CoreDownloader.progress.collect { progress ->
                            if (progress != null) {
                                _statusText.value =
                                    "Downloading Mihomo core " +
                                        "${progress.percent}% " +
                                        "(${formatMb(progress.downloadedBytes)}" +
                                        " / ${formatMb(progress.totalBytes)})"
                            }
                        }
                    }
                    try {
                        CoreDownloader.ensureCore(appContext)
                    } finally {
                        progressJob.cancel()
                    }
                }
                _statusText.value = when (location) {
                    ProxyLocation.CUSTOM -> "Reading imported nodes…"
                    else -> "Finding ${location.label} servers…"
                }
                val nodes = if (location == ProxyLocation.CUSTOM) {
                    ProxyFetcher.parseCustom(customText)
                } else {
                    ProxyFetcher.fetchNodes(location)
                }
                check(nodes.isNotEmpty()) {
                    if (location == ProxyLocation.CUSTOM) {
                        "No valid proxy links in the imported text"
                    } else {
                        "No ${location.label} servers found right now; " +
                            "try again or import your own"
                    }
                }
                currentNodes = nodes
                MihomoProcessManager.writeConfig(appContext, nodes)
                _statusText.value =
                    "Starting proxy (${nodes.size} servers)…"
                MihomoProcessManager.stop()
                MihomoProcessManager.start(appContext)
                setProxyOverride()
                true
            }.getOrElse { failure ->
                _error.value = failure.message ?: "Could not start proxy"
                runCatching { clearProxyOverride() }
                MihomoProcessManager.stop()
                false
            }
            _statusText.value = null
            _state.value = if (ok) State.ON else State.ERROR
            if (ok) {
                _connectedSince.value = System.currentTimeMillis()
                refreshExitInfo(appContext)
            }
            withContext(Dispatchers.Main) { onDone(ok) }
        }
    }

    fun disable(onDone: () -> Unit = {}) {
        scope.launch {
            runCatching { clearProxyOverride() }
            MihomoProcessManager.stop()
            _state.value = State.OFF
            _statusText.value = null
            _exitInfo.value = null
            _exitDetails.value = null
            _connectedSince.value = null
            withContext(Dispatchers.Main) { onDone() }
        }
    }

    /** Exit IP/country/city through the proxy + fastest node name. */
    fun refreshExitInfo(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            _exitInfo.value = runCatching {
                val proxy = Proxy(
                    Proxy.Type.HTTP,
                    InetSocketAddress("127.0.0.1", ProxyFetcher.MIXED_PORT)
                )
                val client = OkHttpClient.Builder()
                    .proxy(proxy)
                    .connectTimeout(10, TimeUnit.SECONDS)
                    .readTimeout(10, TimeUnit.SECONDS)
                    .build()
                val text = client.newCall(
                    Request.Builder()
                        .url("https://www.cloudflare.com/cdn-cgi/trace")
                        .build()
                ).execute().use { it.body?.string().orEmpty() }
                val fields = text.lineSequence()
                    .mapNotNull { line ->
                        val parts = line.split("=", limit = 2)
                        if (parts.size == 2) parts[0] to parts[1] else null
                    }
                    .toMap()
                val ip = fields["ip"] ?: return@runCatching null
                val city = runCatching {
                    val body = client.newCall(
                        Request.Builder()
                            .url("https://ipapi.co/$ip/json/")
                            .build()
                    ).execute().use { it.body?.string().orEmpty() }
                    JSONObject(body).optString("city")
                        .takeIf { it.isNotBlank() }
                }.getOrNull()
                val nodeName = fastestNodeName(appContext)
                val nodeType = currentNodes
                    .firstOrNull { it.name == nodeName }?.type
                _exitDetails.value = ExitDetails(
                    ip = ip,
                    countryCode = fields["loc"],
                    city = city,
                    nodeName = nodeName,
                    nodeType = nodeType
                )
                listOfNotNull(ip, fields["loc"]).joinToString(" · ")
            }.getOrNull()
        }
    }

    /** Mihomo controller: which node AUTO-FASTEST currently picked. */
    private fun fastestNodeName(context: Context): String? =
        runCatching {
            val client = OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .build()
            val body = client.newCall(
                Request.Builder()
                    .url(
                        "http://127.0.0.1:${ProxyFetcher.CONTROLLER_PORT}" +
                            "/proxies/AUTO-FASTEST"
                    )
                    .header(
                        "Authorization",
                        "Bearer " +
                            MihomoProcessManager.controllerSecret(context)
                    )
                    .build()
            ).execute().use { it.body?.string().orEmpty() }
            JSONObject(body).optString("now").takeIf { it.isNotBlank() }
        }.getOrNull()

    fun refreshRealIp() {
        scope.launch {
            _realIp.value = runCatching {
                val client = OkHttpClient.Builder()
                    .proxy(Proxy.NO_PROXY)
                    .connectTimeout(10, TimeUnit.SECONDS)
                    .readTimeout(10, TimeUnit.SECONDS)
                    .build()
                val text = client.newCall(
                    Request.Builder()
                        .url("https://www.cloudflare.com/cdn-cgi/trace")
                        .build()
                ).execute().use { it.body?.string().orEmpty() }
                text.lineSequence()
                    .firstOrNull { it.startsWith("ip=") }
                    ?.removePrefix("ip=")
            }.getOrNull() ?: _realIp.value
        }
    }

    private fun formatMb(bytes: Long): String =
        if (bytes <= 0) "?"
        else String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0)

    private suspend fun setProxyOverride() {
        val config = ProxyConfig.Builder()
            .addProxyRule("127.0.0.1:${ProxyFetcher.MIXED_PORT}")
            .addDirect()
            .build()
        suspendCancellableCoroutine { continuation ->
            ProxyController.getInstance().setProxyOverride(
                config, callbackExecutor
            ) {
                if (continuation.isActive) continuation.resume(Unit)
            }
        }
    }

    private suspend fun clearProxyOverride() {
        if (!isSupported()) return
        suspendCancellableCoroutine { continuation ->
            ProxyController.getInstance().clearProxyOverride(callbackExecutor) {
                if (continuation.isActive) continuation.resume(Unit)
            }
        }
    }
}
