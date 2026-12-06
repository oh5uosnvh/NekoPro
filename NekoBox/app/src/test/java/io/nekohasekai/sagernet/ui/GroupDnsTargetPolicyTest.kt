package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.group.StoredSubscriptionConfig
import org.junit.Assert.*
import org.junit.Test

class GroupDnsTargetPolicyTest {
    private val links = "socks5://node.example:1080#Fixture\n"
    private val proxies = "proxies: [{type: socks5, name: Fixture, server: node.example, port: 1080}]\n"
    private val policy = "dns: {nameserver-policy: {node.example: tcp://192.0.2.53}}\n"

    @Test fun onlyManualOverridesMakeLinkOnlyGroupsDiscoverable() {
        val group = ProxyGroup(id = 1, type = GroupType.SUBSCRIPTION,
            dohOverride = "https://private.example/dns-query", hostsOverride = "node.example: 192.0.2.1",
            importedDnsYaml = policy, importedHostsYaml = "node.example: 192.0.2.2")
        for (snapshot in listOf(null, StoredSubscriptionConfig(1, links, "", 1),
            StoredSubscriptionConfig(1, links, "", 1, editorYaml = policy),
            StoredSubscriptionConfig(1, policy, "", 1),
        )) {
            val source = LocalGroupDnsSource.fromSnapshot(snapshot)
            assertNull(source)
            assertTrue(GroupDnsTargetPolicy.canPick(group, source?.dnsCandidates(), false))
            assertFalse(GroupDnsTargetPolicy.canPick(group.copy(dohOverride = null, hostsOverride = null), null, false))
        }
        val retained = requireNotNull(LocalGroupDnsSource.fromSnapshot(
            StoredSubscriptionConfig(1, links, "", 1, editorYaml = policy + proxies),
        ))
        assertEquals(policy + proxies, retained.text)
        assertTrue(GroupDnsTargetPolicy.canPick(group, retained.dnsCandidates(), false))
        assertFalse(GroupDnsTargetPolicy.canPick(group.copy(type = -999), retained.dnsCandidates(), true))
    }

    @Test fun genericResolversDoNotQualifyButMatchingTcpSuffixDoes() {
        val group = ProxyGroup(id = 2)
        for (header in listOf("", "dns: {enable: false, nameserver-policy: {node.example: tcp://192.0.2.53}}\n",
            "dns: {nameserver: [https://doh.pub/dns-query], fallback: [tls://1.1.1.1:853], default-nameserver: [119.29.29.29]}\n",
            "dns: {nameserver-policy: {unrelated.example: tcp://192.0.2.53}}\n",
            "dns: {nameserver-policy: {node.example: system}}\n")) {
            val source = requireNotNull(LocalGroupDnsSource.parse(header + proxies))
            assertFalse(GroupDnsTargetPolicy.canPick(group, source.dnsCandidates(), false))
            assertTrue(GroupDnsTargetPolicy.canPick(group, source.dnsCandidates(), true))
        }
        val suffix = "dns: {nameserver-policy: {'+.v51124-5.qpon': 'tcp://resolver.example:8080'}}\n"
        val source = requireNotNull(LocalGroupDnsSource.parse(proxies.replace("node.example", "node.v51124-5.qpon") + suffix))
        val candidates = requireNotNull(source.dnsCandidates())
        assertTrue(GroupDnsTargetPolicy.canPick(group, candidates, false))
        val selected = LocalDnsRowSelection(candidates, "", suggestDefaults = true).editorText()
        assertEquals(mapOf("+.v51124-5.qpon" to listOf("tcp://resolver.example:8080")), io.nekohasekai.sagernet.group.GroupDnsPolicy.parse(selected).rules)
    }

    @Test fun providerOnlyAndSourceFallbackDoNotNeedInlineNodes() {
        val provider = "proxy-providers: {fixture: {type: file, path: fixture.yaml}}\n"
        val source = requireNotNull(LocalGroupDnsSource.fromSnapshot(
            StoredSubscriptionConfig(1, provider, "", 1, editorYaml = policy),
        ))
        assertEquals(provider, source.text)
        assertTrue(source.inlineNodes.isEmpty())
        assertFalse(GroupDnsTargetPolicy.canPick(ProxyGroup(id = 1), source.dnsCandidates(), false))
        assertNull(source.dnsCandidates())
    }

    @Test fun hostsMustApplyToNodeAndBeEnabledInTheSource() {
        val hosts = "hosts: {'+.example': 192.0.2.8}\n"
        val source = requireNotNull(LocalGroupDnsSource.parse(proxies + hosts))
        assertTrue(source.matchingHosts { source.inlineNodes })
        assertFalse(source.matchingHosts { listOf("notexample", "example.test") })
        assertFalse(requireNotNull(LocalGroupDnsSource.parse(proxies + hosts + "dns: {use-hosts: false}\n"))
            .matchingHosts { listOf("node.example") })
        assertNull(source.matchingDnsPolicy { error("Do not query nodes when there is no policy") })
    }

    @Test fun managerMakesTheRestOfDnsReadOnlyEvenWithValidPolicy() {
        val yaml = """
            dns:
              nameserver-policy: {node.example: tcp://192.0.2.53}
              proxy-server-nameserver: [https://dns.google/dns-query]
              default-nameserver: [1.1.1.1]
        """.trimIndent() + "\n"
        val source = requireNotNull(LocalGroupDnsSource.parse(proxies + yaml))
        val profile = requireNotNull(source.managerDnsCandidates(source.inlineNodes))
        assertEquals(3, profile.rows.size)
        assertEquals(listOf("tcp://192.0.2.53"), profile.rows.mapNotNull { it.selectable })
        val draft = LocalDnsRowSelection(profile, "", suggestDefaults = true).editorText()
        assertFalse(draft.contains("1.1.1.1"))
        assertFalse(draft.contains("dns.google"))
    }
}
