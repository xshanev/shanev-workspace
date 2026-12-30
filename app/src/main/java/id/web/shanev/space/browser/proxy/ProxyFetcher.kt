package id.web.shanev.space.browser.proxy

import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

enum class ProxyLocation(val label: String) {
    SINGAPORE("Singapore"),
    JAPAN("Japan"),
    CUSTOM("Custom")
}

/** One parsed proxy node, already converted to Mihomo YAML fields. */
data class ProxyNode(
    val name: String,
    val type: String,
    val server: String,
    val port: Int,
    /** YAML mapping lines (without the leading "- name:" line). */
    val yamlFields: List<String>
)

/**
 * Fetches free public proxy nodes (VLESS/Trojan/SS/VMess) from public
 * GitHub lists, filters by country keyword in the node name, and
 * converts them to Mihomo YAML. These are untrusted third-party
 * servers; the UI warns about that. HTTPS content stays encrypted,
 * but the node operator can see connection metadata.
 */
object ProxyFetcher {

    const val MIXED_PORT = 10809
    const val CONTROLLER_PORT = 9090
    const val MAX_NODES = 20

    private val SOURCES = listOf(
        "https://raw.githubusercontent.com/barry-far/V2ray-Config" +
            "/main/Splitted-By-Protocol/vless.txt",
        "https://raw.githubusercontent.com/barry-far/V2ray-Config" +
            "/main/Splitted-By-Protocol/trojan.txt",
        "https://raw.githubusercontent.com/Epodonios/v2ray-configs" +
            "/main/Splitted-By-Protocol/vless.txt"
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private fun keywords(location: ProxyLocation): List<String> =
        when (location) {
            ProxyLocation.SINGAPORE ->
                listOf("singapore", "sgp", "sg", "🇸🇬")
            ProxyLocation.JAPAN ->
                listOf("japan", "tokyo", "osaka", "jp", "🇯🇵")
            ProxyLocation.CUSTOM -> emptyList()
        }

    /**
     * Fetches nodes for [location] from the public lists in order,
     * collecting across sources until [MAX_NODES]. Blocking.
     */
    fun fetchNodes(location: ProxyLocation): List<ProxyNode> {
        val keys = keywords(location)
        val prefix = if (location == ProxyLocation.SINGAPORE) "SG" else "JP"
        val found = mutableListOf<ProxyNode>()
        val seen = mutableSetOf<String>()
        for (source in SOURCES) {
            if (found.size >= MAX_NODES) break
            var text = runCatching { fetchText(source) }.getOrNull()
                ?: continue
            // Some public lists ship as one base64 subscription blob.
            if (!text.contains("://")) {
                text = decodeBase64(text.trim()) ?: continue
            }
            for (line in text.lineSequence()) {
                if (found.size >= MAX_NODES) break
                val uri = line.trim()
                if (uri.isEmpty()) continue
                val namePart = uri.substringAfter('#', "")
                val decodedName = runCatching {
                    URLDecoder.decode(namePart, "UTF-8")
                }.getOrDefault(namePart)
                val haystack = decodedName.lowercase()
                val matches = keys.any { key ->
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
                    "${node.type}:${node.server}:${node.port}:${node.name}"
                if (seen.add(dedupeKey)) found.add(node)
            }
        }
        return found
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
        return nodes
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
        if (host.isBlank() || port !in 1..65535) return null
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
        "'" + value.replace("'", "''") + "'"

    private fun transportFields(
        query: Map<String, String>,
        defaultHost: String
    ): List<String> {
        val fields = mutableListOf<String>()
        when (query["type"]?.lowercase() ?: "tcp") {
            "ws" -> {
                fields += "network: ws"
                fields += "ws-opts:"
                fields += "  path: ${q(query["path"] ?: "/")}"
                val host = query["host"] ?: defaultHost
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
                query["host"]?.let { fields += "  host: [${q(it)}]" }
            }
        }
        return fields
    }

    private fun parseVless(uri: String, fallback: String): ProxyNode? {
        val parts = splitUri(uri, "vless://") ?: return null
        val query = parts.query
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
            val sni = query["sni"] ?: query["host"] ?: parts.host
            fields += "servername: ${q(sni)}"
            query["fp"]?.let { fields += "client-fingerprint: ${q(it)}" }
            query["alpn"]?.let { alpn ->
                val list = alpn.split(',')
                    .joinToString(", ") { q(it.trim()) }
                fields += "alpn: [$list]"
            }
            if (security == "reality") {
                val pbk = query["pbk"] ?: return null
                fields += "reality-opts:"
                fields += "  public-key: ${q(pbk)}"
                query["sid"]?.let { fields += "  short-id: ${q(it)}" }
            }
        }
        query["flow"]?.takeIf { it.isNotBlank() }
            ?.let { fields += "flow: ${q(it)}" }
        fields += transportFields(query, parts.host)
        return ProxyNode(
            cleanName(parts.name, fallback), "vless",
            parts.host, parts.port, fields
        )
    }

    private fun parseTrojan(uri: String, fallback: String): ProxyNode? {
        val parts = splitUri(uri, "trojan://") ?: return null
        val query = parts.query
        val fields = mutableListOf(
            "type: trojan",
            "server: ${q(parts.host)}",
            "port: ${parts.port}",
            "password: ${q(parts.credential)}",
            "udp: true"
        )
        val sni = query["sni"] ?: query["peer"] ?: query["host"]
            ?: parts.host
        fields += "sni: ${q(sni)}"
        if (query["allowInsecure"] == "1" ||
            query["allowInsecure"] == "true"
        ) {
            fields += "skip-cert-verify: true"
        }
        query["alpn"]?.let { alpn ->
            val list = alpn.split(',').joinToString(", ") { q(it.trim()) }
            fields += "alpn: [$list]"
        }
        fields += transportFields(query, parts.host)
        return ProxyNode(
            cleanName(parts.name, fallback), "trojan",
            parts.host, parts.port, fields
        )
    }

    private fun decodeBase64(value: String): String? = runCatching {
        val normalized = value.replace('-', '+').replace('_', '/')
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
        if (method.isBlank() || password.isBlank() || host.isBlank()) {
            return null
        }
        val fields = mutableListOf(
            "type: ss",
            "server: ${q(host)}",
            "port: $port",
            "cipher: ${q(method)}",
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
        val port = json.optString("port").toIntOrNull() ?: return null
        val uuid = json.optString("id").ifBlank { return null }
        val fields = mutableListOf(
            "type: vmess",
            "server: ${q(host)}",
            "port: $port",
            "uuid: ${q(uuid)}",
            "alterId: ${json.optInt("aid", 0)}",
            "cipher: ${q(json.optString("scy", "auto").ifBlank { "auto" })}",
            "udp: true"
        )
        if (json.optString("tls") == "tls") {
            fields += "tls: true"
            val sni = json.optString("sni")
                .ifBlank { json.optString("host") }
                .ifBlank { host }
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
        }
        return ProxyNode(
            cleanName(json.optString("ps"), fallback), "vmess",
            host, port, fields
        )
    }

    // ---------- Mihomo config ----------

    fun buildConfigYaml(nodes: List<ProxyNode>, secret: String): String {
        val builder = StringBuilder()
        builder.appendLine("mixed-port: $MIXED_PORT")
        builder.appendLine("allow-lan: false")
        builder.appendLine("mode: rule")
        builder.appendLine("log-level: warning")
        builder.appendLine("ipv6: false")
        builder.appendLine("external-controller: 127.0.0.1:$CONTROLLER_PORT")
        builder.appendLine("secret: ${q(secret)}")
        builder.appendLine()
        builder.appendLine("dns:")
        builder.appendLine("  enable: true")
        builder.appendLine("  enhanced-mode: fake-ip")
        builder.appendLine("  nameserver:")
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
        builder.appendLine("    type: url-test")
        builder.appendLine(
            "    url: \"http://www.gstatic.com/generate_204\""
        )
        builder.appendLine("    interval: 60")
        builder.appendLine("    tolerance: 50")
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
