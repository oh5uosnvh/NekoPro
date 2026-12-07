package io.nekohasekai.sagernet.ipinfo

import org.junit.Assert.*
import org.junit.Test

class AddressReportTest {
    @Test fun onlyExplicitSelfUsesSelfPath() {
        assertEquals("https://ipx.al/json", ReportAddress.url(null))
        assertEquals("https://ipx.al/8.8.8.8/json", ReportAddress.url("8.8.8.8"))
        assertEquals("https://ipx.al/2001:4860::1/json", ReportAddress.url("[2001:4860::1]"))
        listOf("", "8.8.8.8#x", "localhost", "8.8.8.8/json").forEach { assertNull(ReportAddress.url(it)) }
    }
    @Test fun rejectsWrongEchoIncludingOldSelfResponse() {
        val json = """{"ip":"1.1.1.1"}"""
        assertNull(AddressReport.parse(json, "8.8.8.8"))
        assertNotNull(AddressReport.parse(json, null))
        assertNotNull(AddressReport.parse("""{"ip":"2001:4860:0:0:0:0:0:1"}""", "[2001:4860::1]"))
        assertNull(AddressReport.parse("""{"ip":"example.org"}""", null))
    }
    @Test fun lookupAcceptsIdnNotUrlsOrEmptyDns() {
        assertEquals("xn--fsqu00a.example", ReportAddress.host("例子.example."))
        listOf("", "  ", "https://example.com", "1.1.1.999", "u@host", "host:443", "127.1").forEach { assertNull(it, ReportAddress.host(it)) }
    }
    @Test fun usesDnsblEvidenceNotHealthOrMissingFields() {
        fun listed(statuses: String, supported: Boolean = true): Boolean? {
            val items = statuses.split(',').filter(String::isNotEmpty).joinToString(",") { """{"status":"$it"}""" }
            return AddressReport.parse("""{"ip":"1.1.1.1","health":{"score":1},"dnsbl":{"supported":$supported,"list":[$items]}}""", null)!!.listed
        }
        assertEquals(false, listed("clean,clean")); assertEquals(true, listed("failed,listed"))
        assertNull(listed("clean,failed")); assertNull(listed("")); assertNull(listed("clean", false))
    }
    @Test fun keepsRegistrationSeparateAndParsesUnsignedAsn() {
        val r = AddressReport.parse("""{"ip":"8.8.8.8","asn":4200000000,"location":{"country":"US"},"type":{"verdict":"hosting"}}""", null)!!
        assertEquals("US", r.country); assertEquals("", r.registered); assertEquals("", r.native)
        assertEquals("AS4200000000", r.asn); assertEquals("hosting", r.type); assertNull(r.listed)
    }
}
