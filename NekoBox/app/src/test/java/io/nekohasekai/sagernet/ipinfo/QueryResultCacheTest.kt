package io.nekohasekai.sagernet.ipinfo

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class QueryResultCacheTest {
    @Test fun attributionFailuresAndEmptyDnsAnswersAreNotCacheable() {
        assertFalse(ReportSection(rows = listOf(ReportRow("8.8.8.8"))).isCompleteAttribution())
        assertFalse(ReportSection().isCompleteAttribution())
        val report = AddressReport("8.8.8.8", "US", "", "", "", "", "", "", null, "")
        assertTrue(ReportSection(rows = listOf(ReportRow("8.8.8.8", attribution = report))).isCompleteAttribution())
    }
    @Test fun completedSectionsAndMeasuredServicesOnlyBelongToCurrentRoute() {
        val cache = QueryResultCache(); val a = QueryRoute(11, 1, 1); val b = a.copy(profileId = 12)
        val measured = ProbeResult(ProbeStatus.AVAILABLE, "JP", 15)
        val saved = cache.forRoute(a).apply {
            exit = addressSection("", listOf("8.8.8.8")); entry = addressSection("", listOf("1.1.1.1"))
            services[QueryService.OPENAI] = measured; services[QueryService.NETFLIX] = measured
        }
        assertSame(saved, cache.forRoute(a.copy())); assertNull(saved.services[QueryService.GROK])
        val fresh = cache.forRoute(b)
        saved.services[QueryService.GROK] = measured // late callback cannot populate the new route
        assertNull(fresh.entry); assertNull(fresh.exit); assertTrue(fresh.services.isEmpty())
        assertNotSame(saved, cache.forRoute(a)); assertNotSame(cache.forRoute(a), cache.forRoute(a.copy(revision = 3)))
        val wifi = QueryRoute(null, 1, 4); val mobile = QueryRoute(null, 2, 4)
        assertNotSame(cache.forRoute(a), cache.forRoute(wifi)); assertNotSame(cache.forRoute(wifi), cache.forRoute(mobile))
        assertNotSame(cache.forRoute(null), cache.forRoute(null))
    }
}
