package io.nekohasekai.sagernet.ipinfo

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class QueryResultCacheTest {
    @Test fun completedSectionsAndMeasuredServicesOnlyBelongToCurrentRoute() {
        val cache = QueryResultCache(); val a = QueryRoute(11, 1, 1); val b = a.copy(profileId = 12)
        val measured = ProbeResult(ProbeStatus.AVAILABLE, "JP", 15)
        val saved = cache.forRoute(a).apply {
            exit = addressSection("", listOf("8.8.8.8")); entry = addressSection("", listOf("1.1.1.1")); carrier = true
            services[QueryService.OPENAI] = measured; services[QueryService.NETFLIX] = measured
        }
        assertSame(saved, cache.forRoute(a.copy())); assertNull(saved.services[QueryService.GROK])
        val fresh = cache.forRoute(b)
        saved.services[QueryService.GROK] = measured // late callback cannot populate the new route
        assertNull(fresh.entry); assertNull(fresh.exit); assertTrue(fresh.services.isEmpty()); assertFalse(fresh.carrier)
        assertNotSame(saved, cache.forRoute(a)); assertNotSame(cache.forRoute(a), cache.forRoute(a.copy(revision = 3)))
        val wifi = QueryRoute(null, 1, 4); val mobile = QueryRoute(null, 2, 4)
        assertNotSame(cache.forRoute(a), cache.forRoute(wifi)); assertNotSame(cache.forRoute(wifi), cache.forRoute(mobile))
        assertNotSame(cache.forRoute(null), cache.forRoute(null))
    }
    @Test fun lookupReportsCanonicalTargetsOnceAndNeverFallsBackToNodeOrLocalDns() = runTest {
        val calls = mutableListOf<String?>()
        val net = object : QuerySource {
            override val selfTitle = "test"
            override suspend fun server(): String? = error("not a node lookup")
            override suspend fun addresses(host: String): List<String> = error("not a local lookup")
            override suspend fun carrierDns(host: String): CarrierDnsResult {
                assertEquals("manual.example", host)
                return CarrierDnsResult(mapOf("移动" to listOf("[2001:0DB8::1]"), "电信" to listOf("2001:db8::1")), "")
            }
            override suspend fun report(ip: String?): AddressReport? { calls += ip; return null }
            override suspend fun fetch(url: String, follow: Boolean, head: Boolean, limit: Long): ProbeReply? = error("unexpected")
        }
        val lookup = QueryReportLookup()
        lookup.run(net, "manual.example", carrier = true, manual = true, {}, { _, _ -> })
        assertEquals(listOf("2001:db8::1"), calls)
        assertEquals(listOf(ReportRow("2001:db8::1", "移动 / 电信")), lookup.snapshot().rows)
        lookup.run(net, "8.8.8.8", carrier = true, manual = true, {}, { _, _ -> })
        assertEquals(listOf("2001:db8::1", "8.8.8.8"), calls)
    }
}
