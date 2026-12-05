package io.nekohasekai.sagernet.group

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resumeWithException
import kotlin.system.measureTimeMillis
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

class SubscriptionRefreshHttpTest {
    private val uas = ClashDnsCandidates.CLIENT_USER_AGENTS
    private val resolver = "https://resolver.example/dns-query"
    private fun nodes(host: String) = "proxies: [{name: $host, type: socks5, server: $host, port: 1080}]\n"
    private fun policy(host: String) = "dns: {enable: true, nameserver-policy: {$host: '$resolver'}}\n"

    private val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).callTimeout(3, TimeUnit.SECONDS).build()

    private fun server(bodies: Map<String, String>, delays: Map<String, Long> = emptyMap()) = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val ua = request.getHeader("User-Agent")
                val body = bodies[ua] ?: return MockResponse().setResponseCode(404)
                return MockResponse().setBody(body).setHeadersDelay(delays[ua] ?: 0, TimeUnit.MILLISECONDS)
                    .setHeader("Subscription-Userinfo", "info-$ua")
                    .setHeader("profile-title", "title-$ua").setHeader("content-disposition", "file-$ua")
            }
        }
        start(InetAddress.getByName("127.0.0.1"), 0)
    }

    private suspend fun fetch(server: MockWebServer, ua: String): SubscriptionRefreshSelector.Response =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(Request.Builder().url(server.url("/sub")).header("User-Agent", ua).build())
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) = response.use {
                    continuation.resumeWith(runCatching {
                        if (!it.isSuccessful) throw IOException("HTTP ${it.code}")
                        SubscriptionRefreshSelector.Response(it.body!!.string(), it.header("Subscription-Userinfo").orEmpty(),
                            it.header("profile-title").orEmpty(), it.header("content-disposition").orEmpty())
                    })
                }
            })
        }

    // Project synthetic SOCKS fixtures to addresses; Android bean codecs are not under test here.
    private fun parse(body: String): SubscriptionRefreshSelector.Parsed<String> {
        val root = GroupHosts.loadDocument(body)
        val nodes = (root["proxies"] as? List<*>).orEmpty().map { (it as Map<*, *>)["server"] as String }
        return SubscriptionRefreshSelector.Parsed(nodes, root)
    }

    private suspend fun select(
        server: MockWebServer, strict: Boolean = false, onParse: (String) -> Unit = {}, afterRead: (String) -> Unit = {},
    ) = SubscriptionRefreshSelector.select(
        uas, true, strict, fetch = { ua, _ -> fetch(server, ua).also { afterRead(ua) } },
        parse = { body -> onParse(body); parse(body) }, addresses = { listOf(it) }, onFailure = {},
    )

    private fun requests(server: MockWebServer, expected: List<String>) {
        assertEquals(expected.size, server.requestCount)
        assertEquals(expected, expected.map { server.takeRequest(1, TimeUnit.SECONDS)?.getHeader("User-Agent") })
    }

    private fun winner(s: SubscriptionRefreshSelector.Snapshot<String>?, ua: String, body: String, host: String, dns: List<String>) {
        assertNotNull(s)
        assertEquals(ua, s!!.userAgent)
        assertEquals(body, s.response.body)
        assertEquals(listOf(host), s.nodes)
        assertEquals(dns, s.adoptedDns)
        assertEquals("info-$ua", s.response.userInfo)
        assertEquals("title-$ua", s.response.title)
        assertEquals("file-$ua", s.response.disposition)
    }

    @Test fun acceptedRichYamlStopsAfterOneRequestAndOneNodeParse() = runBlocking {
        val body = buildString {
            appendLine("proxies:")
            repeat(64) { appendLine("  - {name: node$it, type: socks5, server: node$it.example, port: 1080}") }
            appendLine("proxy-groups: [{name: PROXY, type: select, proxies: [node0, node1]}]")
            appendLine("rules: ['MATCH,PROXY']")
            appendLine("dns: {enable: true, nameserver: [https://dns.google/dns-query]}")
        }
        val bodies = uas.associateWith { body }
        val delays = uas.associateWith { 250L }
        var parses = 0
        val after = server(bodies, delays).use { http ->
            measureTimeMillis {
                val snapshot = select(http, onParse = { parses++ })!!
                assertEquals(64, snapshot.nodes.size)
                assertEquals(uas[0], snapshot.userAgent)
                assertEquals(body, snapshot.response.body)
                assertTrue(snapshot.adoptedDns.isEmpty())
                assertNotNull(snapshot.sidebands.dns)
                requests(http, listOf(uas[0]))
            }
        }
        assertEquals(1, parses)
        val before = server(bodies, delays).use { http ->
            measureTimeMillis {
                for (ua in uas) { // Old selector: public DNS with no relevant Hosts never early-exited.
                    val candidate = fetch(http, ua)
                    val parsed = parse(candidate.body)
                    assertFalse(ClashDnsCandidates.snapshotPolicy(candidate.body, parsed.nodes).preferred)
                }
                requests(http, uas)
            }
        }
        println("rich YAML synthetic baseline=${before}ms new=${after}ms requests=${uas.size}->1 parses=${uas.size}->1")
        assertTrue("baseline=$before new=$after", before - after >= 350)
    }

    @Test fun fallbackDownloadsOverlapWithoutPreferringReplyOrder() = runBlocking {
        val laterFast = nodes("fast.example") + policy("fast.example")
        val earlierSlow = nodes("slow.example") + policy("slow.example")
        server(mapOf(uas[0] to nodes("first.example"), uas[1] to earlierSlow, uas[2] to laterFast),
            mapOf(uas[1] to 500L)).use { http ->
            val finished = mutableListOf<String>()
            winner(select(http, afterRead = { finished.add(it) }), uas[1], earlierSlow, "slow.example", listOf(resolver))
            assertEquals(listOf(uas[0], uas[2], uas[1]), finished)
            requests(http, uas.take(3))
        }
    }

    @Test fun identicalPayloadsAreParsedOnceAndFirstHeadersStayWithTheWinner() = runBlocking {
        val body = nodes("same.example")
        server(uas.associateWith { body }).use { http ->
            var parses = 0
            winner(select(http, onParse = { parses++ }), uas[0], body, "same.example", emptyList())
            assertEquals(1, parses)
            requests(http, uas)
        }
    }

    @Test fun scopedDnsAndHostsBeatUnrelatedSidebandsWithoutSplicing() = runBlocking {
        val hosts = nodes("first.example") + "hosts: {first.example: 192.0.2.1}\n"
        val scoped = nodes("second.example") + policy("second.example") + "hosts: {second.example: 192.0.2.2}\n"
        server(mapOf(uas[0] to hosts, uas[1] to scoped)).use { http ->
            val snapshot = select(http)
            winner(snapshot, uas[1], scoped, "second.example", listOf(resolver))
            assertEquals(setOf("second.example"), snapshot!!.sidebands.hostsProjection().keys)
            requests(http, uas.take(2))
        }
    }

    @Test fun paddedCleartextLinksStillRequireDisconnectedConfirmation() {
        assertTrue(GroupUpdater.needsDisconnectedWarning(" \tHTTP://example.test/sub\n", false))
        assertTrue(GroupUpdater.needsDisconnectedWarning("https://example.test/sub", true))
        assertFalse(GroupUpdater.needsDisconnectedWarning(" https://example.test/sub ", false))
        assertFalse(GroupUpdater.needsDisconnectedWarning("content://example.test/sub", false))
    }

    @Test fun laterFullResponseWinsWithoutSplicing() = runBlocking {
        val good = nodes("winner.example") + policy("winner.example")
        // The middle response's DNS could only match a node from the FIRST response.
        val unrelated = nodes("other.example") + "dns: {enable: true, nameserver-policy: " +
            "{first.example: '$resolver', extra.example: 'https://alternate.example/dns-query'}}\n"
        server(mapOf(uas[0] to nodes("first.example"), uas[1] to unrelated, uas[2] to good)).use { http ->
            winner(select(http), uas[2], good, "winner.example", listOf(resolver))
            requests(http, uas.take(3))
        }
    }

    @Test fun allNodesOnlyPreservesFirstWholeResponse() = runBlocking {
        val bodies = uas.mapIndexed { i, ua -> ua to nodes("node$i.example") }.toMap()
        server(bodies).use { http ->
            winner(select(http), uas.first(), bodies.getValue(uas.first()), "node0.example", emptyList())
            requests(http, uas)
        }
    }

    @Test fun publicDnsStaysInTheFallbackDocumentWithoutBecomingANodeResolver() = runBlocking {
        val rich = nodes("yaml.example") + "dns: {nameserver: [https://dns.google/dns-query]}\n"
        val bodies = uas.associateWith { nodes("generic.example") } + (uas[1] to rich)
        server(bodies).use { http ->
            winner(select(http), uas[1], rich, "yaml.example", emptyList())
            requests(http, uas)
        }
    }

    @Test fun protectedRefreshRejectsAllNodesOnly() = runBlocking {
        server(uas.associateWith { nodes("fallback.example") }).use { http ->
            try { select(http, strict = true); fail("strict refresh accepted nodes only") }
            catch (_: SubscriptionRefreshSelector.MissingRequiredDns) { }
            requests(http, uas)
        }
    }

    @Test fun httpFailureAfterFallbackTriesNextClient() = runBlocking {
        val full = nodes("ok.example") + policy("ok.example")
        server(mapOf(uas[0] to nodes("first.example"), uas[2] to full)).use { http ->
            winner(select(http), uas[2], full, "ok.example", listOf(resolver))
            requests(http, uas.take(3))
        }
    }

    @Test fun downloadErrorsMalformedBodiesAndEmptyProfilesAreDistinguished() = runBlocking {
        val stages = mutableListOf<SubscriptionRefreshSelector.Stage>()
        val result = SubscriptionRefreshSelector.select<String>(
            listOf("network", "malformed", "empty"), autoAdoptDns = false, requireAdoptedDns = false,
            fetch = { ua, _ ->
                if (ua == "network") throw java.io.IOException("Network fixture error")
                SubscriptionRefreshSelector.Response(ua, "", "", "")
            },
            parse = { body -> if (body == "malformed") error("Malformed fixture") else SubscriptionRefreshSelector.Parsed(emptyList()) },
            addresses = { listOf(it) }, onFailure = { stages.add(it) },
        )
        assertNull(result)
        assertEquals(SubscriptionRefreshSelector.Stage.entries, stages)
    }

    @Test fun cancelledAfterSecondHttpReadNeverReturnsWinnerOrFallback() = runBlocking {
        server(mapOf(uas[0] to nodes("first.example"), uas[1] to (nodes("full.example") + policy("full.example")))).use { http ->
            try {
                coroutineScope {
                    select(http) { if (it == uas[1]) cancel("stop refresh") }
                    fail("selector returned a snapshot after cancellation")
                }
                fail("cancellation did not propagate")
            } catch (_: CancellationException) { }
            requests(http, uas.take(2))
        }
    }
}
