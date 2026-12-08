package io.nekohasekai.sagernet.ipinfo

import kotlinx.coroutines.test.runTest
import okhttp3.Headers.Companion.toHeaders
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class ServiceProbeTest {
    private class Fixture(private val reply: (String) -> ProbeReply?) : ProbeTransport {
        val urls = mutableListOf<String>()
        override suspend fun fetch(url: String, follow: Boolean, head: Boolean, limit: Long): ProbeReply? {
            urls += url; return reply(url)
        }
    }
    private fun response(url: String, code: Int, body: String = "", headers: Map<String, String> = emptyMap()) =
        ProbeReply(code, url.toHttpUrl(), headers.toHeaders(), body)

    @Test fun oneServiceRetryDoesNotProbeTheOtherPagesOrRows() = runTest {
        val f = Fixture { response(it, 200, "ip=1.1.1.1\nloc=US\n") }
        val result = ServiceProbe.check(QueryService.OPENAI, f)
        assertEquals(listOf("https://chatgpt.com/cdn-cgi/trace"), f.urls)
        assertEquals(ProbeStatus.AVAILABLE, result.status); assertEquals("US", result.region)
        assertTrue(QueryService.values().none { it.page == QueryPage.REPORT })
        assertEquals(QueryPage.AI, QueryService.GEMINI.page); assertEquals(QueryPage.STREAMING, QueryService.NETFLIX.page)
    }
    @Test fun failedOrChallengedTraceIsNotARegionVerdict() = runTest {
        for (f in listOf(Fixture { null }, Fixture { response(it, 403, "ip=1.1.1.1\nloc=US") }, Fixture { response(it, 200, "loc=US") })) {
            assertEquals(ProbeStatus.UNKNOWN, ServiceProbe.check(QueryService.OPENAI, f).status)
        }
        assertEquals(ProbeStatus.BLOCKED, ServiceProbe.check(QueryService.OPENAI, Fixture { response(it, 200, "ip=1.1.1.1\nloc=CN") }).status)
    }
    @Test fun geminiAcceptsLateRegionAndIqiyiInternationalMarket() = runTest {
        val late = " ".repeat(845000) + ",2,1,200,\"USA\""
        val gemini = ServiceProbe.check(QueryService.GEMINI, Fixture { response(it, 200, late) })
        assertEquals(ProbeStatus.AVAILABLE, gemini.status)
        assertEquals("US", gemini.region)
        assertEquals(ProbeStatus.BLOCKED, ServiceProbe.check(QueryService.GEMINI, Fixture { response(it, 200, late.replace("USA", "CHN")) }).status)
        val iq = ServiceProbe.check(QueryService.IQIYI, Fixture { response(it, 200, headers = mapOf("set-cookie" to "mod=intl; Path=/")) })
        assertEquals(ProbeStatus.AVAILABLE, iq.status)
        assertEquals("INTL", iq.region)
        assertEquals(ProbeStatus.UNKNOWN, ServiceProbe.check(QueryService.IQIYI, Fixture { response(it, 200, headers = mapOf("cf-mitigated" to "challenge")) }).status)
    }
    @Test fun netflixOriginalsOnlyIsNotFullUnlock() = runTest {
        val f = Fixture { if (it.endsWith("70143836")) response(it, 404) else response(it, 302, headers = mapOf("location" to "/jp/title/81280792")) }
        assertEquals(ProbeStatus.LIMITED, ServiceProbe.check(QueryService.NETFLIX, f).status); assertEquals(2, f.urls.size)
    }
    @Test fun catalogCoversBothBettboxSectionsAndKeepsUnknownDistinctFromBlocked() = runTest {
        assertEquals(9, QueryService.values().count { it.page == QueryPage.AI })
        assertEquals(12, QueryService.values().count { it.page == QueryPage.STREAMING })
        for (service in QueryService.values()) assertEquals(service.label, ProbeStatus.UNKNOWN,
            ServiceProbe.check(service, Fixture { null }).status)
        assertEquals(ProbeStatus.BLOCKED, ServiceProbe.check(QueryService.MYTVSUPER, Fixture {
            response(it, 200, """{"supported_country":false,"country_code":"US"}""") }).status)
        assertEquals(ProbeStatus.UNKNOWN, ServiceProbe.check(QueryService.MYTVSUPER, Fixture {
            response(it, 200, "{}") }).status)
        assertEquals(ProbeStatus.AVAILABLE, ServiceProbe.check(QueryService.HOYTV, Fixture {
            response(it, 200, headers = mapOf("content-type" to "application/vnd.apple.mpegurl")) }).status)
    }
    @Test fun noGenericLoginOrErrorPageAsPremiumSuccess() = runTest {
        val f = Fixture { response(it, 200, "<html>sign in</html>") }
        assertEquals(ProbeStatus.UNKNOWN, ServiceProbe.check(QueryService.YOUTUBE, f).status)
        val premium = Fixture { response(it, 200, """{"INNERTUBE_CONTEXT_GL":"TW"}""") }
        assertEquals("TW", ServiceProbe.check(QueryService.YOUTUBE, premium).region)
    }
}
