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

    @Test fun pickerRequiresRealYamlEvenWhenLinksHavePersistedOverrides() {
        val group = ProxyGroup(id = 1, type = GroupType.SUBSCRIPTION,
            dohOverride = "https://private.example/dns-query", hostsOverride = "node.example: 192.0.2.1",
            importedDnsYaml = policy, importedHostsYaml = "node.example: 192.0.2.2")
        for (snapshot in listOf(null, StoredSubscriptionConfig(1, links, "", 1),
            StoredSubscriptionConfig(1, links, "", 1, editorYaml = policy),
            StoredSubscriptionConfig(1, policy, "", 1),
        )) {
            assertFalse(GroupDnsTargetPolicy.canPick(group, LocalGroupDnsSource.fromSnapshot(snapshot)))
        }
        val retained = requireNotNull(LocalGroupDnsSource.fromSnapshot(
            StoredSubscriptionConfig(1, links, "", 1, editorYaml = policy + proxies),
        ))
        assertEquals(policy + proxies, retained.text)
        assertTrue(GroupDnsTargetPolicy.canPick(group, retained))
        assertFalse(GroupDnsTargetPolicy.canPick(group.copy(type = -999), retained))
    }

    @Test fun yamlRemainsEligibleWithNoCandidatesAndDetectionUsesOnlyNameserverPolicy() {
        val group = ProxyGroup(id = 2)
        for (header in listOf("", "dns: {nameserver: [https://dns.example/dns-query]}\n",
            "dns: {proxy-server-nameserver-policy: {node.example: tcp://192.0.2.53}}\n",
            "dns: {enable: false, nameserver-policy: {node.example: tcp://192.0.2.53}}\n",
        )) {
            val source = requireNotNull(LocalGroupDnsSource.parse(header + proxies))
            assertTrue(GroupDnsTargetPolicy.canPick(group, source))
            assertNull(source.dnsCandidates())
        }
        val source = requireNotNull(LocalGroupDnsSource.parse(policy + proxies))
        assertTrue(GroupDnsTargetPolicy.canPick(group, source))
        assertEquals(mapOf("node.example" to listOf("tcp://192.0.2.53")), source.dnsCandidates()?.privatePolicy?.rules)
    }

    @Test fun providerOnlyAndSourceFallbackDoNotNeedInlineNodes() {
        val provider = "proxy-providers: {fixture: {type: file, path: fixture.yaml}}\n"
        val source = requireNotNull(LocalGroupDnsSource.fromSnapshot(
            StoredSubscriptionConfig(1, provider, "", 1, editorYaml = policy),
        ))
        assertEquals(provider, source.text)
        assertTrue(source.inlineNodes.isEmpty())
        assertTrue(GroupDnsTargetPolicy.canPick(ProxyGroup(id = 1), source))
        assertNull(source.dnsCandidates())
    }
}
