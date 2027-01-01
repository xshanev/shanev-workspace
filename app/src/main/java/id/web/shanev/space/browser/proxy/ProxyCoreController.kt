package id.web.shanev.space.browser.proxy

import android.content.Context
import android.net.TrafficStats
import android.os.Process
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Orchestrates the in-app proxy: fetch free SG/JP nodes (or parse
 * custom import) -> write config ->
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

    /** Human-readable progress while starting. */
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
        val nodeType: String?,
        val region: String? = null,
        val isp: String? = null,
        val org: String? = null,
        val asn: String? = null,
        val timezone: String? = null,
        val hosting: Boolean? = null,
        val proxyDetected: Boolean? = null
    )

    data class RealIpDetails(
        val ip: String,
        val countryCode: String?
    )

    private val _exitDetails = MutableStateFlow<ExitDetails?>(null)
    val exitDetails: StateFlow<ExitDetails?> = _exitDetails

    private val _realIp = MutableStateFlow<String?>(null)
    val realIp: StateFlow<String?> = _realIp

    private val _realIpDetails = MutableStateFlow<RealIpDetails?>(null)
    val realIpDetails: StateFlow<RealIpDetails?> = _realIpDetails

    /** One-shot honest notice for the UI (e.g. country mismatch). */
    /** True while exit IP still being verified after ON. */
    private val _verifyingExit = MutableStateFlow(false)
    val verifyingExit: StateFlow<Boolean> = _verifyingExit

    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice

    fun consumeNotice() {
        _notice.value = null
    }

    /** Mihomo external-controller API reachable (stats/debug). */
    private val _controllerReachable = MutableStateFlow<Boolean?>(null)
    val controllerReachable: StateFlow<Boolean?> = _controllerReachable

    /**
     * Live VPN traffic, collected in the controller from the
     * moment the proxy turns ON (not from when the status screen
     * opens, which used to reset totals and show an empty graph).
     * Two real sources are diffed every second:
     * - Mihomo controller /connections downloadTotal/uploadTotal
     *   (bytes the core itself moved; the authoritative VPN count)
     * - TrafficStats app-UID counters (all app traffic; returns
     *   UNSUPPORTED (-1) on some OEM builds, which previously
     *   pinned the screen at 0 with no explanation)
     * The source that has moved more bytes wins and is labelled;
     * nothing is estimated.
     */
    data class VpnStats(
        val downRate: Long = 0,
        val upRate: Long = 0,
        val totalDown: Long = 0,
        val totalUp: Long = 0,
        val source: String = "—",
        val samples: List<Pair<Long, Long>> = emptyList()
    )

    private val _stats = MutableStateFlow(VpnStats())
    val stats: StateFlow<VpnStats> = _stats

    @Volatile
    private var statsJob: Job? = null

    private fun startStats(context: Context) {
        statsJob?.cancel()
        _stats.value = VpnStats()
        statsJob = scope.launch {
            val uid = Process.myUid()
            var mihomoBase: Pair<Long, Long>? = null
            var mihomoPrev: Pair<Long, Long>? = null
            var uidBase: Pair<Long, Long>? = null
            var uidPrev: Pair<Long, Long>? = null
            var prevAt = System.currentTimeMillis()
            var tick = 0
            val samples = ArrayDeque<Pair<Long, Long>>()
            while (isActive && _state.value == State.ON) {
                delay(1000)
                tick++
                val nowMs = System.currentTimeMillis()
                val elapsed = ((nowMs - prevAt) / 1000.0)
                    .coerceAtLeast(0.001)
                prevAt = nowMs
                // Source 1: Mihomo core totals.
                val mihomo = runCatching {
                    val body = controllerClient().newCall(
                        controllerRequest(context, "/connections")
                            .build()
                    ).execute().use { response ->
                        if (!response.isSuccessful) null
                        else response.body?.string()
                    } ?: return@runCatching null
                    val json = JSONObject(body)
                    json.optLong("downloadTotal", -1) to
                        json.optLong("uploadTotal", -1)
                }.getOrNull()?.takeIf { it.first >= 0 && it.second >= 0 }
                // Source 2: app UID counters.
                val rx = TrafficStats.getUidRxBytes(uid)
                val tx = TrafficStats.getUidTxBytes(uid)
                val uidNow = if (rx >= 0 && tx >= 0) rx to tx else null
                fun totals(
                    base: Pair<Long, Long>?,
                    now: Pair<Long, Long>?
                ): Pair<Long, Long> =
                    if (base == null || now == null) 0L to 0L
                    else (now.first - base.first).coerceAtLeast(0) to
                        (now.second - base.second).coerceAtLeast(0)
                fun rate(
                    prev: Pair<Long, Long>?,
                    now: Pair<Long, Long>?
                ): Pair<Long, Long> =
                    if (prev == null || now == null) 0L to 0L
                    else ((now.first - prev.first)
                        .coerceAtLeast(0) / elapsed).toLong() to
                        ((now.second - prev.second)
                            .coerceAtLeast(0) / elapsed).toLong()
                if (mihomo != null) {
                    if (mihomoBase == null ||
                        mihomo.first < (mihomoPrev?.first ?: 0)
                    ) {
                        mihomoBase = mihomo
                    }
                }
                if (uidNow != null) {
                    if (uidBase == null ||
                        uidNow.first < (uidPrev?.first ?: 0)
                    ) {
                        uidBase = uidNow
                    }
                }
                val mihomoTotals = totals(mihomoBase, mihomo)
                val uidTotals = totals(uidBase, uidNow)
                val useMihomo =
                    mihomoTotals.first + mihomoTotals.second >=
                        uidTotals.first + uidTotals.second
                val chosenTotals =
                    if (useMihomo) mihomoTotals else uidTotals
                val chosenRate = if (useMihomo) {
                    rate(mihomoPrev, mihomo)
                } else {
                    rate(uidPrev, uidNow)
                }
                val source = when {
                    mihomo == null && uidNow == null ->
                        "unavailable"
                    useMihomo -> "Mihomo core"
                    else -> "TrafficStats (app)"
                }
                samples.addLast(chosenRate)
                while (samples.size > 60) samples.removeFirst()
                _stats.value = VpnStats(
                    downRate = chosenRate.first,
                    upRate = chosenRate.second,
                    totalDown = chosenTotals.first,
                    totalUp = chosenTotals.second,
                    source = source,
                    samples = samples.toList()
                )
                if (tick % 10 == 0) {
                    id.web.shanev.space.util.AppLog.log(
                        "vpn-stats",
                        "source=$source down=${chosenRate.first} " +
                            "up=${chosenRate.second} " +
                            "totalDown=${chosenTotals.first} " +
                            "totalUp=${chosenTotals.second} " +
                            "mihomo=${mihomo?.first}/${mihomo?.second} " +
                            "uid=$rx/$tx"
                    )
                }
                _controllerReachable.value = mihomo != null
                if (mihomo != null) mihomoPrev = mihomo
                if (uidNow != null) uidPrev = uidNow
            }
        }
    }

    private fun stopStats() {
        statsJob?.cancel()
        statsJob = null
        _stats.value = VpnStats()
    }

    /**
     * Called when the proxy auto-disables itself (all nodes dead /
     * watchdog) so the persisted setting can be turned off too.
     * Registered by ShanevApp.
     */
    @Volatile
    var onAutoDisabled: ((String) -> Unit)? = null

    @Volatile
    private var watchdogJob: Job? = null

    @Volatile
    private var currentLocation: ProxyLocation = ProxyLocation.SINGAPORE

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
                _statusText.value =
                    "Starting proxy (${nodes.size} servers)…"
                // Halving fallback: one bad converted node must not
                // kill the whole location (Singapore config reject).
                val running = MihomoProcessManager.startWithFallback(
                    appContext, nodes
                )
                currentNodes = running
                _statusText.value = "Verifying servers…"
                currentLocation = location
                check(verifyExitCountry(appContext, location, running)) {
                    "No ${location.label} server actually works right " +
                        "now (all tested nodes failed). Proxy stays " +
                        "off so websites keep loading directly."
                }
                // Only route WebView traffic once a verified node is
                // pinned, so pages never leak through a wrong exit.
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
                startWatchdog(appContext)
                startStats(appContext)
            }
            withContext(Dispatchers.Main) { onDone(ok) }
        }
    }

    fun disable(onDone: () -> Unit = {}) {
        stopStats()
        watchdogJob?.cancel()
        watchdogJob = null
        scope.launch {
            runCatching { clearProxyOverride() }
            MihomoProcessManager.stop()
            _state.value = State.OFF
            _statusText.value = null
            _exitInfo.value = null
            _exitDetails.value = null
            _connectedSince.value = null
            _verifyingExit.value = false
            withContext(Dispatchers.Main) { onDone() }
        }
    }

    private fun proxyClient(timeoutSec: Long): OkHttpClient =
        OkHttpClient.Builder()
            .proxy(
                Proxy(
                    Proxy.Type.HTTP,
                    InetSocketAddress(
                        "127.0.0.1", ProxyFetcher.MIXED_PORT
                    )
                )
            )
            .connectTimeout(timeoutSec, TimeUnit.SECONDS)
            .readTimeout(timeoutSec, TimeUnit.SECONDS)
            .callTimeout(timeoutSec + 5, TimeUnit.SECONDS)
            .build()

    /**
     * Real HTTPS through the pinned node. The mixed port accepting
     * TCP only proves Mihomo is up; a dead/blackholing node passes
     * that while every website hangs. generate_204 must return 204.
     */
    private fun probeThroughProxy(timeoutSec: Long = 8): Boolean =
        runCatching {
            proxyClient(timeoutSec).newCall(
                Request.Builder()
                    .url("https://www.gstatic.com/generate_204")
                    .build()
            ).execute().use { it.code == 204 }
        }.getOrDefault(false)

    /** Controller API probe for stats/debug (secret + cleartext). */
    fun probeController(context: Context): Boolean {
        val ok = runCatching {
            controllerClient().newCall(
                controllerRequest(context.applicationContext, "/version")
                    .build()
            ).execute().use { it.isSuccessful }
        }.getOrDefault(false)
        _controllerReachable.value = ok
        return ok
    }

    private fun startWatchdog(context: Context) {
        watchdogJob?.cancel()
        watchdogJob = scope.launch {
            var failures = 0
            while (isActive && _state.value == State.ON) {
                delay(30_000)
                if (_state.value != State.ON) break
                if (probeThroughProxy()) {
                    failures = 0
                    continue
                }
                failures++
                if (failures < 2) continue
                // Node died mid-session: try to switch, else turn
                // the proxy off instead of blackholing websites.
                _notice.value =
                    "Proxy server stopped responding; " +
                        "finding another…"
                val switched = switchToWorkingNode(context)
                if (switched) {
                    failures = 0
                    _notice.value = "Switched to a working " +
                        "${currentLocation.label} server."
                    refreshExitInfo(context)
                } else {
                    autoDisable(
                        context,
                        "Proxy turned off: no " +
                            "${currentLocation.label} server works " +
                            "right now. Websites load directly again."
                    )
                    break
                }
            }
        }
    }

    /** Pins nodes until one passes the HTTPS probe. */
    private fun switchToWorkingNode(context: Context): Boolean {
        val delays = nodeDelays(context)
        val ordered = currentNodes
            .sortedBy { delays[it.name] ?: Int.MAX_VALUE }
            .take(10)
        for (node in ordered) {
            if (!selectNode(context, node.name)) continue
            if (!probeThroughProxy()) continue
            val trace = traceThroughProxy(timeoutSec = 10)
            if (trace != null) publishExit(context, node, trace)
            return true
        }
        return false
    }

    private suspend fun autoDisable(context: Context, message: String) {
        stopStats()
        watchdogJob?.cancel()
        watchdogJob = null
        runCatching { clearProxyOverride() }
        MihomoProcessManager.stop()
        _state.value = State.OFF
        _statusText.value = null
        _exitInfo.value = null
        _exitDetails.value = null
        _connectedSince.value = null
        _verifyingExit.value = false
        _controllerReachable.value = null
        _notice.value = message
        withContext(Dispatchers.Main) {
            onAutoDisabled?.invoke(message)
        }
    }

    private data class TraceResult(val ip: String, val loc: String?)

    /**
     * Exit IP through local proxy, trying several endpoints
     * (slow free nodes often time out on one). Country only from
     * Cloudflare trace / ip-api; ipify gives IP only.
     */
    private fun traceThroughProxy(timeoutSec: Long = 15): TraceResult? {
        val proxy = Proxy(
            Proxy.Type.HTTP,
            InetSocketAddress("127.0.0.1", ProxyFetcher.MIXED_PORT)
        )
        val client = OkHttpClient.Builder()
            .proxy(proxy)
            .connectTimeout(timeoutSec, TimeUnit.SECONDS)
            .readTimeout(timeoutSec, TimeUnit.SECONDS)
            .callTimeout(timeoutSec + 5, TimeUnit.SECONDS)
            .build()
        fun get(url: String): String? = runCatching {
            client.newCall(Request.Builder().url(url).build())
                .execute().use { r ->
                    if (!r.isSuccessful) null
                    else r.body?.string()?.takeIf { it.isNotBlank() }
                }
        }.getOrNull()
        get("https://www.cloudflare.com/cdn-cgi/trace")?.let { text ->
            val fields = text.lineSequence().mapNotNull { line ->
                val parts = line.split("=", limit = 2)
                if (parts.size == 2) parts[0] to parts[1] else null
            }.toMap()
            fields["ip"]?.takeIf { it.isNotBlank() }?.let {
                return TraceResult(it, fields["loc"])
            }
        }
        get("https://ipapi.co/json/")
            ?.let { body ->
                runCatching {
                    val json = JSONObject(body)
                    val ip = json.optString("ip")
                    if (ip.isNotBlank()) return TraceResult(
                        ip,
                        json.optString("country_code")
                            .takeIf { it.isNotBlank() }
                    )
                }
            }
        get("https://api.ipify.org?format=json")?.let { body ->
            runCatching {
                val ip = JSONObject(body).optString("ip")
                if (ip.isNotBlank()) return TraceResult(ip, null)
            }
        }
        return null
    }

    private fun controllerClient(): OkHttpClient =
        OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()

    private fun controllerRequest(
        context: Context,
        path: String
    ): Request.Builder =
        Request.Builder()
            .url(
                "http://127.0.0.1:${ProxyFetcher.CONTROLLER_PORT}" + path
            )
            .header(
                "Authorization",
                "Bearer " + MihomoProcessManager.controllerSecret(context)
            )

    /** Delay per node from the controller health-check API. */
    private fun nodeDelays(context: Context): Map<String, Int> =
        runCatching {
            val body = controllerClient().newCall(
                controllerRequest(
                    context,
                    "/group/AUTO-FASTEST/delay" +
                        "?url=http%3A%2F%2Fwww.gstatic.com" +
                        "%2Fgenerate_204&timeout=5000"
                ).build()
            ).execute().use { response ->
                if (!response.isSuccessful) return@runCatching emptyMap()
                response.body?.string().orEmpty()
            }
            val json = JSONObject(body)
            buildMap {
                for (key in json.keys()) {
                    val delay = json.optInt(key, -1)
                    if (delay > 0) put(key, delay)
                }
            }
        }.getOrDefault(emptyMap())

    /** Pins AUTO-FASTEST to [nodeName] via the controller API. */
    private fun selectNode(context: Context, nodeName: String): Boolean =
        runCatching {
            val payload = JSONObject().put("name", nodeName).toString()
            controllerClient().newCall(
                controllerRequest(context, "/proxies/AUTO-FASTEST")
                    .put(
                        payload.toRequestBody(
                            "application/json".toMediaType()
                        )
                    )
                    .build()
            ).execute().use { it.isSuccessful }
        }.getOrDefault(false)

    /**
     * Free lists mislabel countries (a "Japan" node exiting in
     * Singapore). Pins nodes fastest-first, checking the real exit
     * country via trace, up to 10 attempts; keeps the first match.
     * If none match, keeps the fastest working node and posts an
     * honest notice instead of pretending.
     */
    private fun verifyExitCountry(
        context: Context,
        location: ProxyLocation,
        nodes: List<ProxyNode>
    ): Boolean {
val expected = location.code
        val delays = nodeDelays(context)
        _controllerReachable.value =
            delays.isNotEmpty() || probeController(context)
        val ordered = nodes.sortedBy { delays[it.name] ?: Int.MAX_VALUE }
        var fastestWorking: Pair<ProxyNode, TraceResult?>? = null
        val attempts = ordered
            .filter { delays.isEmpty() || delays.containsKey(it.name) }
            .take(10)
            .ifEmpty { ordered.take(10) }
        for (node in attempts) {
            if (!selectNode(context, node.name)) continue
            // Real HTTPS first: a node that blackholes traffic must
            // never become the pinned exit (websites would hang).
            if (!probeThroughProxy()) continue
            val trace = traceThroughProxy(timeoutSec = 10)
            if (fastestWorking == null) fastestWorking = node to trace
            if (expected == null ||
                trace?.loc.equals(expected, ignoreCase = true)
            ) {
                if (trace != null) publishExit(context, node, trace)
                else _verifyingExit.value = true
                return true
            }
        }
        val fallback = fastestWorking
        if (fallback != null) {
            selectNode(context, fallback.first.name)
            val trace = fallback.second
            if (trace != null) {
                publishExit(context, fallback.first, trace)
                if (expected != null) {
                    val actual = trace.loc ?: "unknown"
                    _notice.value =
                        "Servers labeled ${location.label} currently " +
                            "exit in $actual; using the fastest one."
                }
            } else {
                _verifyingExit.value = true
                scope.launch { retryExitVerification(context) }
            }
            return true
        }
        return false
    }

    private fun publishExit(
        context: Context,
        node: ProxyNode,
        trace: TraceResult
    ) {
        val previous = _exitDetails.value
            ?.takeIf { it.ip == trace.ip }
        _exitDetails.value = ExitDetails(
            ip = trace.ip,
            countryCode = trace.loc ?: previous?.countryCode,
            city = previous?.city,
            nodeName = node.name,
            nodeType = node.type,
            region = previous?.region,
            isp = previous?.isp,
            org = previous?.org,
            asn = previous?.asn,
            timezone = previous?.timezone,
            hosting = previous?.hosting,
            proxyDetected = previous?.proxyDetected
        )
        // Fill city/ISP/ASN/etc. in background (ip-api via proxy).
        scope.launch { enrichExitDetails(trace.ip) }
        _exitInfo.value =
            listOfNotNull(trace.ip, trace.loc).joinToString(" · ")
        _verifyingExit.value = false
    }

    /** Background exit-IP retry for ~3 minutes after ON. */
    private suspend fun retryExitVerification(context: Context) {
        repeat(12) {
            if (_state.value != State.ON &&
                _state.value != State.STARTING
            ) {
                _verifyingExit.value = false
                return
            }
            if (_exitDetails.value != null) {
                _verifyingExit.value = false
                return
            }
            kotlinx.coroutines.delay(10_000)
            val trace = traceThroughProxy(timeoutSec = 15)
            if (trace != null) {
                val node = currentNodes.firstOrNull {
                    it.name == fastestNodeName(context)
                } ?: currentNodes.firstOrNull()
                if (node != null) publishExit(context, node, trace)
                else {
                    _exitDetails.value = ExitDetails(
                        trace.ip, trace.loc, null, null, null
                    )
                    _verifyingExit.value = false
                }
                refreshExitInfo(context)
                return
            }
        }
        _verifyingExit.value = false
    }

    /** Exit IP/country/city through the proxy + fastest node name. */
    fun refreshExitInfo(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            val trace = traceThroughProxy() ?: run {
                if (_exitDetails.value == null) {
                    _verifyingExit.value = true
                    retryExitVerification(appContext)
                }
                return@launch
            }
            val nodeName = fastestNodeName(appContext)
                ?: _exitDetails.value?.nodeName
            val nodeType = currentNodes
                .firstOrNull { it.name == nodeName }?.type
                ?: _exitDetails.value?.nodeType
            val previous = _exitDetails.value
                ?.takeIf { it.ip == trace.ip }
            _exitDetails.value = ExitDetails(
                ip = trace.ip,
                countryCode = trace.loc ?: previous?.countryCode,
                city = previous?.city,
                nodeName = nodeName,
                nodeType = nodeType,
                region = previous?.region,
                isp = previous?.isp,
                org = previous?.org,
                asn = previous?.asn,
                timezone = previous?.timezone,
                hosting = previous?.hosting,
                proxyDetected = previous?.proxyDetected
            )
            enrichExitDetails(trace.ip)
            _exitInfo.value =
                listOfNotNull(trace.ip, trace.loc).joinToString(" · ")
        }
    }


    /**
     * City/region/ISP/org/ASN/timezone/hosting for the exit IP.
     * Primary ip-api.com (free tier is HTTP-only; scoped cleartext
     * exception in network_security_config, query carries only the
     * exit IP and travels through the proxy), fallback ipapi.co.
     * Best-effort: rows simply stay hidden on failure.
     */
    private fun enrichExitDetails(ip: String) {
        val client = proxyClient(timeoutSec = 10)
        fun get(url: String): JSONObject? = runCatching {
            client.newCall(Request.Builder().url(url).build())
                .execute().use { r ->
                    if (!r.isSuccessful) null
                    else r.body?.string()?.let { JSONObject(it) }
                }
        }.getOrNull()
        fun apply(
            countryCode: String?, region: String?, city: String?,
            isp: String?, org: String?, asn: String?,
            timezone: String?, hosting: Boolean?, proxy: Boolean?
        ) {
            val current = _exitDetails.value ?: return
            if (current.ip != ip) return
            _exitDetails.value = current.copy(
                countryCode = countryCode ?: current.countryCode,
                city = city ?: current.city,
                region = region ?: current.region,
                isp = isp ?: current.isp,
                org = org ?: current.org,
                asn = asn ?: current.asn,
                timezone = timezone ?: current.timezone,
                hosting = hosting ?: current.hosting,
                proxyDetected = proxy ?: current.proxyDetected
            )
        }
        fun String?.clean() = this?.trim()?.takeIf { it.isNotBlank() }
        val fields = "status,country,countryCode,regionName,city," +
            "isp,org,as,timezone,hosting,proxy"
        val ipApi = get("http://ip-api.com/json/$ip?fields=$fields")
        if (ipApi != null &&
            ipApi.optString("status") == "success"
        ) {
            apply(
                countryCode = ipApi.optString("countryCode").clean(),
                region = ipApi.optString("regionName").clean(),
                city = ipApi.optString("city").clean(),
                isp = ipApi.optString("isp").clean(),
                org = ipApi.optString("org").clean(),
                asn = ipApi.optString("as").clean(),
                timezone = ipApi.optString("timezone").clean(),
                hosting = if (ipApi.has("hosting"))
                    ipApi.optBoolean("hosting") else null,
                proxy = if (ipApi.has("proxy"))
                    ipApi.optBoolean("proxy") else null
            )
            return
        }
        val ipapiCo = get("https://ipapi.co/$ip/json/") ?: return
        apply(
            countryCode = ipapiCo.optString("country_code").clean(),
            region = ipapiCo.optString("region").clean(),
            city = ipapiCo.optString("city").clean(),
            isp = ipapiCo.optString("org").clean(),
            org = null,
            asn = ipapiCo.optString("asn").clean(),
            timezone = ipapiCo.optString("timezone").clean(),
            hosting = null,
            proxy = null
        )
    }

    /** Mihomo controller: which node AUTO-FASTEST currently picked. */
    private fun fastestNodeName(context: Context): String? =
        runCatching {
            val body = controllerClient().newCall(
                controllerRequest(context, "/proxies/AUTO-FASTEST")
                    .build()
            ).execute().use { response ->
                if (!response.isSuccessful) return@runCatching null
                response.body?.string().orEmpty()
            }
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
                val fields = text.lineSequence().mapNotNull { line ->
                    val parts = line.split("=", limit = 2)
                    if (parts.size == 2) parts[0] to parts[1] else null
                }.toMap()
                fields["ip"]?.takeIf { it.isNotBlank() }?.also { ip ->
                    _realIpDetails.value = RealIpDetails(
                        ip, fields["loc"]?.takeIf { it.isNotBlank() }
                    )
                }
            }.getOrNull() ?: _realIp.value
        }
    }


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
