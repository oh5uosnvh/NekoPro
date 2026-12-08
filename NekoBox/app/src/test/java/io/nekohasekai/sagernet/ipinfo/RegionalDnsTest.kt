package io.nekohasekai.sagernet.ipinfo

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class RegionalDnsTest {
    private open class Source : QuerySource {
        val requests = mutableListOf<String>(); val local = mutableListOf<String>(); val reports = mutableListOf<String?>()
        override val selfTitle = "local"
        override suspend fun server(): String? = error("Unexpected node lookup")
        override suspend fun addresses(host: String): List<String> { local += host; return listOf("8.8.8.8") }
        override suspend fun report(ip: String?): AddressReport? { reports += ip; return null }
        override suspend fun fetch(url: String, follow: Boolean, head: Boolean, limit: Long): ProbeReply? {
            requests += url
            val uri = url.toHttpUrl(); val name = uri.queryParameter("name")!!; val subnet = uri.queryParameter("edns_client_subnet")!!
            val type = if (uri.queryParameter("type") == "A") 1 else 28
            val answers = if (type == 1) """[{"type":1,"name":"$name.","data":"8.8.8.8"},{"type":1,"name":"$name.","data":"1.1.1.1"}]""" else "[]"
            return ProbeReply(200, uri, Headers.Builder().build(), """{"TC":false,"Status":0,"Question":{"name":"$name.","type":$type},"edns_client_subnet":"$subnet","Answer":$answers}""")
        }
    }
    @Test fun nineViewsMergeAllAnswersAndOnlyAttributeEachIpOnce() = runTest {
        val source = Source(); val lookup = QueryReportLookup()
        lookup.run(source, "bgp.example.net", true, {}, { _, _ -> })
        assertEquals(18, source.requests.distinct().size); assertEquals(listOf("bgp.example.net"), source.local)
        assertEquals(setOf("1.1.1.1", "8.8.8.8"), source.reports.toSet()); assertEquals(2, source.reports.size)
        val rows = lookup.snapshot().rows.associateBy { it.ip }
        assertTrue(rows.getValue("8.8.8.8").lines.startsWith("本机 DNS")); assertFalse("本机 DNS" in rows.getValue("1.1.1.1").lines)
        for (row in rows.values) for (label in RegionalDns.views.keys) assertTrue(label in row.lines)
    }
    @Test fun literalsAndLocalNamesStayOffPublicDns() = runTest {
        val source = Source(); val lookup = QueryReportLookup()
        for (host in listOf("gateway", "a.local", "vpn.home.arpa", "node.internal")) lookup.run(source, host, true, {}, { _, _ -> })
        lookup.run(source, "2001:db8::1", true, {}, { _, _ -> }); assertEquals(4, source.local.size); assertTrue(source.requests.isEmpty())
        assertEquals("2001:db8::1", lookup.snapshot().rows.single().ip)
    }
    @Test fun simulatedTimeoutKeepsLocalResultAndIdentifiesMissingViews() = runTest {
        val source = object : Source() {
            override suspend fun fetch(url: String, follow: Boolean, head: Boolean, limit: Long): ProbeReply? { delay(60_000); return null }
        }
        val result = RegionalDns.resolve("bgp.example.net", source)
        assertEquals(listOf(ReportRow("8.8.8.8", "本机 DNS")), result.rows)
        for (label in RegionalDns.views.keys) assertTrue(result.notes.any { label in it })
    }
    @Test fun requiresMatchingQuestionAndEcsAndFollowsOnlyReachableAliases() {
        val prefix = "202.96.128.0/24"; val host = "example.net"
        val json = """{"Status":0,"TC":false,"edns_client_subnet":"$prefix","Question":{"name":"$host.","type":1},"Answer":[{"type":5,"name":"$host.","data":"edge.net."},{"type":1,"name":"edge.net.","data":"1.1.1.1"},{"type":1,"name":"other.net.","data":"2.2.2.2"}]}"""
        assertEquals(listOf("1.1.1.1"), RegionalDns.answer(json,host,1,prefix)); assertNull(RegionalDns.answer(json,host,28,prefix)); assertNull(RegionalDns.answer(json,"other.net",1,prefix)); assertNull(RegionalDns.answer(json,host,1,"0.0.0.0/0"))
    }
}
