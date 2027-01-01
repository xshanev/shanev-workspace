package id.web.shanev.space.browser.proxy

import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

enum class ProxyLocation(
    val label: String,
    /** ISO country code for Au1rxx by-country feed; null = custom. */
    val code: String?,
    val flag: String
) {
    SINGAPORE("Singapore", "SG", "🇸🇬"),
    JAPAN("Japan", "JP", "🇯🇵"),
    UNITED_STATES("United States", "US", "🇺🇸"),
    HONG_KONG("Hong Kong", "HK", "🇭🇰"),
    TAIWAN("Taiwan", "TW", "🇹🇼"),
    SOUTH_KOREA("South Korea", "KR", "🇰🇷"),
    GERMANY("Germany", "DE", "🇩🇪"),
    NETHERLANDS("Netherlands", "NL", "🇳🇱"),
    UNITED_KINGDOM("United Kingdom", "GB", "🇬🇧"),
    FRANCE("France", "FR", "🇫🇷"),
    CANADA("Canada", "CA", "🇨🇦"),
    AUSTRALIA("Australia", "AU", "🇦🇺"),
    INDONESIA("Indonesia", "ID", "🇮🇩"),
    MALAYSIA("Malaysia", "MY", "🇲🇾"),
    THAILAND("Thailand", "TH", "🇹🇭"),
    BELGIUM("Belgium", "BE", "🇧🇪"),
    SWITZERLAND("Switzerland", "CH", "🇨🇭"),
    COLOMBIA("Colombia", "CO", "🇨🇴"),
    ITALY("Italy", "IT", "🇮🇹"),
    MEXICO("Mexico", "MX", "🇲🇽"),
    NEW_ZEALAND("New Zealand", "NZ", "🇳🇿"),
    CUSTOM("Custom", null, "");

    val displayName: String
        get() = if (flag.isEmpty()) label else "$flag $label"

    companion object {
        /** Quick chips shown before the full country picker. */
        val quick = listOf(SINGAPORE, JAPAN, CUSTOM)
        fun fromStored(value: String): ProxyLocation =
            entries.firstOrNull { it.name == value } ?: SINGAPORE
    }
}

/**
 * Regional-indicator flag emoji for an ISO country code
 * ("SG" -> 🇸🇬). Empty for null/invalid codes; UI falls back to a
 * code badge. Some OEM fonts render flags as letter pairs, which
 * is why the code badge is always shown alongside in pickers.
 */
fun flagEmojiFor(countryCode: String?): String {
    val code = countryCode?.trim()?.uppercase() ?: return ""
    if (code.length != 2 || !code.all { it in 'A'..'Z' }) return ""
    return code.map { 0x1F1E6 + (it - 'A') }
        .joinToString("") { String(Character.toChars(it)) }
}

/** One parsed proxy node, already converted to Mihomo YAML fields. */
data class ProxyNode(
    val name: String,
    val type: String,
    val server: String,
    val port: Int,
    /** YAML mapping lines (without the leading "- name:" line). */
    val yamlFields: List<String>,
    /** TLS/Reality transport; preferred over plaintext nodes. */
    val tls: Boolean = false
)

/**
 * Fetches free public proxy nodes (VLESS/Trojan/SS/VMess/Hysteria2/
 * TUIC) from public
 * GitHub lists, filters by country keyword in the node name, and
 * converts them to Mihomo YAML. These are untrusted third-party
 * servers; the UI warns about that. HTTPS content stays encrypted,
 * but the node operator can see connection metadata.
 */
object ProxyFetcher {

    const val MIXED_PORT = 10809
    const val CONTROLLER_PORT = 9090
    const val MAX_NODES = 40

    /** One public list. [countryDirect] lists are already split by
        exit country, so every parseable node matches the location
        even when its name carries no country keyword. */
    private data class Source(
        val url: String,
        val countryDirect: Boolean = false
    )

