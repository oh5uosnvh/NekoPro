package io.nekohasekai.sagernet.ui

import org.junit.Assert.*
import org.junit.Test

class LocalGroupDnsSourceTest {
    @Test fun fullEditorDoesNotTreatLegacyDnsFragmentsAsDocuments() {
        val hosts = "hosts: {node.example: 192.0.2.1}"
        val dns = "dns: {nameserver: [https://private.example/dns-query]}"
        val surge = "[General]\ndoh-server = https://private.example/dns-query"
        listOf(hosts, dns, "# cached excerpt\n$dns\n$hosts", surge, """{"dns":{"servers":[]}}""").forEach {
            assertTrue(GroupConfigSource.isDnsFragment(it))
        }
        listOf("proxies: [{server: node.example}]\n$hosts", """{"outbounds":[],"dns":{"servers":[]}}""",
            "$surge\n[Proxy]\nNode = socks5, node.example, 1080", "socks5://node.example:1080#node", "",
        ).forEach { assertFalse(GroupConfigSource.isDnsFragment(it)) }
    }

    @Test fun onlyClashYamlDocumentsQualify() {
        listOf(
            null,
            "https://example.test/subscribe",
            "socks5://node.example:1080#node\n# https://private.example/dns-query",
            "[General]\ndoh-server = https://private.example/dns-query",
            """{"proxies":[{"server":"node.example"}],"hosts":{"node.example":"192.0.2.1"}}""",
            """{"outbounds":[],"dns":{"servers":["https://private.example/dns-query"]}}""",
            "hosts: {node.example: 192.0.2.1}",
            "proxies: []\nhosts: {node.example: 192.0.2.1}",
            "proxies: [\nhosts: {node.example: 192.0.2.1}",
        ).forEach { assertNull(LocalGroupDnsSource.parse(it)) }
        assertNotNull(LocalGroupDnsSource.parse("{proxies: [{server: node.example}], hosts: {node.example: 192.0.2.1}}"))
        assertNotNull(LocalGroupDnsSource.parse("\uFEFF# comment\n---\nproxies: [{server: node.example}]"))
    }

    @Test fun onlyMatchingPrivateDnsOrNodeHostsQualify() {
        val source = requireNotNull(LocalGroupDnsSource.parse("""
            proxies:
              - {name: node, type: socks5, server: node.example, port: 1080}
            dns:
              enable: true
              nameserver: [https://dns.google/dns-query]
              nameserver-policy:
                node.example: https://private.example/dns-query
            hosts:
              node.example: 192.0.2.1
              unrelated.example: 192.0.2.2
        """.trimIndent()))
        val nodes = listOf("node.example")
        val unrelated = listOf("other.example")
        assertEquals(nodes, source.inlineNodes)
        assertTrue(source.hasMatchingSettings(nodes, unrelated))
        assertTrue(source.hasMatchingSettings(unrelated, nodes))
        assertFalse(source.hasMatchingSettings(unrelated, unrelated))
        assertEquals(listOf("https://private.example/dns-query"), source.doh(nodes).auto)
        assertEquals(mapOf("node.example" to listOf("192.0.2.1")), source.hosts(nodes))
    }

    @Test fun providerUrlsAndCommentsCannotBecomeDnsCandidates() {
        val source = requireNotNull(LocalGroupDnsSource.parse("""
            proxy-providers:
              local-fixture:
                type: http
                url: https://private.example/dns-query
                # https://private.example/dns-query
        """.trimIndent()))
        assertTrue(source.doh(listOf("node.example")).rows.isEmpty())
        assertFalse(source.hasMatchingSettings(listOf("node.example"), listOf("node.example")))
    }
}
