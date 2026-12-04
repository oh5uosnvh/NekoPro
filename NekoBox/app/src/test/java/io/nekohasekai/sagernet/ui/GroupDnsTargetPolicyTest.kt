package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.group.ClashDnsCandidates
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

    @Test fun automaticTargetsRequireAConcreteMatchingPrivateRule() {
        val group = ProxyGroup(id = 6, type = GroupType.SUBSCRIPTION)
        val public = "https://dns.google/dns-query"
        val private = "https://private.example/dns-query"
        fun eligible(host: String, body: String, enabled: Boolean = true, hasNodes: Boolean = true): Boolean {
            val profile = ClashDnsCandidates.parse("proxies: [{server: $host}]\ndns:\n  enable: $enabled\n" + body, listOf(host))
            val detected = GroupDnsTargetPolicy.hasSubscriptionCandidates(profile, hasNodeContext = hasNodes)
            val target = GroupDnsTargetPolicy.Target(group, "", "", hasDnsCandidates = detected)
            return GroupDnsTargetPolicy.hasContent(target, forHosts = false)
        }
        assertFalse(eligible("node.example", "  nameserver: [$public]\n  fallback: [$private]"))
        assertFalse(eligible("node.example", "  nameserver: [$private]\n  proxy-server-nameserver: [$private]"))
        assertFalse(eligible("node.example", "  nameserver-policy: {node.example: '$public'}"))
        assertFalse(eligible("node.example", "  nameserver-policy: {other.example: '$private'}"))
        assertFalse(eligible("sub.node.example", "  nameserver-policy: {node.example: '$private'}"))
        assertTrue(eligible("NODE.EXAMPLE.", "  nameserver-policy: {node.example: '$private'}"))
        assertFalse(eligible("node.example", "  nameserver-policy: {node.example: '$private'}", enabled = false))
        assertFalse(eligible("node.example", "  nameserver-policy: {node.example: '$private'}", hasNodes = false))

        val suffix = "  nameserver-policy: {'+.node.example': '$private', skip.node.example: '$public'}"
        assertTrue(eligible("node.example", suffix))
        assertTrue(eligible("one.two.node.example", suffix))
        assertFalse(eligible("skip.node.example", suffix))
        assertFalse(eligible("notnode.example", suffix))
        val wildcard = "  proxy-server-nameserver-policy: {'*.node.example': '$private'}"
        assertTrue(eligible("one.node.example", wildcard))
        assertFalse(eligible("node.example", wildcard))
        assertFalse(eligible("two.one.node.example", wildcard))
    }
}