    // Ordered by quality, live-tested first (verified 2026-12-30):
    // 1. Au1rxx/free-vpn-subscriptions per-country base64 feeds —
    //    HTTP-over-proxy verified hourly, split by exit country
    //    (SG ~364 / JP ~129 nodes in the 2026-12-28 snapshot).
    // 2. morpheusadam/v2ray-config verified/top bundles — dialled
    //    through real sites every 3 hours, but mostly US/EU exits,
    //    so SG/JP yield is low; keyword filter still applies.
    // 3. Alirewa/V2ray-Configs sub1 (top-100 base64, quality
    //    scored) then config.txt (2000 raw, refreshed ~30 min).
    // 4. Older barry-far / Epodonios protocol lists as fallback.
    // OpenTunnel (opentunnel.net/v2ray-servers) is skipped: only an
    // HTML node table was found, no machine-readable endpoint.
    // Japan-labelled nodes are scarce in any single list; collect
    // across protocols/sources (delay/probe filtering happens in
    // ProxyCoreController, dead nodes never get pinned).
    private fun sourcesFor(location: ProxyLocation): List<Source> {
        val code = location.code ?: "SG"
        return listOf(
            Source(
                "https://raw.githubusercontent.com/Au1rxx/" +
                    "free-vpn-subscriptions/main/output/by-country/" +
                    "v2ray-base64-$code.txt",
                countryDirect = true
            ),
            Source(
                "https://raw.githubusercontent.com/morpheusadam/" +
                    "v2ray-config/main/subs/bundles/verified.txt"
            ),
            Source(
                "https://raw.githubusercontent.com/morpheusadam/" +
                    "v2ray-config/main/subs/bundles/top.txt"
            ),
            Source(
                "https://raw.githubusercontent.com/Alirewa/" +
                    "V2ray-Configs/main/sub1.txt"
            ),
            Source(
                "https://raw.githubusercontent.com/Alirewa/" +
                    "V2ray-Configs/main/config.txt"
            ),
            Source(
                "https://raw.githubusercontent.com/barry-far/V2ray-Config" +
                    "/main/Splitted-By-Protocol/vless.txt"
            ),
            Source(
                "https://raw.githubusercontent.com/barry-far/V2ray-Config" +
                    "/main/Splitted-By-Protocol/trojan.txt"
            ),
            Source(
                "https://raw.githubusercontent.com/barry-far/V2ray-Config" +
                    "/main/Splitted-By-Protocol/vmess.txt"
            ),
            Source(
                "https://raw.githubusercontent.com/barry-far/V2ray-Config" +
                    "/main/Splitted-By-Protocol/ss.txt"
            ),
            Source(
                "https://raw.githubusercontent.com/Epodonios/v2ray-configs" +
                    "/main/Splitted-By-Protocol/vless.txt"
            ),
            Source(
                "https://raw.githubusercontent.com/Epodonios/v2ray-configs" +
                    "/main/Splitted-By-Protocol/trojan.txt"
            ),
            Source(
                "https://raw.githubusercontent.com/Epodonios/v2ray-configs" +
                    "/main/Splitted-By-Protocol/vmess.txt"
            ),
            Source(
                "https://raw.githubusercontent.com/Epodonios/v2ray-configs" +
                    "/main/Splitted-By-Protocol/ss.txt"
            )
        )
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private fun keywords(location: ProxyLocation): List<String> {
        val code = location.code?.lowercase() ?: return emptyList()
        val aliases = when (location) {
            ProxyLocation.SINGAPORE -> listOf("sgp")
            ProxyLocation.JAPAN -> listOf("tokyo", "osaka")
            ProxyLocation.UNITED_STATES -> listOf("usa", "america")
            ProxyLocation.UNITED_KINGDOM -> listOf("uk", "britain", "london")
            ProxyLocation.SOUTH_KOREA -> listOf("korea", "seoul")
            ProxyLocation.HONG_KONG -> listOf("hongkong")
            else -> emptyList()
        }
        return listOf(location.label.lowercase(), code, location.flag) + aliases
    }

    /**
     * Fetches nodes for [location] from the public lists in order,
     * collecting across sources until [MAX_NODES]. Blocking.
     */
    fun fetchNodes(location: ProxyLocation): List<ProxyNode> {
        val keys = keywords(location)
        val prefix = location.code ?: "PX"
        val found = mutableListOf<ProxyNode>()
        val seen = mutableSetOf<String>()
        for (source in sourcesFor(location)) {
            if (found.size >= MAX_NODES) break
            var text = runCatching { fetchText(source.url) }.getOrNull()
                ?: continue
            // Some public lists ship as one base64 subscription blob
            // (Au1rxx by-country, Alirewa sub1).
            if (!text.contains("://")) {
                text = decodeBase64(text) ?: continue
            }
            for (line in text.lineSequence()) {
                if (found.size >= MAX_NODES) break
                val uri = line.trim()
                // Morpheus bundles carry '# ...' header comments.
                if (uri.isEmpty() || uri.startsWith("#")) continue
                val haystack = displayName(uri).lowercase()
                val matches = source.countryDirect || keys.any { key ->
                    if (key.length == 2) {
                        // Word-boundary-ish check so "sg" inside another
                        // word does not match.
                        Regex("(?<![a-z])$key(?![a-z])")
                            .containsMatchIn(haystack)
                    } else {
                        haystack.contains(key)
                    }
                }
                if (!matches) continue
                val node = parseUri(uri, "$prefix-${found.size + 1}")
                    ?: continue
                val dedupeKey =
                    "${node.type}:${node.server}:${node.port}"
                if (seen.add(dedupeKey)) found.add(node)
            }
        }
        // Duplicate proxy names make Mihomo reject the whole config;
        // public lists repeat fragment names constantly.
        return uniqueNames(found).sortedByDescending { it.tls }
    }

    /**
     * Node display name for country matching: the URI fragment, or
     * for VMess the `ps` field inside its base64 JSON (VMess links
     * usually have no fragment, so fragment-only matching missed
     * every labelled VMess node).
     */
    private fun displayName(uri: String): String {
        val fragment = uri.substringAfter('#', "")
        if (fragment.isNotBlank()) {
            return runCatching { URLDecoder.decode(fragment, "UTF-8") }
                .getOrDefault(fragment)
        }
        if (uri.startsWith("vmess://")) {
            val decoded = decodeBase64(
                uri.removePrefix("vmess://").substringBefore('#')
            ) ?: return ""
            return runCatching {
                JSONObject(decoded).optString("ps")
            }.getOrDefault("")
        }
        return ""
    }

    /** Parses user-imported text: one URI per line. */
    fun parseCustom(text: String): List<ProxyNode> {
        val nodes = mutableListOf<ProxyNode>()
        for (line in text.lineSequence()) {
            if (nodes.size >= MAX_NODES) break
            val uri = line.trim()
            if (uri.isEmpty()) continue
            parseUri(uri, "Custom-${nodes.size + 1}")?.let { nodes.add(it) }
        }
        return uniqueNames(nodes).sortedByDescending { it.tls }
    }

    /** Guarantees unique proxy names (Mihomo rejects duplicates). */
    fun uniqueNames(nodes: List<ProxyNode>): List<ProxyNode> {
        val used = mutableSetOf<String>()
        return nodes.map { node ->
            var name = node.name.ifBlank { "Node" }
            if (!used.add(name)) {
                var suffix = 2
                while (!used.add("$name-$suffix")) suffix++
                name = "$name-$suffix"
            }
            if (name == node.name) node else node.copy(name = name)
        }
    }

    private fun fetchText(url: String): String {
        val request = Request.Builder().url(url)
            .header("User-Agent", "ShanevSpace")
            .build()
        return client.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code}" }
            response.body?.string().orEmpty()
        }
    }

    // ---------- URI parsing ----------

    fun parseUri(uri: String, fallbackName: String): ProxyNode? =
        runCatching {
            when {
                uri.startsWith("vless://") ->
                    parseVless(uri, fallbackName)
                uri.startsWith("trojan://") ->
                    parseTrojan(uri, fallbackName)
                uri.startsWith("ss://") ->
                    parseShadowsocks(uri, fallbackName)
                uri.startsWith("vmess://") ->
                    parseVmess(uri, fallbackName)
                uri.startsWith("hysteria2://") ->
                    parseHysteria2(uri, "hysteria2://", fallbackName)
                uri.startsWith("hy2://") ->
                    parseHysteria2(uri, "hy2://", fallbackName)
                uri.startsWith("tuic://") ->
                    parseTuic(uri, fallbackName)
                else -> null
            }
        }.getOrNull()

    private class Parts(
        val credential: String,
        val host: String,
        val port: Int,
        val query: Map<String, String>,
        val name: String
    )

    private fun splitUri(uri: String, scheme: String): Parts? {
        var rest = uri.removePrefix(scheme)
        val name = rest.substringAfter('#', "")
            .let { runCatching { URLDecoder.decode(it, "UTF-8") }
                .getOrDefault(it) }
        rest = rest.substringBefore('#')
        val queryString = rest.substringAfter('?', "")
        rest = rest.substringBefore('?')
        val at = rest.lastIndexOf('@')
        if (at < 0) return null
        val credential = runCatching {
            URLDecoder.decode(rest.substring(0, at), "UTF-8")
        }.getOrDefault(rest.substring(0, at))
        val hostPort = rest.substring(at + 1)
        val host: String
        val port: Int
        if (hostPort.startsWith("[")) {
            val close = hostPort.indexOf(']')
            if (close < 0) return null
            host = hostPort.substring(1, close)
            port = hostPort.substring(close + 2).toIntOrNull() ?: return null
        } else {
            host = hostPort.substringBeforeLast(':')
            port = hostPort.substringAfterLast(':').toIntOrNull()
                ?: return null
        }
        if (!isValidHost(host) || port !in 1..65535) return null
        if (credential.isBlank() || hasControl(credential)) return null
        val query = queryString.split('&')
            .filter { it.contains('=') }
            .associate {
                val k = it.substringBefore('=')
                val v = runCatching {
                    URLDecoder.decode(it.substringAfter('='), "UTF-8")
                }.getOrDefault(it.substringAfter('='))
                k to v
            }
        return Parts(credential, host, port, query, name)
    }

    private fun cleanName(raw: String, fallback: String): String {
        val cleaned = raw.replace(Regex("[\\r\\n\"']"), " ")
            .trim().take(48)
        return cleaned.ifBlank { fallback }
    }

    private fun q(value: String): String =
        "'" + value.filter { !it.isISOControl() }
            .replace("'", "''") + "'"

    private fun hasControl(value: String): Boolean =
        value.any { it.isISOControl() }

    /** Hostname or IP literal only; anything else breaks YAML/Mihomo. */
    private fun isValidHost(host: String): Boolean {
        if (host.isBlank() || host.length > 253 || hasControl(host)) {
            return false
        }
        if (host.contains(':')) {
            // IPv6 literal (brackets already stripped).
            return host.all { it.isDigit() || it in 'a'..'f' ||
                it in 'A'..'F' || it == ':' || it == '.' }
        }
        return host.split('.').all { label ->
            label.isNotEmpty() && label.length <= 63 &&
                label.all { it.isLetterOrDigit() || it == '-' || it == '_' } &&
                !label.startsWith("-") && !label.endsWith("-")
        }
    }

    private val UUID_REGEX = Regex(
        "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-" +
            "[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"
    )

    private fun isValidUuid(value: String): Boolean =
        UUID_REGEX.matches(value.trim())

    private val FINGERPRINTS = setOf(
        "chrome", "firefox", "safari", "ios", "android", "edge",
        "360", "qq", "random", "randomized"
    )

    private fun alpnField(raw: String?): String? {
        val values = raw?.split(',')
            ?.map { it.trim().lowercase() }
            ?.filter { it in setOf("h2", "http/1.1", "h3", "h2c") }
            .orEmpty()
        if (values.isEmpty()) return null
        return "alpn: [" + values.joinToString(", ") { q(it) } + "]"
    }

    /** Nodes asking to skip certificate verification are dropped:
        through an untrusted node that is exactly how MITM happens. */
    private fun wantsInsecure(query: Map<String, String>): Boolean =
        listOf(
            "allowInsecure", "allow_insecure", "allow-insecure",
            "insecure", "skip-cert-verify", "skip_cert_verify"
        ).any { query[it] == "1" || query[it]?.lowercase() == "true" }

    private fun transportFields(
        query: Map<String, String>,
        defaultHost: String
    ): List<String>? {
        val fields = mutableListOf<String>()
        when (query["type"]?.lowercase() ?: "tcp") {
            "ws" -> {
                fields += "network: ws"
                fields += "ws-opts:"
                fields += "  path: ${q(query["path"] ?: "/")}"
                val host = query["host"]
                    ?.takeIf { isValidHost(it) } ?: defaultHost
                fields += "  headers:"
                fields += "    Host: ${q(host)}"
            }
            "grpc" -> {
                fields += "network: grpc"
                fields += "grpc-opts:"
                fields += "  grpc-service-name: " +
                    q(query["serviceName"] ?: query["path"] ?: "")
            }
            "h2", "http" -> {
                fields += "network: h2"
                fields += "h2-opts:"
                fields += "  path: ${q(query["path"] ?: "/")}"
                query["host"]?.takeIf { isValidHost(it) }
                    ?.let { fields += "  host: [${q(it)}]" }
            }
            // "raw" is Xray's name for plain TCP (common in the
            // Au1rxx/Morpheus lists); dropping it lost good nodes.
            "tcp", "raw", "none", "" -> Unit
            // kcp/quic/xhttp/splithttp etc.: converting them as plain
            // TCP produces a broken node; drop it instead.
            else -> return null
        }
        return fields
    }

    private fun parseVless(uri: String, fallback: String): ProxyNode? {
        val parts = splitUri(uri, "vless://") ?: return null
        if (!isValidUuid(parts.credential)) return null
        val query = parts.query
        if (wantsInsecure(query)) return null
        val fields = mutableListOf(
            "type: vless",
            "server: ${q(parts.host)}",
            "port: ${parts.port}",
            "uuid: ${q(parts.credential)}",
            "udp: true"
        )
        val security = query["security"]?.lowercase()
        if (security == "tls" || security == "reality") {
            fields += "tls: true"
            val sni = (query["sni"] ?: query["host"] ?: parts.host)
                .takeIf { isValidHost(it) } ?: parts.host
            fields += "servername: ${q(sni)}"
            query["fp"]?.lowercase()
                ?.takeIf { it in FINGERPRINTS }
                ?.let { fields += "client-fingerprint: ${q(it)}" }
            alpnField(query["alpn"])?.let { fields += it }
            if (security == "reality") {
                // Reality without a valid X25519 public key makes
                // Mihomo reject the entire config.
                val pbk = query["pbk"]?.trim() ?: return null
                if (!Regex("^[A-Za-z0-9_-]{43}=?$").matches(pbk)) {
                    return null
                }
                fields += "reality-opts:"
                fields += "  public-key: ${q(pbk)}"
                query["sid"]?.trim()
                    ?.takeIf {
                        it.length <= 16 && it.length % 2 == 0 &&
                            it.all { c -> c.isDigit() ||
                                c in 'a'..'f' || c in 'A'..'F' }
                    }
                    ?.let { fields += "  short-id: ${q(it)}" }
            }
        }
        val flow = query["flow"]?.trim().orEmpty()
        if (flow.isNotEmpty()) {
            // Unknown flow values are a config-load error in Mihomo.
            if (flow !in setOf(
                    "xtls-rprx-vision", "xtls-rprx-vision-udp443"
                )
            ) return null
            fields += "flow: ${q(flow)}"
        }
        fields += transportFields(query, parts.host) ?: return null
        return ProxyNode(
            cleanName(parts.name, fallback), "vless",
            parts.host, parts.port, fields,
            tls = security == "tls" || security == "reality"
        )
    }

    private fun parseTrojan(uri: String, fallback: String): ProxyNode? {
        val parts = splitUri(uri, "trojan://") ?: return null
        val query = parts.query
        // allowInsecure nodes are dropped, never converted with
        // skip-cert-verify (MITM through an untrusted node).
        if (wantsInsecure(query)) return null
        val fields = mutableListOf(
            "type: trojan",
            "server: ${q(parts.host)}",
            "port: ${parts.port}",
            "password: ${q(parts.credential)}",
            "udp: true"
        )
        val sni = (query["sni"] ?: query["peer"] ?: query["host"]
            ?: parts.host).takeIf { isValidHost(it) } ?: parts.host
        fields += "sni: ${q(sni)}"
        alpnField(query["alpn"])?.let { fields += it }
        fields += transportFields(query, parts.host) ?: return null
        return ProxyNode(
            cleanName(parts.name, fallback), "trojan",
            parts.host, parts.port, fields, tls = true
        )
    }

    private val SS_CIPHERS = setOf(
        "aes-128-gcm", "aes-192-gcm", "aes-256-gcm",
        "chacha20-ietf-poly1305", "xchacha20-ietf-poly1305",
        "2022-blake3-aes-128-gcm", "2022-blake3-aes-256-gcm",
        "2022-blake3-chacha20-poly1305", "none"
    )

    private fun decodeBase64(value: String): String? = runCatching {
        // Subscription blobs may be line-wrapped; strip whitespace
        // before padding math or the length is wrong.
        val normalized = value.filter { !it.isWhitespace() }
            .replace('-', '+').replace('_', '/')
        val padded = normalized +
            "=".repeat((4 - normalized.length % 4) % 4)
        String(Base64.decode(padded, Base64.DEFAULT), Charsets.UTF_8)
    }.getOrNull()

    private fun parseShadowsocks(
        uri: String,
        fallback: String
    ): ProxyNode? {
        // ss://base64(method:password)@host:port?plugin=...#name
        // ss://base64(method:password@host:port)#name  (legacy)
        var rest = uri.removePrefix("ss://")
        val name = rest.substringAfter('#', "")
            .let { runCatching { URLDecoder.decode(it, "UTF-8") }
                .getOrDefault(it) }
        rest = rest.substringBefore('#')
        val queryString = rest.substringAfter('?', "")
        rest = rest.substringBefore('?')
        val method: String
        val password: String
        val host: String
        val port: Int
        if (rest.contains('@')) {
            val userInfo = rest.substringBeforeLast('@')
            val hostPort = rest.substringAfterLast('@')
            val decoded = decodeBase64(userInfo)
                ?: runCatching {
                    URLDecoder.decode(userInfo, "UTF-8")
                }.getOrDefault(userInfo)
            method = decoded.substringBefore(':')
            password = decoded.substringAfter(':', "")
            host = hostPort.substringBeforeLast(':')
                .removeSurrounding("[", "]")
            port = hostPort.substringAfterLast(':').toIntOrNull()
                ?: return null
        } else {
            val decoded = decodeBase64(rest) ?: return null
            val at = decoded.lastIndexOf('@')
            if (at < 0) return null
            val cred = decoded.substring(0, at)
            method = cred.substringBefore(':')
            password = cred.substringAfter(':', "")
            val hostPort = decoded.substring(at + 1)
            host = hostPort.substringBeforeLast(':')
                .removeSurrounding("[", "]")
            port = hostPort.substringAfterLast(':').toIntOrNull()
                ?: return null
        }
        // Only ciphers Mihomo actually supports; legacy ones such as
        // rc4-md5/aes-*-cfb in public lists reject the whole config.
        val cipher = method.trim().lowercase()
        if (cipher !in SS_CIPHERS || password.isBlank() ||
            hasControl(password) || !isValidHost(host) ||
            port !in 1..65535
        ) {
            return null
        }
        val fields = mutableListOf(
            "type: ss",
            "server: ${q(host)}",
            "port: $port",
            "cipher: ${q(cipher)}",
            "password: ${q(password)}",
            "udp: true"
        )
        val plugin = queryString.split('&')
            .firstOrNull { it.startsWith("plugin=") }
            ?.substringAfter('=')
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }
                .getOrDefault(it) }
        if (plugin != null) {
            val pluginParts = plugin.split(';')
            val pluginName = pluginParts.firstOrNull().orEmpty()
            val opts = pluginParts.drop(1)
                .filter { it.contains('=') }
                .associate {
                    it.substringBefore('=') to it.substringAfter('=')
                }
            when {
                pluginName.contains("obfs") -> {
                    fields += "plugin: obfs"
                    fields += "plugin-opts:"
                    fields += "  mode: ${q(opts["obfs"] ?: "http")}"
                    opts["obfs-host"]?.let {
                        fields += "  host: ${q(it)}"
                    }
                }
                pluginName.contains("v2ray-plugin") -> {
                    fields += "plugin: v2ray-plugin"
                    fields += "plugin-opts:"
                    fields += "  mode: websocket"
                    fields += "  tls: ${opts.containsKey("tls")}"
                    opts["host"]?.let { fields += "  host: ${q(it)}" }
                    opts["path"]?.let { fields += "  path: ${q(it)}" }
                }
                pluginName.isNotBlank() -> return null
            }
        }
        return ProxyNode(
            cleanName(name, fallback), "ss", host, port, fields
        )
    }

    private fun parseVmess(uri: String, fallback: String): ProxyNode? {
        val decoded = decodeBase64(uri.removePrefix("vmess://").trim())
            ?: return null
        val json = JSONObject(decoded)
        val host = json.optString("add").ifBlank { return null }
        if (!isValidHost(host)) return null
        val port = json.optString("port").toIntOrNull() ?: return null
        if (port !in 1..65535) return null
        val uuid = json.optString("id").ifBlank { return null }
        if (!isValidUuid(uuid)) return null
        if (json.optBoolean("allowInsecure", false)) return null
        val cipher = json.optString("scy", "auto").ifBlank { "auto" }
            .lowercase()
        if (cipher !in setOf(
                "auto", "aes-128-gcm", "chacha20-poly1305",
                "none", "zero"
            )
        ) return null
        if (json.optInt("aid", 0) < 0) return null
        val fields = mutableListOf(
            "type: vmess",
            "server: ${q(host)}",
            "port: $port",
            "uuid: ${q(uuid)}",
            "alterId: ${json.optInt("aid", 0)}",
            "cipher: ${q(cipher)}",
            "udp: true"
        )
        if (json.optString("tls") == "tls") {
            fields += "tls: true"
            val sni = json.optString("sni")
                .ifBlank { json.optString("host") }
                .ifBlank { host }
                .takeIf { isValidHost(it) } ?: host
            fields += "servername: ${q(sni)}"
        }
        when (json.optString("net", "tcp").lowercase()) {
            "ws" -> {
                fields += "network: ws"
                fields += "ws-opts:"
                fields += "  path: ${q(json.optString("path", "/"))}"
                val wsHost = json.optString("host").ifBlank { host }
                fields += "  headers:"
                fields += "    Host: ${q(wsHost)}"
            }
            "grpc" -> {
                fields += "network: grpc"
                fields += "grpc-opts:"
                fields += "  grpc-service-name: " +
                    q(json.optString("path"))
            }
            "h2" -> {
                fields += "network: h2"
                fields += "h2-opts:"
                fields += "  path: ${q(json.optString("path", "/"))}"
            }
            "tcp", "raw", "" -> Unit
            else -> return null
        }
        return ProxyNode(
            cleanName(json.optString("ps"), fallback), "vmess",
            host, port, fields,
            tls = json.optString("tls") == "tls"
        )
    }

    /**
     * hysteria2://password@host:port?sni=&obfs=salamander&
     * obfs-password=&insecure=0&alpn=&pinSHA256=#name (hy2:// alias).
     * QUIC+TLS, so skip-cert-verify is never emitted: insecure=1
     * nodes are dropped like every other protocol here.
     */
    private fun parseHysteria2(
        uri: String,
        scheme: String,
        fallback: String
    ): ProxyNode? {
        val parts = splitUri(uri, scheme) ?: return null
        val query = parts.query
        if (wantsInsecure(query)) return null
        val fields = mutableListOf(
            "type: hysteria2",
            "server: ${q(parts.host)}",
            "port: ${parts.port}",
            "password: ${q(parts.credential)}",
            "udp: true"
        )
        val sni = (query["sni"] ?: query["peer"] ?: parts.host)
            .takeIf { isValidHost(it) } ?: parts.host
        fields += "sni: ${q(sni)}"
        // Salamander is the only obfs Mihomo converts here; an
        // unknown obfs (or salamander without its password, or a
        // stray obfs-password with no obfs type) converted without
        // obfs is a broken node, so drop it instead.
        val obfs = query["obfs"]?.trim()?.lowercase().orEmpty()
        val obfsPassword = (query["obfs-password"]
            ?: query["obfs_password"] ?: query["obfsPassword"])
            ?.takeIf { it.isNotBlank() }
        when {
            obfs.isEmpty() && obfsPassword == null -> Unit
            obfs == "salamander" && obfsPassword != null &&
                !hasControl(obfsPassword) -> {
                fields += "obfs: salamander"
                fields += "obfs-password: ${q(obfsPassword)}"
            }
            else -> return null
        }
        alpnField(query["alpn"])?.let { fields += it }
        // pinSHA256 is a SHA-256 cert fingerprint, plain or
        // colon-separated hex. Only a well-formed one is emitted;
        // a malformed pin is omitted (normal TLS verification
        // still applies, this never weakens it to skip-verify).
        (query["pinSHA256"] ?: query["pin-sha256"])?.trim()
            ?.takeIf {
                Regex("^[0-9a-fA-F]{64}$").matches(it) ||
                    Regex("^([0-9a-fA-F]{2}:){31}[0-9a-fA-F]{2}$")
                        .matches(it)
            }
            ?.let { fields += "fingerprint: ${q(it.lowercase())}" }
        return ProxyNode(
            cleanName(parts.name, fallback), "hysteria2",
            parts.host, parts.port, fields, tls = true
        )
    }

    /**
     * tuic://uuid:password@host:port?congestion_control=bbr&
     * udp_relay_mode=native&alpn=h3&sni=&allow_insecure=0#name
     * (TUIC v5; v4 token-only links have no valid UUID and drop).
     * Unknown congestion/relay values are a Mihomo config-load
     * error, so they drop the node like an unknown VLESS flow.
     */
    private fun parseTuic(uri: String, fallback: String): ProxyNode? {
        val parts = splitUri(uri, "tuic://") ?: return null
        val query = parts.query
        if (wantsInsecure(query)) return null
        val uuid = parts.credential.substringBefore(':')
        val password = parts.credential.substringAfter(':', "")
        if (!isValidUuid(uuid) || password.isBlank() ||
            hasControl(password)
        ) {
            return null
        }
        val fields = mutableListOf(
            "type: tuic",
            "server: ${q(parts.host)}",
            "port: ${parts.port}",
            "uuid: ${q(uuid)}",
            "password: ${q(password)}",
            "udp: true"
        )
        val sni = (query["sni"] ?: query["peer"] ?: parts.host)
            .takeIf { isValidHost(it) } ?: parts.host
        fields += "sni: ${q(sni)}"
        val congestion = (query["congestion_control"]
            ?: query["congestion-controller"]
            ?: query["congestionControl"])
            ?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (congestion != null) {
            if (congestion !in setOf("bbr", "cubic", "new_reno")) {
                return null
            }
            fields += "congestion-controller: ${q(congestion)}"
        }
        val udpRelayMode = (query["udp_relay_mode"]
            ?: query["udp-relay-mode"] ?: query["udpRelayMode"])
            ?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (udpRelayMode != null) {
            if (udpRelayMode !in setOf("native", "quic")) return null
            fields += "udp-relay-mode: ${q(udpRelayMode)}"
        }
        alpnField(query["alpn"])?.let { fields += it }
        val reduceRtt = (query["reduce_rtt"] ?: query["reduce-rtt"]
            ?: query["zero_rtt_handshake"])
            ?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (reduceRtt != null) {
            when (reduceRtt) {
                "1", "true" -> fields += "reduce-rtt: true"
                "0", "false" -> fields += "reduce-rtt: false"
                else -> return null
            }
        }
        return ProxyNode(
            cleanName(parts.name, fallback), "tuic",
            parts.host, parts.port, fields, tls = true
        )
    }

    // ---------- Mihomo config ----------

    fun buildConfigYaml(
        rawNodes: List<ProxyNode>,
        secret: String
    ): String {
        val nodes = uniqueNames(rawNodes)
        val builder = StringBuilder()
        builder.appendLine("mixed-port: $MIXED_PORT")
        builder.appendLine("allow-lan: false")
        builder.appendLine("mode: rule")
        builder.appendLine("log-level: warning")
        builder.appendLine("ipv6: false")
        builder.appendLine("unified-delay: true")
        builder.appendLine("tcp-concurrent: true")
        builder.appendLine("external-controller: 127.0.0.1:$CONTROLLER_PORT")
        builder.appendLine("secret: ${q(secret)}")
        builder.appendLine()
        builder.appendLine("dns:")
        builder.appendLine("  enable: true")
        builder.appendLine("  enhanced-mode: fake-ip")
        builder.appendLine("  fake-ip-range: 198.18.0.1/16")
        // Local/service names must resolve for real, never fake-ip.
        builder.appendLine("  fake-ip-filter:")
        builder.appendLine("    - '+.lan'")
        builder.appendLine("    - '+.local'")
        builder.appendLine("    - '+.home.arpa'")
        builder.appendLine("    - '+.msftconnecttest.com'")
        builder.appendLine("    - '+.msftncsi.com'")
        builder.appendLine("  default-nameserver:")
        builder.appendLine("    - 1.1.1.1")
        builder.appendLine("    - 8.8.8.8")
        builder.appendLine("  nameserver:")
        builder.appendLine("    - https://1.1.1.1/dns-query")
        builder.appendLine("    - https://8.8.8.8/dns-query")
        builder.appendLine("  proxy-server-nameserver:")
        builder.appendLine("    - 1.1.1.1")
        builder.appendLine("    - 8.8.8.8")
        builder.appendLine()
        builder.appendLine("proxies:")
        for (node in nodes) {
            builder.appendLine("  - name: ${q(node.name)}")
            for (field in node.yamlFields) {
                builder.appendLine("    $field")
            }
        }
        builder.appendLine()
        builder.appendLine("proxy-groups:")
        builder.appendLine("  - name: AUTO-FASTEST")
        // select (not url-test) so the controller can pin the node
        // whose verified exit country matches the user's choice;
        // url-test would keep switching back to the fastest node
        // even when it exits in the wrong country. Health-check
        // url/interval still apply, and the controller picks the
        // fastest verified node itself via the delay API.
        builder.appendLine("    type: select")
        builder.appendLine(
            "    url: \"http://www.gstatic.com/generate_204\""
        )
        builder.appendLine("    interval: 60")
        builder.appendLine("    proxies:")
        for (node in nodes) {
            builder.appendLine("      - ${q(node.name)}")
        }
        builder.appendLine()
        builder.appendLine("rules:")
        builder.appendLine("  - MATCH,AUTO-FASTEST")
        return builder.toString()
    }
}
