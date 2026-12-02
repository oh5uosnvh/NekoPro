package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.ProxyGroup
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
}
