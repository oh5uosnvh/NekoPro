package io.nekohasekai.sagernet.fmt

import com.google.gson.JsonParser
import io.nekohasekai.sagernet.IPv6Mode
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.database.*
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import org.junit.Assert.*
import org.junit.Test

/** Complete production builder fixtures, not a separately reimplemented rule generator. */
class RemoteRouteConfigTest {
    private class Environment(val group: ProxyGroup, val routeRules: List<RuleEntity>) : ConfigBuildEnvironment {
        override fun group(id: Long): ProxyGroup? = group.takeIf { it.id == id }
        override fun profiles(ids: List<Long>): List<ProxyEntity> = emptyList()
        override fun profile(id: Long): ProxyEntity? = null
        override fun groupProfiles(id: Long): List<ProxyEntity> = emptyList()
        override fun rules(): List<RuleEntity> = routeRules
        override fun domainStrategy(tag: String) = ""
        override val routeMode = 0
        override val serviceMode = Key.MODE_VPN
        override val allowAccess = false
        override val remoteDns = "https://resolver.example/dns-query"
        override val directDns = "192.0.2.53"
        override val enableDnsRouting = true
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


    private fun build(rules: List<RuleEntity>, label: String): com.google.gson.JsonObject {
        val group = ProxyGroup(id = 31, hostsOverride = "node.example: 192.0.2.8")
        val bean = TrojanBean().apply {
            name = "routes-fixture"; serverAddress = "node.example"; serverPort = 443
            password = "fixture-only"; security = "tls"; type = "ws"; initializeDefaultValues()
        }
        val result = buildConfig(ProxyEntity(id = 77, groupId = group.id).putBean(bean),
            false, false, Environment(group, rules))
        val dir = System.getProperty("NEKOPRO_FIXTURE_DIR") ?: System.getenv("NEKOPRO_FIXTURE_DIR")
        if (!dir.isNullOrBlank()) java.io.File(dir).apply { mkdirs() }.resolve("remote-route-$label.json").writeText(result.config)
        return JsonParser.parseString(result.config).asJsonObject
    }

    @Test fun emptySubscriptionDoesNotEmitCatchAllRouteOrDnsRule() {
        assertEquals(build(emptyList(), "empty-baseline"),
            build(listOf(RuleEntity(builtinKey = "remote_google", enabled = true, outbound = -2)), "empty-cache"))
    }

    @Test fun parsedDomainAndIpAreOrAlternativesWithModernRejectAndDnsActions() {
        val parsed = RemoteRuleParser.parse("payload: ['DOMAIN-SUFFIX,fixture.example', 'IP-CIDR,192.0.2.0/24']")
        for (outbound in listOf(0L, -1L, -2L, 77L)) {
            val root = build(listOf(RuleEntity(builtinKey = "remote_google", cachedRuleCount = parsed.count,
                domains = parsed.domains.joinToString("\n"), ip = parsed.ips.joinToString("\n"),
                enabled = true, outbound = outbound)), "action-$outbound")
            val rules = root.getAsJsonObject("route").getAsJsonArray("rules").map { it.asJsonObject }
                .filter { it.toString().contains("fixture.example") || it.toString().contains("192.0.2.0/24") }
            assertEquals(2, rules.size)
            assertFalse(rules.any { it.has("domain_suffix") && it.has("ip_cidr") })
            rules.forEach {
                if (outbound == -2L) { assertEquals("reject", it["action"].asString); assertFalse(it.has("outbound")) }
                else assertEquals(if (outbound == -1L) "bypass" else "proxy", it["outbound"].asString)
            }
            val json = root.toString()
            assertFalse(json.contains("Google.yaml")); assertFalse(json.contains("\"type\":\"block\""))
            val proxy = root.getAsJsonArray("outbounds").map { it.asJsonObject }.single { it["tag"]?.asString == "proxy" }
            assertEquals("192.0.2.8", proxy["server"].asString) // Existing group-host policy survives.
            if (outbound == -2L) {
                val dns = root.getAsJsonObject("dns").getAsJsonArray("rules").map { it.asJsonObject }
                    .single { it.toString().contains("fixture.example") }
                assertEquals("predefined", dns["action"].asString)
                assertEquals("NOERROR", dns["rcode"].asString)
            }
        }
    }

    @Test fun userRulesKeepTheirOriginalAndSemantics() {
        val root = build(listOf(RuleEntity(domains = "full:user.example", ip = "192.0.2.0/24", outbound = -1, enabled = true)), "custom-and")
        val rule = root.getAsJsonObject("route").getAsJsonArray("rules").map { it.asJsonObject }
            .single { it.toString().contains("user.example") }
        assertTrue(rule.has("domain")); assertTrue(rule.has("ip_cidr"))
    }
}
