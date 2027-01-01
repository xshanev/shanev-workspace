package id.web.shanev.space

import id.web.shanev.space.browser.proxy.ProxyFetcher
import id.web.shanev.space.browser.proxy.ProxyNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Hysteria2/TUIC URI parsing. These paths never touch
 * android.util.Base64 or org.json, so plain JVM tests are safe
 * (unlike VMess/SS legacy, which need the Android runtime).
 */
class ProxyFetcherTest {

    private fun parse(uri: String): ProxyNode? =
        ProxyFetcher.parseUri(uri, "Fallback-1")

    private fun fields(uri: String): List<String> {
        val node = parse(uri)
        assertNotNull(uri, node)
        return node!!.yamlFields
    }

    // ---------- Hysteria2 ----------

    @Test
    fun `hysteria2 full uri to mihomo yaml`() {
        val node = parse(
            "hysteria2://secret-pass@hy2.example.com:443" +
                "?sni=cdn.example.com&insecure=0&alpn=h3" +
                "#SG%20Hy2"
        )
        assertNotNull(node)
        node!!
        assertEquals("SG Hy2", node.name)
        assertEquals("hysteria2", node.type)
        assertEquals("hy2.example.com", node.server)
        assertEquals(443, node.port)
        assertTrue(node.tls)
        assertTrue("type: hysteria2" in node.yamlFields)
        assertTrue("server: 'hy2.example.com'" in node.yamlFields)
        assertTrue("port: 443" in node.yamlFields)
        assertTrue("password: 'secret-pass'" in node.yamlFields)
        assertTrue("sni: 'cdn.example.com'" in node.yamlFields)
        assertTrue("alpn: ['h3']" in node.yamlFields)
        // Never skip certificate verification.
        assertFalse(
            node.yamlFields.any { it.contains("skip-cert-verify") }
        )
    }

    @Test
    fun `hy2 alias and sni defaults to host`() {
        val node = parse("hy2://pw@203.0.113.7:8443#Alias")
        assertNotNull(node)
        node!!
        assertEquals("hysteria2", node.type)
        assertEquals("Alias", node.name)
        assertTrue("sni: '203.0.113.7'" in node.yamlFields)
        assertFalse(node.yamlFields.any { it.startsWith("alpn:") })
        assertFalse(node.yamlFields.any { it.startsWith("obfs") })
    }

    @Test
    fun `hysteria2 salamander obfs`() {
        val yaml = fields(
            "hysteria2://pw@hy2.example.com:443" +
                "?obfs=salamander&obfs-password=obfs-secret#Obfs"
        )
        assertTrue("obfs: salamander" in yaml)
        assertTrue("obfs-password: 'obfs-secret'" in yaml)
    }

    @Test
    fun `hysteria2 broken obfs dropped`() {
        // Unknown obfs type.
        assertNull(
            parse(
                "hysteria2://pw@hy2.example.com:443" +
                    "?obfs=unknown&obfs-password=x#A"
            )
        )
        // Salamander without its password.
        assertNull(
            parse(
                "hysteria2://pw@hy2.example.com:443" +
                    "?obfs=salamander#A"
            )
        )
        // Stray obfs-password with no obfs type.
        assertNull(
            parse(
                "hysteria2://pw@hy2.example.com:443" +
                    "?obfs-password=x#A"
            )
        )
    }

    @Test
    fun `hysteria2 insecure dropped never skip-cert-verify`() {
        assertNull(
            parse("hysteria2://pw@hy2.example.com:443?insecure=1#A")
        )
        assertNull(
            parse("hy2://pw@hy2.example.com:443?insecure=true#A")
        )
        assertNull(
            parse(
                "hysteria2://pw@hy2.example.com:443" +
                    "?skip-cert-verify=1#A"
            )
        )
        assertNotNull(
            parse("hysteria2://pw@hy2.example.com:443?insecure=0#A")
        )
    }

    @Test
    fun `hysteria2 pinSHA256 fingerprint only when valid`() {
        val pin = "0123456789abcdef".repeat(4)
        val yaml = fields(
            "hysteria2://pw@hy2.example.com:443?pinSHA256=$pin#A"
        )
        assertTrue("fingerprint: '$pin'" in yaml)

        val colonPin = List(32) { "ab" }.joinToString(":")
        val colonYaml = fields(
            "hysteria2://pw@hy2.example.com:443" +
                "?pinSHA256=$colonPin#A"
        )
        assertTrue("fingerprint: '$colonPin'" in colonYaml)

        // Malformed pin: node kept (normal TLS verify), no field.
        val badYaml = fields(
            "hysteria2://pw@hy2.example.com:443?pinSHA256=xyz#A"
        )
        assertFalse(badYaml.any { it.startsWith("fingerprint:") })
    }

    @Test
    fun `hysteria2 password yaml quoting and bad host dropped`() {
        val yaml = fields(
            "hysteria2://p%27ass@hy2.example.com:443#A"
        )
        assertTrue("password: 'p''ass'" in yaml)
        assertNull(parse("hysteria2://pw@bad_host!:443#A"))
        assertNull(parse("hysteria2://pw@hy2.example.com:99999#A"))
        assertNull(parse("hysteria2://@hy2.example.com:443#A"))
    }

    // ---------- TUIC ----------

    private val uuid = "123e4567-e89b-12d3-a456-426614174000"

