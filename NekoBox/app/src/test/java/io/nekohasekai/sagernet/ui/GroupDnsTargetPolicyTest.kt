package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SubscriptionBean
import io.nekohasekai.sagernet.group.ClashDnsCandidates
import org.junit.Assert.*
import org.junit.Test

class GroupDnsTargetPolicyTest {
    @Test fun shortcutTargetsConfiguredBasicAndSubscriptionGroupsInDisplayOrder() {
        val empty = GroupDnsTargetPolicy.Target(ProxyGroup(id = 1), " \n", "hosts: { }\n")
        val hosts = GroupDnsTargetPolicy.Target(ProxyGroup(id = 2), "", "node.example: 192.0.2.1")
        val doh = GroupDnsTargetPolicy.Target(
            ProxyGroup(id = 3, type = GroupType.SUBSCRIPTION, dohEnabled = false),
            "https://dns.example/dns-query", "",
        )
        val unsupported = GroupDnsTargetPolicy.Target(ProxyGroup(id = 4, type = -999), doh.doh, hosts.hosts)
        assertFalse(GroupDnsTargetPolicy.hasContent(empty))
        assertFalse(GroupDnsTargetPolicy.hasContent(unsupported))
        assertTrue(GroupDnsTargetPolicy.hasContent(hosts))
        assertTrue(GroupDnsTargetPolicy.hasContent(doh))
        assertEquals(listOf(hosts, doh), GroupDnsTargetPolicy.candidates(listOf(empty, hosts, unsupported, doh)))
        assertTrue(GroupDnsTargetPolicy.candidates(emptyList()).isEmpty())
    }

    @Test fun subscriptionLinkAloneIsNotATargetButUsableCachedCandidatesAre() {
        val group = ProxyGroup(id = 5, type = GroupType.SUBSCRIPTION, subscription = SubscriptionBean().apply {
            link = "https://fixture.example/subscription"
        })
        val empty = GroupDnsTargetPolicy.Target(group, "", "")
        assertFalse(GroupDnsTargetPolicy.hasContent(empty))
        val nodes = listOf("node.example")
        val text = "proxies: [{server: node.example}]\ndns:\n  enable: true\n"
        val resolver = "https://doh.pub/dns-query"
        fun hasCandidates(body: String) = GroupDnsTargetPolicy.hasSubscriptionCandidates(
            ClashDnsCandidates.parse(text + body, nodes), hasNodeContext = true,
        )
        assertFalse(hasCandidates("  default-nameserver: [1.1.1.1]\n  fallback: [$resolver]"))
        assertFalse(hasCandidates("  nameserver: [system]\n  nameserver-policy: {other.example: '$resolver'}"))
        assertTrue(hasCandidates("  nameserver: [$resolver]"))
        assertFalse(GroupDnsTargetPolicy.hasSubscriptionCandidates(
            ClashDnsCandidates.parse(text.replace("enable: true", "enable: false") + "  nameserver: [$resolver]", nodes),
            hasNodeContext = true,
        ))
        val cached = GroupDnsTargetPolicy.Target(group, "", "", hasCandidates =
            hasCandidates("  nameserver-policy: {node.example: '$resolver'}"))
        assertTrue(GroupDnsTargetPolicy.hasContent(cached))
        assertEquals(listOf(cached), GroupDnsTargetPolicy.candidates(listOf(empty, cached)))
    }
}
