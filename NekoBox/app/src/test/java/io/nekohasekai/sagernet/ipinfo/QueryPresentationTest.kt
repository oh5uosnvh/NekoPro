package io.nekohasekai.sagernet.ipinfo

import org.junit.Assert.*
import org.junit.Test

class QueryPresentationTest {
    @Test fun redRowsDoNotTurnAnInconclusiveProbeIntoAGeoBlock() {
        assertEquals("本次检测失败", ProbeStatus.UNKNOWN.queryLabel)
        assertEquals("仅部分可用", ProbeStatus.LIMITED.queryLabel)
        assertEquals("不可用", ProbeStatus.BLOCKED.queryLabel)
        assertEquals("可用", ProbeStatus.AVAILABLE.queryLabel)
        val rows = listOf("A" to ProbeStatus.UNKNOWN, "B" to ProbeStatus.AVAILABLE, "C" to ProbeStatus.LIMITED,
            "D" to ProbeStatus.AVAILABLE, "E" to ProbeStatus.BLOCKED)
        assertEquals(listOf("B", "D", "A", "C", "E"), rows.availableFirst { it.second }.map { it.first })
    }
    @Test fun targetMarketIsNotDisplayedAsMeasuredRegion() {
        val result = ProbeResult(ProbeStatus.AVAILABLE, "HK")
        for (service in listOf(QueryService.HOYTV, QueryService.RTHK, QueryService.VIUTV)) assertNull(result.displayRegion(service))
        assertEquals("HK", result.displayRegion(QueryService.CLOUDFLARE))
        assertNull(result.copy(region = "").displayRegion(QueryService.CLOUDFLARE))
    }
    @Test fun onlyManualMainlandResultsOmitTheFourFacts() {
        val mainland = AddressReport.parse("""{"ip":"1.1.1.1","location":{"country":"CN"},"native":{"regCountry":"US"}}""", null)!!
        assertFalse(mainland.showExtraFacts(true)); assertTrue(mainland.showExtraFacts(false))
        for (cc in listOf("US", "HK", "", "TW")) assertTrue(mainland.copy(country = cc, registered = "CN").showExtraFacts(true))
    }
    @Test fun missingCarriersAreNotInferredAndSharedIPsKeepTheirProvenance() {
        val result = CarrierDnsResult(mapOf("电信" to listOf("1.1.1.1", "bad"), "移动" to listOf("1.1.1.1", "1.1.1.1"), "其他" to listOf("8.8.8.8")), "")
        assertEquals(listOf("移动" to listOf("1.1.1.1"), "联通" to emptyList(), "电信" to listOf("1.1.1.1")), result.displayGroups())
    }
}