    @Test
    fun `tuic full uri to mihomo yaml`() {
        val node = parse(
            "tuic://$uuid:tuic-pass@tuic.example.com:443" +
                "?congestion_control=bbr&udp_relay_mode=native" +
                "&alpn=h3&sni=cdn.example.com&allow_insecure=0" +
                "&reduce_rtt=1#SG%20Tuic"
        )
        assertNotNull(node)
        node!!
        assertEquals("SG Tuic", node.name)
        assertEquals("tuic", node.type)
        assertEquals("tuic.example.com", node.server)
        assertEquals(443, node.port)
        assertTrue(node.tls)
        assertTrue("type: tuic" in node.yamlFields)
        assertTrue("server: 'tuic.example.com'" in node.yamlFields)
        assertTrue("port: 443" in node.yamlFields)
        assertTrue("uuid: '$uuid'" in node.yamlFields)
        assertTrue("password: 'tuic-pass'" in node.yamlFields)
        assertTrue("sni: 'cdn.example.com'" in node.yamlFields)
        assertTrue(
            "congestion-controller: 'bbr'" in node.yamlFields
        )
        assertTrue("udp-relay-mode: 'native'" in node.yamlFields)
        assertTrue("alpn: ['h3']" in node.yamlFields)
        assertTrue("reduce-rtt: true" in node.yamlFields)
        assertFalse(
            node.yamlFields.any { it.contains("skip-cert-verify") }
        )
    }

    @Test
    fun `tuic minimal defaults omit optional fields`() {
        val yaml = fields("tuic://$uuid:pw@tuic.example.com:8443#A")
        assertTrue("sni: 'tuic.example.com'" in yaml)
        assertFalse(
            yaml.any { it.startsWith("congestion-controller:") }
        )
        assertFalse(yaml.any { it.startsWith("udp-relay-mode:") })
        assertFalse(yaml.any { it.startsWith("reduce-rtt:") })
    }

    @Test
    fun `tuic bad uuid or missing password dropped`() {
        assertNull(
            parse("tuic://not-a-uuid:pw@tuic.example.com:443#A")
        )
        // TUIC v4 token-only link: no UUID, dropped.
        assertNull(parse("tuic://sometoken@tuic.example.com:443#A"))
        assertNull(parse("tuic://$uuid@tuic.example.com:443#A"))
        assertNull(parse("tuic://$uuid:@tuic.example.com:443#A"))
    }

    @Test
    fun `tuic allow_insecure dropped`() {
        assertNull(
            parse(
                "tuic://$uuid:pw@tuic.example.com:443" +
                    "?allow_insecure=1#A"
            )
        )
        assertNull(
            parse(
                "tuic://$uuid:pw@tuic.example.com:443" +
                    "?allowInsecure=true#A"
            )
        )
    }

    @Test
    fun `tuic congestion and udp relay allowlists`() {
        for (cc in listOf("bbr", "cubic", "new_reno")) {
            val yaml = fields(
                "tuic://$uuid:pw@tuic.example.com:443" +
                    "?congestion_control=$cc#A"
            )
            assertTrue("congestion-controller: '$cc'" in yaml)
        }
        assertNull(
            parse(
                "tuic://$uuid:pw@tuic.example.com:443" +
                    "?congestion_control=vegas#A"
            )
        )
        for (mode in listOf("native", "quic")) {
            val yaml = fields(
                "tuic://$uuid:pw@tuic.example.com:443" +
                    "?udp_relay_mode=$mode#A"
            )
            assertTrue("udp-relay-mode: '$mode'" in yaml)
        }
        assertNull(
            parse(
                "tuic://$uuid:pw@tuic.example.com:443" +
                    "?udp_relay_mode=tcp#A"
            )
        )
    }

    @Test
    fun `tuic alpn allowlist filters unknown values`() {
        val yaml = fields(
            "tuic://$uuid:pw@tuic.example.com:443" +
                "?alpn=h3,evil-proto,h2#A"
        )
        assertTrue("alpn: ['h3', 'h2']" in yaml)
    }

    @Test
    fun `tuic reduce-rtt false and invalid dropped`() {
        val yaml = fields(
            "tuic://$uuid:pw@tuic.example.com:443?reduce_rtt=0#A"
        )
        assertTrue("reduce-rtt: false" in yaml)
        assertNull(
            parse(
                "tuic://$uuid:pw@tuic.example.com:443" +
                    "?reduce_rtt=maybe#A"
            )
        )
    }

    // ---------- Whole config ----------

    @Test
    fun `buildConfigYaml carries hy2 and tuic without skip verify`() {
        val nodes = listOfNotNull(
            parse(
                "hysteria2://pw@hy2.example.com:443" +
                    "?obfs=salamander&obfs-password=x#Hy2Node"
            ),
            parse(
                "tuic://$uuid:pw@tuic.example.com:443" +
                    "?congestion_control=cubic#TuicNode"
            )
        )
        assertEquals(2, nodes.size)
        val yaml = ProxyFetcher.buildConfigYaml(nodes, "test-secret")
        assertTrue(yaml.contains("type: hysteria2"))
        assertTrue(yaml.contains("obfs: salamander"))
        assertTrue(yaml.contains("type: tuic"))
        assertTrue(yaml.contains("congestion-controller: 'cubic'"))
        assertFalse(yaml.contains("skip-cert-verify: true"))
    }
}
