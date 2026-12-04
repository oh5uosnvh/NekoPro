package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.group.ClashDnsCandidates.Category
import io.nekohasekai.sagernet.group.ClashDnsCandidates.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClashDnsCandidatesTest {
    @Test fun laterFullYamlWinsOverNodesOnlyAndUnrelatedDnsButRelevantHostsAloneQualify() {
        val nodes = listOf("entry.example")
        val stub = "proxies: [{type: socks5, server: entry.example, port: 1080}]\n"
        val generic = stub + "dns: {enable: true, nameserver: [https://dns.google/dns-query]}\n"
        val unrelated = generic + "hosts: {other.example: 192.0.2.3}"
        val full = generic + "hosts: {entry.example: 192.0.2.4}"
        assertEquals(listOf(false, false, false, true), listOf(stub, generic, unrelated, full).map {
            ClashDnsCandidates.snapshotPolicy(it, nodes).preferred
        })
        assertTrue(ClashDnsCandidates.snapshotPolicy(full, nodes).auto.isEmpty())
        val scoped = stub + "dns: {enable: true, nameserver-policy: {entry.example: 'https://resolver.example/dns-query'}}"
        assertTrue(ClashDnsCandidates.snapshotPolicy(scoped, nodes).preferred)
        assertEquals(listOf("https://resolver.example/dns-query"), ClashDnsCandidates.snapshotPolicy(scoped, nodes).auto)
    }

    private fun profile(dns: String) = ClashDnsCandidates.parse(
        "proxies: [{name: entry, type: socks5, server: entry.example, port: 1080}]\ndns:\n" +
            dns.trimIndent().prependIndent("  "),
    )

    @Test
    fun allResolverCategoriesArePresentedWithoutImportingPoliciesOrHosts() {
        val result = profile("""
            nameserver: [192.0.2.11, https://one.example/dns-query]
            fallback: ['quic://two.example']
            direct-nameserver: ['tls://three.example']
            default-nameserver: [198.51.100.8]
            nameserver-policy:
              '+.sample.example': https://four.example/dns-query
            proxy-server-nameserver-policy:
              '+.proxy.example': [https://five.example/dns-query, system]
            hosts: {entry.example: 192.0.2.1}
        """)
        assertTrue(result.hasDns)
        assertEquals(emptyList<String>(), result.auto)
        assertEquals(
            listOf(Category.NODE_POLICY, Category.NODE_POLICY, Category.DEFAULT, Category.DEFAULT,
                Category.POLICY, Category.FALLBACK, Category.DIRECT, Category.BOOTSTRAP),
            result.rows.map { it.category },
        )
        assertEquals("+.proxy.example", result.rows.first().policy)
        assertEquals("https://five.example/dns-query", result.rows.first().selectable)
        assertEquals(Status.LOCAL, result.rows[1].status)
    }

    @Test
    fun aSelfListenerNeedsAnExplicitMatchingPolicyNotPrivateLookingDefaults() {
        val path = "/dns-query/aaaaaaaa-1111-bbbb-2222-cccccccccccc"
        val endpoint = "https://mirror-a.example:44443$path"
        val other = "https://mirror-b.example$path"
        fun create(self: String, bind: String, extra: String = "", servers: String = "$endpoint, $other") =
            profile("enable: true\nlisten: '$bind'\nproxy-server-nameserver: ['$self']\n" +
                "nameserver: [https://public.example/dns-query]\nnameserver-policy:\n  entry.example: [$servers]\n$extra")
        assertEquals(listOf(endpoint, other), create("tcp://127.0.0.1:7874", "0.0.0.0:7874").auto)
        assertEquals(listOf(endpoint, other), create("udp://[::1]:7874", "[::]:7874").auto)
        assertEquals(Status.SELF_REFERENCE, create("tcp://127.0.0.1:7874", "127.0.0.1:7874").rows.first().status)
        for ((pointer, bind) in listOf(
            "udp://127.0.0.1:7874" to "0.0.0.0:53",
            "udp://127.0.0.1:7874" to "127.0.0.2:7874",
            "udp://127.0.0.1:7874" to "192.0.2.2:7874",
            "udp://[::1]:7874" to "0.0.0.0:7874",
            "udp://0.0.0.0:7874" to "0.0.0.0:7874",
            "tls://127.0.0.1:7874" to "127.0.0.1:7874",
        )) assertTrue(create(pointer, bind).auto.isEmpty())
        for (servers in listOf(
            "https://dns.google/dns-query, https://cloudflare-dns.com/dns-query",
            "https://dns.pub/dns-query",
            "https://dns.alidns.com/dns-query",
            "$endpoint, https://dns.google/dns-query",
            "$endpoint, {malformed: true}",
            "$endpoint, 'https://mirror-b.example$path#PROXY'",
        )) assertTrue(create("udp://127.0.0.1:7874", ":7874", servers = servers).auto.isEmpty())
        assertTrue(profile("enable: true\nlisten: ':7874'\nproxy-server-nameserver: ['udp://127.0.0.1:7874']\nnameserver: [$endpoint, $other]").auto.isEmpty())
        assertTrue(create("udp://127.0.0.1:7874", ":7874", "respect-rules: true").auto.isEmpty())
        assertTrue(profile("listen: ':7874'\nproxy-server-nameserver: ['udp://127.0.0.1:7874']\nnameserver: [$endpoint, $other]").auto.isEmpty())
    }

    @Test fun interactiveInspectionDoesNotRescanUnsupportedStructuredRowsOutOfContext() {
        val result = ClashDnsCandidates.parseOrScanInteractive("""
            proxies: [{server: entry.example}]
            dns:
              enable: true
              proxy-server-nameserver: ['https://resolver.example/dns-query#PROXY']
              # https://unrelated.example/dns-query
        """.trimIndent())
        assertEquals(listOf(Status.UNSAFE), result.rows.map { it.status })
        assertTrue(result.auto.isEmpty())
    }

    @Test
    fun onlyTheEffectivePolicyForEveryAcceptedDomainCanFillDoh() {
        val doh = "https://resolver.example/dns-query"
        val base = "proxies: [{server: edge.nodes.example}, {server: second.nodes.example}]\ndns:\n"
        fun parse(dns: String, nodes: List<String>? = null) = ClashDnsCandidates.parse(base +
            (if (dns.startsWith("enable:")) "" else "  enable: true\n") + dns.trimIndent().prependIndent("  "), nodes)
        assertEquals(listOf(doh), parse("""
            proxy-server-nameserver: [https://dns.google/dns-query]
            proxy-server-nameserver-policy:
              '+.nodes.example': $doh
              unrelated.example: https://dns.google/dns-query
        """).auto)
        assertEquals(listOf(doh), parse("""
            nameserver-policy:
              '+.nodes.example': $doh
        """, listOf("EDGE.NODES.EXAMPLE.", "192.0.2.8")).auto)
        for (dns in listOf(
            "proxy-server-nameserver: [$doh]",
            "default-nameserver: [$doh]",
            "fallback: [$doh]",
            "nameserver: [$doh]",
            "nameserver-policy: {unrelated.example: $doh}",
            "nameserver-policy: {edge.nodes.example: $doh}",
            "nameserver-policy: {'+.nodes.example': $doh, edge.nodes.example: https://other.example/dns-query}",
            "nameserver-policy: {'+.nodes.example': $doh, edge.nodes.example: https://1.1.1.1/dns-query}",
            "nameserver-policy: {'+.nodes.example': https://127.0.0.1/dns-query}",
            "nameserver-policy: {'+.nodes.example': https://dns.google/dns-query}",
            "nameserver-policy: {'*': $doh}",
            "enable: false\nnameserver-policy: {'+.nodes.example': $doh}",
            "proxy-server-nameserver: [system]\nnameserver-policy: {'+.nodes.example': $doh}",
            "proxy-server-nameserver: ['udp://127.0.0.1:7874']\nnameserver-policy: {'+.nodes.example': $doh}",
        )) assertTrue(parse(dns).auto.isEmpty())
        assertTrue(parse("nameserver-policy: {'+.nodes.example': $doh}", listOf("outside.example")).auto.isEmpty())
        assertTrue(parse("nameserver-policy: {'+.nodes.example': $doh}", emptyList()).auto.isEmpty())
        assertTrue(ClashDnsCandidates.parse(base + "  nameserver-policy: {'+.nodes.example': $doh}").auto.isEmpty())
    }

    @Test
    fun unsafeAndUnsupportedCandidatesCannotBeSelected() {
        val result = profile("""
            nameserver:
              - https://good.example/dns-query
              - 'https://unsafe.example/dns-query#PROXY'
              - 'https://creds@unsafe.example/dns-query'
              - 'https://unsafe.example/dns-query?secret=x'
              - 'https://[::ffff:127.0.0.1]/dns-query'
              - 'https://router.local/dns-query'
              - 'tls://10.0.0.20'
              - 'tcp://0177.0.0.1'
              - https://missing-path.example
              - dhcp://eth0
              - http://unsupported.example/dns-query
              - [nested-list]
        """)
        assertEquals(listOf("https://good.example/dns-query"), result.rows.mapNotNull { it.selectable })
        assertEquals(listOf(Status.SELECTABLE, Status.UNSAFE, Status.UNSAFE, Status.UNSAFE, Status.LOCAL,
            Status.LOCAL, Status.LOCAL, Status.UNSAFE, Status.UNSUPPORTED, Status.LOCAL,
            Status.UNSUPPORTED, Status.INVALID), result.rows.map { it.status })
    }

    @Test
    fun noDnsIsNotAnEmptyDnsSectionAndPreviewIsBounded() {
        assertFalse(ClashDnsCandidates.parse("proxies: []").hasDns)
        assertFalse(ClashDnsCandidates.parse("socks5://entry.example:1080").hasDns)
        assertTrue(profile("enable: false").hasDns)
        assertTrue(profile("enable: false").rows.isEmpty())
        assertTrue(ClashDnsCandidates.parse("proxies: []\ndns: [broken]").malformed)
        assertTrue(ClashDnsCandidates.parse("proxies: []\ndns: {}\ndns: {}").malformed)
        val endpoints = (1..ClashDnsCandidates.MAX_ROWS + 1).joinToString { "https://r$it.example/dns-query" }
        val tooMany = profile("proxy-server-nameserver: [$endpoints]")
        assertTrue(tooMany.truncated)
        assertEquals(ClashDnsCandidates.MAX_ROWS, tooMany.rows.size)
        assertTrue(tooMany.auto.isEmpty())
    }

    @Test
    fun clientFallbackOrderPrefersCompleteProfiles() {
        // The default chain must try a full-profile client before a nodes-only one, so a
        // provider that gates the dns section behind FlClash/Verge is still readable.
        val chain = ClashDnsCandidates.CLIENT_USER_AGENTS
        assertTrue(chain.size >= 2)
        assertTrue(chain.first().contains("FlClash", ignoreCase = true))
        assertTrue(chain.any { it.contains("clash-verge", ignoreCase = true) })
        assertTrue(chain.any { it == "clash-meta" })
        assertEquals(chain.size, chain.distinct().size)
    }

    @Test
    fun nodesOnlyProfileIsNotTreatedAsDns() {
        val nodesOnly = """
            proxies:
              - {name: a, type: anytls, server: node.example, port: 443}
        """.trimIndent()
        val profile = ClashDnsCandidates.parse(nodesOnly)
        assertFalse(profile.hasDns)
        assertTrue(profile.auto.isEmpty())
        assertTrue(profile.rows.isEmpty())
    }

    @Test
    fun acceptsH3WithPathStripsBomAndRejectsYamlAliasBomb() {
        val h3Result = profile("enable: true\nnameserver-policy: {entry.example: 'h3://dns.example/dns-query'}")
        assertEquals(listOf("h3://dns.example/dns-query"), h3Result.auto)
        assertEquals(Status.SELECTABLE, h3Result.rows.single().status)

        val bomProfile = "\uFEFFproxies: [{name: a, type: socks5, server: entry.example, port: 1080}]\n" +
            "dns:\n  enable: true\n  nameserver-policy: {entry.example: 'https://dns.example/dns-query'}\n"
        assertEquals(listOf("https://dns.example/dns-query"), ClashDnsCandidates.parse(bomProfile).auto)

        // Billion-laughs style nested alias expansion must safely fail as malformed without hanging.
        val aliasBomb = buildString {
            appendLine("a: &a [x, x, x, x, x, x, x, x, x, x]")
            appendLine("b: &b [*a, *a, *a, *a, *a, *a, *a, *a, *a, *a]")
            appendLine("c: &c [*b, *b, *b, *b, *b, *b, *b, *b, *b, *b]")
            appendLine("dns: { proxy-server-nameserver: [*c] }")
        }
        assertTrue(ClashDnsCandidates.parse(aliasBomb).malformed)
    }

    @Test
    fun recognizesMihomoDirectFlagsSingBoxJsonAndSurgeDohProfiles() {
        val mihomoFlags = profile("""
            enable: true
            prefer-h3: false
            nameserver-policy:
              entry.example:
                - 'https://private-a.example/dns-query#DIRECT'
                - 'https://private-b.example/dns-query#DIRECT&h3=true'
        """)
        assertEquals(
            listOf(
                "https://private-a.example/dns-query",
                "h3://private-b.example/dns-query",
            ),
            mihomoFlags.auto,
        )

        val singBoxJson = """
            {
              "dns": {
                "servers": [
                  { "type": "https", "tag": "dns-node", "server": "doh.private.example", "server_port": 8443, "path": "/dns-query/secret" },
                  { "type": "https", "tag": "dns-remote", "server": "dns.google", "detour": "proxy" }
                ]
              },
              "outbounds": [
                { "type": "socks", "tag": "proxy", "server": "entry.example", "server_port": 1080 }
              ]
            }
        """.trimIndent()
        val parsedSingBox = ClashDnsCandidates.parse(singBoxJson)
        assertTrue(parsedSingBox.hasDns)
        assertEquals(
            listOf("https://doh.private.example:8443/dns-query/secret"),
            parsedSingBox.rows.mapNotNull { it.selectable },
        )

        val surgeConf = """
            [General]
            doh-server = https://surge-doh.example/dns-query
            dns-server = system, 223.5.5.5
            [Proxy]
            NodeA = socks5, entry.example, 1080
        """.trimIndent()
        val parsedSurge = ClashDnsCandidates.parse(surgeConf)
        assertTrue(parsedSurge.hasDns)
        assertEquals(
            listOf("https://surge-doh.example/dns-query", "223.5.5.5"),
            parsedSurge.rows.mapNotNull { it.selectable },
        )

        val commentedRaw = """
            # Provider private DoH: https://hidden-doh.example:9443/dns-query/uuid-1
            ss://YWVzLTI1Ni1nY206cGFzcw==@entry.example:8388#HK
        """.trimIndent()
        val interactive = ClashDnsCandidates.parseOrScanInteractive(commentedRaw)
        assertTrue(interactive.hasDns)
        assertEquals(
            listOf("https://hidden-doh.example:9443/dns-query/uuid-1"),
            interactive.rows.mapNotNull { it.selectable },
        )
    }
}
