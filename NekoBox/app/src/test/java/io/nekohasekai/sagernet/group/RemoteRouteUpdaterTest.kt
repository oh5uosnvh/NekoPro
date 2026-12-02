package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.database.RemoteRouteUpdater
import io.nekohasekai.sagernet.database.RuleEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class RemoteRouteUpdaterTest {
    @Test fun unknownSourcesCannotTriggerHttpOrModifyRules() = runBlocking {
        val cache = Cache()
        var requested = false
        try {
            RemoteRouteUpdater.updateWith("https://untrusted.example/rules", cache.dao,
                client(200, "payload: ['DOMAIN,new.example']") { requested = true })
            fail("Unknown source must be rejected")
        } catch (_: IllegalStateException) { }
        assertFalse(requested); assertEquals(0, cache.cacheWrites)
    }

    @Test fun aRemovedRowDoesNotReportSuccessfulPublication() = runBlocking {
        val dao = Proxy.newProxyInstance(RuleEntity.Dao::class.java.classLoader,
            arrayOf(RuleEntity.Dao::class.java)) { _, method, _ ->
            when (method.name) {
                "builtin" -> RuleEntity(id = 9, builtinKey = "remote_google")
                "updateRemoteCache", "updateRemoteError" -> 0
                else -> error("Unexpected ${method.name}")
            }
        } as RuleEntity.Dao
        try {
            RemoteRouteUpdater.updateWith("remote_google", dao, client(200, "payload: ['DOMAIN,new.example']"))
            fail("Deleted row cannot be a success")
        } catch (expected: IllegalStateException) { assertTrue(expected.message!!.contains("removed")) }
    }

    private class Cache {
        var rule = RuleEntity(id = 9, builtinKey = "remote_google", domains = "full:old.example",
            cachedRuleCount = 1, enabled = true, outbound = -1, userOrder = 7)
        var cacheWrites = 0
        val dao = Proxy.newProxyInstance(RuleEntity.Dao::class.java.classLoader,
            arrayOf(RuleEntity.Dao::class.java)) { _, method, args ->
            when (method.name) {
                "builtin" -> rule.copy()
                "updateRemoteCache" -> if (rule.sourceUrl != args!![2]) 0 else {
                    cacheWrites++
                    rule.domains = args[3] as String
                    rule.ip = args[4] as String
                    rule.cachedRuleCount = args[5] as Int
                    rule.skippedRuleCount = args[6] as Int
                    rule.lastUpdateError = args[7] as String
                    rule.subscriptionState = "ready"
                    1
                }
                "updateRemoteError" -> if (rule.sourceUrl != args!![2]) 0 else {
                    rule.subscriptionState = "stale"
                    rule.lastUpdateError = args[3] as String
                    1
                }
                else -> error("Unexpected full-row or database operation: ${method.name}")
            }
        } as RuleEntity.Dao
    }
    private fun client(code: Int, body: String, expectedUrl: String? = null, onRequest: () -> Unit = {}) = OkHttpClient.Builder()
        .addInterceptor { chain ->
            onRequest()
            val url = chain.request().url.toString()
            if (expectedUrl == null) assertTrue(url.contains("/Google/Google.yaml"))
            else assertEquals(expectedUrl, url)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code)
                .message("test").body(body.toResponseBody()).build()
        }.build()

    @Test fun customListUsesTheSharedImporterAndKeepsOtherRouteFields() = runBlocking {
        val url = "https://rules.example/list.yaml"
        val result = RemoteRouteUpdater.downloadWith(url,
            client(200, "payload: ['DOMAIN,new.example', 'IP-CIDR,192.0.2.0/24']", url))
        val existing = RuleEntity(id = 5, name = "My rules", enabled = false, userOrder = 7, outbound = -2,
            domains = "full:old.example", config = "{}", port = "443", packages = setOf("example.app"))
        val route = existing.copy()
        RemoteRouteUpdater.applyResult(route, url, result)
        assertEquals(existing.copy(sourceUrl = url, subscriptionState = "ready", cachedRuleCount = 2,
            domains = "full:new.example", ip = "192.0.2.0/24"), route)
        assertEquals(2, route.compiledAlternatives().size)
        assertTrue(route.compiledAlternatives().all { it.port == "443" && it.outbound == -2L })
        assertEquals(1, route.copy(sourceUrl = "", cachedRuleCount = 0).compiledAlternatives().size)
    }

    @Test fun invalidEditorUrlsNeverReachHttp() = runBlocking {
        for (url in listOf("http://rules.example/list", "file:///rules", "https://", "https://u:p@rules.example/list")) {
            assertFalse(RemoteRouteUpdater.isValidSourceUrl(url))
            try {
                RemoteRouteUpdater.downloadWith(url, client(200, "") { fail("Unexpected HTTP call") })
                fail("Invalid URL must be rejected")
            } catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun cancelingEditorDownloadCancelsTheHttpCall() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val canceled = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val url = "https://rules.example/list.yaml"
        val http = client(200, "payload: ['DOMAIN,new.example']", url) {
            started.complete(Unit)
            release.await(5, TimeUnit.SECONDS)
        }.newBuilder().eventListener(object : EventListener() {
            override fun canceled(call: Call) {
                canceled.complete(Unit)
            }
        }).build()
        try {
            withTimeout(5_000) {
                val pending = launch {
                    RemoteRouteUpdater.downloadWith(url, http)
                    fail("A canceled download cannot deliver rules")
                }
                started.await()
                pending.cancelAndJoin()
                canceled.await()
            }
        } finally {
            release.countDown()
        }
    }

    @Test fun builtInRefreshUsesSavedOverrideIncludingLocalCatalogItems() = runBlocking {
        val url = "https://rules.example/override.yaml"
        for (key in listOf("remote_google", "block_ads")) {
            val cache = Cache()
            cache.rule.builtinKey = key
            cache.rule.sourceUrl = url
            val result = RemoteRouteUpdater.updateWith(key, cache.dao,
                client(200, "payload: ['DOMAIN,override.example']", url))
            assertEquals(1, result.count)
            assertEquals("full:override.example", cache.rule.domains)
            assertEquals(url, cache.rule.sourceUrl)
            assertEquals(key, cache.rule.builtinKey)
        }
    }

    @Test fun olderSourceCannotReplaceCacheOrDiagnosticsAfterUrlEdit() = runBlocking {
        val cache = Cache()
        try {
            RemoteRouteUpdater.updateWith("remote_google", cache.dao,
                client(200, "payload: ['DOMAIN,older.example']") {
                    cache.rule.sourceUrl = "https://rules.example/new.yaml"
                    cache.rule.domains = "full:newer.example"
                    cache.rule.subscriptionState = "ready"
                })
            fail("The older source must not publish")
        } catch (_: IllegalStateException) { }
        assertEquals("full:newer.example", cache.rule.domains)
        assertEquals("ready", cache.rule.subscriptionState)
        assertEquals("", cache.rule.lastUpdateError)
        assertEquals(0, cache.cacheWrites)
    }

    @Test fun successPublishesValidatedCountWithoutOverwritingConcurrentUserEdits() = runBlocking {
        val cache = Cache()
        val result = RemoteRouteUpdater.updateWith("remote_google", cache.dao,
            client(200, "payload: ['DOMAIN,new.example', 'IP-CIDR,192.0.2.0/24']") {
                cache.rule.enabled = false; cache.rule.outbound = -2; cache.rule.userOrder = 99
            })
        assertEquals(2, result.count)
        assertEquals("full:new.example", cache.rule.domains)
        assertEquals("192.0.2.0/24", cache.rule.ip)
        assertEquals(1, cache.cacheWrites)
        assertFalse(cache.rule.enabled)
        assertEquals(-2L, cache.rule.outbound)
        assertEquals(99L, cache.rule.userOrder)
    }

    @Test fun httpFailureDoesNotEraseOldCacheAndRetryWorks() = runBlocking {
        val cache = Cache()
        try {
            RemoteRouteUpdater.updateWith("remote_google", cache.dao, client(503, "unavailable"))
            fail("HTTP failure must be visible to the UI")
        } catch (expected: IllegalStateException) { assertTrue(expected.message!!.contains("503")) }
        assertEquals("full:old.example", cache.rule.domains)
        assertEquals(1, cache.rule.cachedRuleCount)
        assertEquals(0, cache.cacheWrites)
        assertEquals("stale", cache.rule.subscriptionState)
        assertEquals(1, RemoteRouteUpdater.updateWith("remote_google", cache.dao,
            client(200, "payload: ['DOMAIN,retry.example']")).count)
    }

    @Test fun invalidYamlCannotReplaceWorkingRules() = runBlocking {
        for (body in listOf("payload: []", "payload: ['PROCESS-NAME,unsupported']", "not-a-payload")) {
            val cache = Cache()
            try {
                RemoteRouteUpdater.updateWith("remote_google", cache.dao, client(200, body))
                fail("Invalid rules must report failure")
            } catch (_: Exception) { }
            assertEquals("full:old.example", cache.rule.domains)
            assertEquals(0, cache.cacheWrites)
        }
    }

    @Test fun oversizedDownloadIsRejectedBeforeCacheWrite() = runBlocking {
        val cache = Cache()
        try {
            RemoteRouteUpdater.updateWith("remote_google", cache.dao, client(200, "x".repeat(4 * 1024 * 1024 + 1)))
            fail("Oversized download must fail")
        } catch (expected: IllegalArgumentException) { assertTrue(expected.message!!.contains("too large")) }
        assertEquals(0, cache.cacheWrites)
        assertEquals("full:old.example", cache.rule.domains)
    }
}
