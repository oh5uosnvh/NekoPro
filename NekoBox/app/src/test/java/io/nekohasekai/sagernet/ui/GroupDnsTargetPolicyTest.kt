package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.group.LocalDnsHeader
import org.junit.Assert.*
import org.junit.Test

class GroupDnsTargetPolicyTest {
    @Test fun pickerFiltersByOwnContentAndPreservesDisplayOrder() {
        val empty = GroupDnsTargetPolicy.Target(ProxyGroup(id = 1), " \n", "hosts: { }\n")
        val hosts = GroupDnsTargetPolicy.Target(ProxyGroup(id = 2), "", "node.example: 192.0.2.1", hasMatchingHosts = true)
        val doh = GroupDnsTargetPolicy.Target(
            ProxyGroup(id = 3, type = GroupType.SUBSCRIPTION, dohEnabled = false),
            "node.example: https://private.example/dns-query", "",
        )
        val unrelatedHosts = GroupDnsTargetPolicy.Target(ProxyGroup(id = 4), "", hosts.hosts)
        val unsupported = GroupDnsTargetPolicy.Target(ProxyGroup(id = 5, type = -999), doh.doh, hosts.hosts,
            hasMatchingHosts = true)
        val targets = listOf(empty, hosts, unsupported, unrelatedHosts, doh)
        assertEquals(listOf(hosts, doh), targets.filter { GroupDnsTargetPolicy.hasContent(it) })
        assertEquals(listOf(hosts), targets.filter { GroupDnsTargetPolicy.hasContent(it, forHosts = true) })
        assertEquals(listOf(doh), targets.filter { GroupDnsTargetPolicy.hasContent(it, forHosts = false) })
        fun hasSaved(text: String) = GroupDnsTargetPolicy.hasContent(GroupDnsTargetPolicy.Target(doh.group, text, ""))
        assertFalse(hasSaved("{}"))
        assertFalse(hasSaved("node.example: {}"))
        assertTrue(hasSaved("https://private.example/dns-query"))
    }

    @Test fun explicitLocalDnsTargetsDoNotRequireNodeContextOrPrivateProviders() {
        val group = ProxyGroup(id = 6, type = GroupType.SUBSCRIPTION)
        fun eligible(body: String, enabled: Boolean = true): Boolean {
            val profile = LocalDnsHeader.inspect("dns:\n  enable: $enabled\n$body\nproxies: []").localDnsCandidates()
            val target = GroupDnsTargetPolicy.Target(group, "", "", hasDnsCandidates = profile != null)
            return GroupDnsTargetPolicy.hasContent(target, forHosts = false)
        }
        assertFalse(eligible("  nameserver: [https://dns.google/dns-query]"))
        assertFalse(eligible("  proxy-server-nameserver-policy: {example.test: tcp://192.0.2.53}"))
        assertFalse(eligible("  proxy-server-nameserver: [https://dns.google/dns-query]"))
        assertTrue(eligible("  nameserver-policy: {other.example: tcp://192.0.2.53}"))
        assertFalse(eligible("  nameserver-policy: {other.example: tcp://192.0.2.53}", enabled = false))
    }
}
