package io.nekohasekai.sagernet.fmt

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.nekohasekai.sagernet.IPv6Mode
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import org.junit.Assert.*
import org.junit.Test

/** Executes the complete production builder, including inbounds/route/custom merges.
 * CI emits these alongside existing fixtures for the production-registry core decoder.
 */
class GroupHostsConfigTest {
    private class Environment(val group: ProxyGroup) : ConfigBuildEnvironment {
        override fun group(id: Long): ProxyGroup? = group.takeIf { it.id == id }
        override fun profiles(ids: List<Long>): List<ProxyEntity> = emptyList()
        override fun profile(id: Long): ProxyEntity? = null
        override fun groupProfiles(id: Long): List<ProxyEntity> = emptyList()
        override fun rules(): List<RuleEntity> = emptyList()
        override fun domainStrategy(tag: String) = ""
        override val routeMode = 1
        override val serviceMode = Key.MODE_VPN
        override val allowAccess = false
        override val remoteDns = "https://resolver.example/dns-query"
        override val directDns = "192.0.2.53"
        override val enableDnsRouting = false
        override val enableFakeDns = true
        override val trafficSniffing = 0
        override val ipv6Mode = IPv6Mode.ENABLE
        override val enableClashAPI = false
        override val enableCacheFile = true
        override val dashboardPanel = "metacubexd"
        override val logLevel = 1
        override val tunImplementation = 0
        override val mtu = 1500
        override val mixedPort = 1080
        override val resolveDestination = false
        override val bypassLanInCore = false
        override val globalCustomConfig = ""
        override val globalAllowInsecure = false
    }

    private fun bean() = TrojanBean().apply {
        name = "hosts-fixture"
        serverAddress = "node.example"
        serverPort = 443
        password = "fixture-only"
        security = "tls"
        type = "ws"
        initializeDefaultValues()
    }

    private fun build(group: ProxyGroup, bean: TrojanBean, test: Boolean, export: Boolean = false): JsonObject {
        val result = buildConfig(ProxyEntity(id = 77, groupId = group.id).putBean(bean), test, export, Environment(group))
        val root = JsonParser.parseString(result.config).asJsonObject
        assertTrue(root.has("dns")); assertTrue(root.has("route")); assertTrue(root.has("inbounds"))
        if (!test) assertTrue(root.getAsJsonArray("inbounds").any { it.asJsonObject["type"].asString == "tun" })
        val directory = System.getProperty("NEKOPRO_FIXTURE_DIR") ?: System.getenv("NEKOPRO_FIXTURE_DIR")
        if (!directory.isNullOrBlank()) {
            val dir = java.io.File(directory).apply { mkdirs() }
            val mode = if (test) "test" else if (export) "export" else "connection"
            java.io.File(dir, "group-hosts-${group.id}-${group.applyHosts}-$mode.json").writeText(result.config)
        }
        return root
    }
    private fun outbound(root: JsonObject) = root.getAsJsonArray("outbounds").map { it.asJsonObject }
        .single { it["tag"]?.asString == "proxy" }

    @Test fun mappingAndRestoreWorkInConnectionAndTestWithoutMutatingIdentity() {
        for (test in listOf(false, true)) for (apply in listOf(true, false)) {
            val group = ProxyGroup(id = 31, hostsOverride = "node.example: alias.example\nalias.example: 192.0.2.9", applyHosts = apply)
            val original = bean()
            if (apply) io.nekohasekai.sagernet.group.GroupHostMapping.rewrite(original,
                io.nekohasekai.sagernet.group.GroupHosts.parseHosts(group.hostsOverride), true)
            val root = build(group, original, test)
            val out = outbound(root)
            assertEquals("node.example", out["server"].asString)
            assertEquals("dns-group-31", out["domain_resolver"].asString)
            val policy = root.getAsJsonObject("dns").getAsJsonArray("servers").single {
                it.asJsonObject["tag"].asString == "dns-group-31"
            }.asJsonObject.getAsJsonObject("hosts")
            assertEquals("alias.example", policy.getAsJsonArray("node.example")[0].asString)
            assertEquals("192.0.2.9", policy.getAsJsonArray("alias.example")[0].asString)
            assertEquals(if (apply) "192.0.2.9" else "node.example", original.serverAddress)
            assertEquals("", original.sni)
            assertEquals("", original.host)
            assertTrue(root.getAsJsonObject("dns").getAsJsonArray("servers").any { it.asJsonObject["type"].asString == "neko-policy" })
        }
    }

    @Test fun multipleAddressesRemainInResolverAndPrivateDohKeepsOrderedBackups() {
        for (test in listOf(false, true)) {
            val group = ProxyGroup(id = 32, hostsOverride = "node.example: [192.0.2.9, '2001:db8::9']",
                outboundDns = "https://private-a.example/dns-query\nhttps://private-b.example/dns-query")
            val root = build(group, bean(), test)
            assertEquals("node.example", outbound(root)["server"].asString)
            val servers = root.getAsJsonObject("dns").getAsJsonArray("servers").map { it.asJsonObject }
            val hosts = servers.single { it["tag"].asString == "dns-group-32" }.getAsJsonObject("hosts")
            assertEquals(2, hosts.getAsJsonArray("node.example").size())
            val fallback = servers.single { it["tag"].asString == "dns-group-32-upstream" }
            assertEquals("fallback", fallback["type"].asString)
            assertEquals(listOf("dns-group-32-1", "dns-group-32-2"), fallback.getAsJsonArray("servers").map { it.asString })
        }
    }

    @Test fun publicJsonExportDoesNotContainPrivateHostsOrMappedAddresses() {
        val group = ProxyGroup(id = 33, hostsOverride = "node.example: 192.0.2.99\nprivate.internal: 192.0.2.100")
        val root = build(group, bean(), false, true)
        assertEquals("node.example", outbound(root)["server"].asString)
        assertFalse(root.toString().contains("192.0.2.99"))
        assertFalse(root.toString().contains("private.internal"))
        assertFalse(root.toString().contains("neko-policy"))
    }
}
