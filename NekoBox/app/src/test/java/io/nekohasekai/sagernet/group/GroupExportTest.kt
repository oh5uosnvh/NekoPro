package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.http.HttpBean
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.fmt.shadowsocks.ShadowsocksBean
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.tuic.TuicBean
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import moe.matsuri.nb4a.proxy.anytls.AnyTLSBean
import org.junit.Assert.*
import org.junit.Test
import org.yaml.snakeyaml.Yaml

class GroupExportTest {
    private val fixtureUuid = "00000000-0000-4000-8000-000000000001"

    private fun <T : AbstractBean> T.endpoint(label: String): T = apply {
        name = label
        serverAddress = "node.example.test"
        serverPort = 443
        initializeDefaultValues()
    }

    @Test fun clipboardCountLimitRunsBeforeEncodingEvenForSmallPayloads() {
        assertEquals("small", GroupClipboardExport.payloadOrNull(200) { "small" })
        assertNull(GroupClipboardExport.payloadOrNull(201) { error("Over-limit groups must bypass encoding") })
        assertNull(GroupClipboardExport.payloadOrNull(Long.MAX_VALUE) { error("Do not narrow the DAO count") })
        assertFalse(GroupClipboardExport.canEncode(201))
        assertNull(GroupClipboardExport.payloadOrNull(200) { "界".repeat(64 * 1024 + 1) })
        assertNotNull(GroupClipboardExport.payloadOrNull(200) { "界".repeat(64 * 1024) })
    }

    @Test fun oversizedGroupOpensTheChooserExactlyOnceAndNeverWritesClipboard() {
        var chooserCount = 0
        var clipboard: String? = "unchanged"
        val payload = GroupClipboardExport.payloadOrNull(201) { error("must not encode") }
        GroupClipboardExport.deliver(payload, openFile = { chooserCount++ }) { clipboard = it }
        assertEquals(1, chooserCount)
        assertEquals("unchanged", clipboard)
        GroupClipboardExport.deliver(GroupClipboardExport.payloadOrNull(200) { "copy" }, openFile = { chooserCount++ }) {
            clipboard = it
        }
        assertEquals(1, chooserCount)
        assertEquals("copy", clipboard)
    }

    @Test fun yamlPreservesStringsAndUniqueOrderedNodeReferences() {
        val secret = "  :#[]\nfixture password  "
        val ss = ShadowsocksBean().endpoint("DIRECT").apply {
            method = "aes-128-gcm"
            password = secret
            plugin = "obfs-local;obfs=http;obfs-host=obfs.example.test"
        }
        val socks = SOCKSBean().endpoint("DIRECT").apply {
            username = "00123"
            password = "false"
        }
        val config = read(GroupYamlExport.build(listOf(ss, socks, SOCKSBean().endpoint("yes"))))
        val proxies = proxies(config)
        val names = listOf("DIRECT (2)", "DIRECT (3)", "yes")
        assertEquals(names, proxies.map { it["name"] })
        assertEquals(secret, proxies[0]["password"])
        assertEquals("ss", proxies[0]["type"])
        assertEquals(mapOf("mode" to "http", "host" to "obfs.example.test"), proxies[0]["plugin-opts"])
        assertEquals("00123", proxies[1]["username"])
        assertEquals("false", proxies[1]["password"])
        assertEquals(names, ((config["proxy-groups"] as List<*>).single() as Map<*, *>)["proxies"])
        assertEquals(listOf("MATCH,Proxy"), config["rules"])
    }

