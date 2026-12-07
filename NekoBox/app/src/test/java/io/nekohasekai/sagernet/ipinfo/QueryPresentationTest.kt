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
        val section = result.section("example.net · 三网")
        assertEquals(listOf(ReportRow("1.1.1.1", "移动 / 电信")), section.rows)
        assertEquals(listOf("联通 · 本次未取得解析结果"), section.notes)
    }
    @Test fun equivalentIpv6HasOneRowAcrossAllCarriersAndLocalAnswers() {
        val long = "[2001:0DB8:0:0:0:0:0:0001]"; val short = "2001:db8::1"
        val answers = mapOf("移动" to listOf(long, short), "联通" to listOf(short), "电信" to listOf(long))
        assertEquals(listOf(ReportRow(short, "移动 / 联通 / 电信")), CarrierDnsResult(answers, "").section("").rows)
        assertEquals(listOf(ReportRow(short)), addressSection("", listOf(long, short, "bad")).rows)
    }
}
