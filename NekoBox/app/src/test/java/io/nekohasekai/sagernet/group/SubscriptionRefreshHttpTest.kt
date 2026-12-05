package io.nekohasekai.sagernet.group

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Test
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

class SubscriptionRefreshHttpTest {
    private val uas = ClashDnsCandidates.CLIENT_USER_AGENTS
    private val resolver = "https://resolver.example/dns-query"
    private fun nodes(host: String) = "proxies: [{name: $host, type: socks5, server: $host, port: 1080}]\n"
    private fun policy(host: String) = "dns: {enable: true, nameserver-policy: {$host: '$resolver'}}\n"

    private fun server(bodies: Map<String, String>) = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val ua = request.getHeader("User-Agent")
                val body = bodies[ua] ?: return MockResponse().setResponseCode(404)
                return MockResponse().setBody(body).setHeader("Subscription-Userinfo", "info-$ua")
                    .setHeader("profile-title", "title-$ua").setHeader("content-disposition", "file-$ua")
            }
        }
        start(InetAddress.getByName("127.0.0.1"), 0)
    }

    private suspend fun select(server: MockWebServer, strict: Boolean = false, afterRead: (String) -> Unit = {}) =
        SubscriptionRefreshSelector.select(
            uas, true, strict, fetch = { ua ->
                val connection = server.url("/sub").toUrl().openConnection(Proxy.NO_PROXY) as HttpURLConnection
                try {
                    connection.connectTimeout = 3000
                    connection.readTimeout = 3000
                    connection.setRequestProperty("User-Agent", ua)
                    val body = connection.inputStream.bufferedReader().use { it.readText() }
                    afterRead(ua)
                    SubscriptionRefreshSelector.Response(body, connection.getHeaderField("Subscription-Userinfo"),
                        connection.getHeaderField("profile-title"), connection.getHeaderField("content-disposition"))
                } finally { connection.disconnect() }
            },
            // Project the synthetic SOCKS fixtures to addresses; node protocol parsing isn't under test here.
            parse = { body -> (GroupHosts.loadDocument(body)["proxies"] as? List<*>).orEmpty().map {
                (it as Map<*, *>)["server"] as String
            } }, addresses = { listOf(it) }, onFailure = {},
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
            fetch = { ua ->
                if (ua == "network") throw java.io.IOException("Network fixture error")
                SubscriptionRefreshSelector.Response(ua, "", "", "")
            },
            parse = { body -> if (body == "malformed") error("Malformed fixture") else emptyList() },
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