    @Test fun yamlUsesMihomoTransportAndAuthenticationFields() {
        val vmess = VMessBean().endpoint("VMess").apply {
            uuid = fixtureUuid
            alterId = 0
            security = "tls"
            type = "ws"
            sni = "sni.example.test"
            alpn = "h2,http/1.1"
            path = "/socket?ed=512"
            wsMaxEarlyData = 1024
            host = "ws.example.test"
        }
        val vless = VMessBean().endpoint("VLESS").apply {
            uuid = fixtureUuid
            alterId = -1
            security = "tls"
            type = "grpc"
            path = "fixture-service"
            realityPubKey = "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE"
            realityShortId = "0001"
            packetEncoding = 2
        }
        val hy2 = HysteriaBean().endpoint("HY2").apply {
            serverPorts = "443,5000:5010"
            authPayload = "000001"
            obfuscation = "salamander fixture"
            hopInterval = 20
        }
        val trojan = TrojanBean().endpoint("Trojan").apply { password = "fixture#trojan" }
        val http = HttpBean().endpoint("HTTP").apply { username = "user"; password = "fixture#http" }
        val tuic = TuicBean().endpoint("TUIC").apply { uuid = fixtureUuid; token = "fixture#tuic" }
        val anyTls = AnyTLSBean().endpoint("AnyTLS").apply { password = "fixture#anytls"; idleSessionTimeout = "45s" }
        val result = GroupYamlExport.build(listOf(vmess, vless, hy2, trojan, http, tuic, anyTls))
        assertEquals(0, result.omitted)
        val nodes = proxies(read(result))
        assertEquals("sni.example.test", nodes[0]["servername"])
        assertEquals(listOf("h2", "http/1.1"), nodes[0]["alpn"])
        assertEquals(mapOf("path" to "/socket", "headers" to mapOf("Host" to "ws.example.test"),
            "max-early-data" to 1024, "early-data-header-name" to "Sec-WebSocket-Protocol"), nodes[0]["ws-opts"])
        assertEquals(mapOf("grpc-service-name" to "fixture-service"), nodes[1]["grpc-opts"])
        assertEquals("0001", (nodes[1]["reality-opts"] as Map<*, *>)["short-id"])
        assertEquals("chrome", nodes[1]["client-fingerprint"])
        assertEquals("xudp", nodes[1]["packet-encoding"])
        assertEquals("443,5000-5010", nodes[2]["ports"])
        assertEquals("20", nodes[2]["hop-interval"])
        assertEquals("000001", nodes[2]["password"])
        assertEquals("salamander fixture", nodes[2]["obfs-password"])
        assertEquals(listOf("trojan", "http", "tuic", "anytls"), nodes.drop(3).map { it["type"] })
        assertEquals(45, nodes.last()["idle-session-timeout"])
        // Optional parser smoke fixture for local verification with Mihomo -t.
        System.getProperty("group.export.fixture")?.let { java.io.File(it).writeText(checkNotNull(result.document)) }
    }

    @Test fun unsupportedNodesAreCountedAndTheirSecretsAreNeverCopiedIntoPartialYaml() {
        val pinned = AnyTLSBean().endpoint("unsupported").apply {
            certificateSha256 = "fixture-pin"
            password = "fixture-pinned-secret"
        }
        val overridden = HttpBean().endpoint("overridden").apply { customOutboundJson = "{}" }
        val socks4 = SOCKSBean().endpoint("SOCKS 4").apply { protocol = SOCKSBean.PROTOCOL_SOCKS4 }
        val result = GroupYamlExport.build(listOf(SOCKSBean().endpoint("SOCKS 5"), pinned, overridden, socks4))
        assertEquals(3, result.omitted)
        assertFalse(checkNotNull(result.document).contains("fixture-pinned-secret"))
        assertEquals("SOCKS 5", proxies(read(result)).single()["name"])
        assertNull(GroupYamlExport.build(listOf(pinned)).document)
        assertEquals(1, GroupYamlExport.build(listOf(pinned)).omitted)
        assertNull(GroupYamlExport.build(emptyList()).document)
        assertEquals(0, GroupYamlExport.build(emptyList()).omitted)
    }

    @Test fun vlessWithoutPacketEncodingIsOmittedRatherThanChangingUdpBehavior() {
        val vless = VMessBean().endpoint("VLESS").apply {
            alterId = -1
            uuid = "00000000-0000-4000-8000-000000000001"
            packetEncoding = 0
        }
        val result = GroupYamlExport.build(listOf(vless))
        assertEquals(1, result.omitted)
        assertNull(result.document)
    }

    @Test fun templateOnlyContributesSafeLocalSettingsAndTheHostMappingDoesNotLeak() {
        val http = HttpBean().endpoint("Mapped").apply { security = "tls" }
        assertTrue(GroupHostMapping.rewrite(http, mapOf("node.example.test" to listOf("192.0.2.7")), true))
        val result = GroupYamlExport.build(listOf(http), """
            mixed-port: 7891
            ipv6: true
            log-level: warning
            allow-lan: true
            authentication: [user:fixture-template-secret]
            proxy-providers: {sample: {url: 'https://example.test/fixture-template-secret'}}
            rules: [MATCH,DIRECT]
        """.trimIndent())
        val config = read(result)
        assertEquals(7891, config["mixed-port"])
        assertEquals(true, config["ipv6"])
        assertEquals("warning", config["log-level"])
        assertEquals(false, config["allow-lan"])
        assertEquals(listOf("MATCH,Proxy"), config["rules"])
        assertFalse(checkNotNull(result.document).contains("fixture-template-secret"))
        assertEquals("node.example.test", proxies(config).single()["server"])
        assertEquals("192.0.2.7", http.serverAddress)
        assertEquals(7890, read(GroupYamlExport.build(listOf(http), "broken: ["))["mixed-port"])
    }

    private fun read(result: GroupYamlExport.Result): Map<*, *> = Yaml().load(checkNotNull(result.document))

    private fun proxies(config: Map<*, *>): List<Map<*, *>> = (config["proxies"] as List<*>).map { it as Map<*, *> }
}
