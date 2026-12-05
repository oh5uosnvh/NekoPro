package io.nekohasekai.sagernet.group

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class SubscriptionRefreshDeadlineTest {
    private val stages = mutableListOf<SubscriptionRefreshSelector.Stage>()
    private val agents = listOf("first", "second", "third", "fourth")

    private suspend fun select(
        timeSource: kotlin.time.TimeSource,
        fetch: suspend (String, Long) -> SubscriptionRefreshSelector.Response,
    ) = SubscriptionRefreshSelector.select(
        agents, autoAdoptDns = false, requireAdoptedDns = false, fetch = fetch,
        parse = { SubscriptionRefreshSelector.Parsed(listOf(it)) },
        addresses = { listOf("node.example") }, onFailure = { stages.add(it) }, timeSource = timeSource,
    )

    @Test fun allUserAgentsShareTenSecondsIncludingBodyReads() = runTest {
        val budgets = linkedMapOf<String, Long>()
        val disposed = mutableSetOf<String>()
        var headers = 0
        val result = select(testScheduler.timeSource) { ua, budget ->
            budgets[ua] = budget
            if (ua == "first") {
                delay(8_000)
                throw IOException("fixture connection failure")
            }
            try {
                delay(100) // headers received before the deadline
                headers++
                delay(3_000) // body would finish after the shared deadline
                error("late body")
            } finally {
                disposed.add(ua)
            }
        }
        assertNull(result)
        assertEquals(10_000L, testScheduler.currentTime)
        assertEquals(mapOf("first" to 10_000L, "second" to 2_000L, "third" to 1_880L), budgets)
        assertEquals(2, headers)
        assertEquals(setOf("second", "third"), disposed)
        assertEquals(List(3) { SubscriptionRefreshSelector.Stage.DOWNLOAD }, stages)
    }

    @Test fun timeoutDoesNotDiscardACompleteUsableResponse() = runTest {
        val whole = "proxies: [{name: known, type: socks5, server: node.example, port: 1080}]"
        val snapshot = select(testScheduler.timeSource) { ua, _ ->
            if (ua == "first") SubscriptionRefreshSelector.Response(whole, "old-info", "title", "file")
            else {
                delay(20_000)
                error("late body")
            }
        }
        assertEquals(10_000L, testScheduler.currentTime)
        assertEquals("first", snapshot?.userAgent)
        assertEquals(whole, snapshot?.response?.body)
        assertEquals("old-info", snapshot?.response?.userInfo)
    }

    @Test fun manualCancellationIsNotReportedAsDownloadFailure() = runTest {
        var disposed = false
        val refresh = async {
            select(testScheduler.timeSource) { ua, _ ->
                assertEquals("first", ua)
                try {
                    delay(20_000)
                    error("late body")
                } finally {
                    disposed = true
                }
            }
        }
        runCurrent()
        refresh.cancelAndJoin()
        assertTrue(refresh.isCancelled)
        assertTrue(disposed)
        assertTrue(stages.isEmpty())
        assertEquals(0L, testScheduler.currentTime)
    }
}
