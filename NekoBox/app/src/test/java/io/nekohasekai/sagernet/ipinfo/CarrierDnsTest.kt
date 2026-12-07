package io.nekohasekai.sagernet.ipinfo

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Headers

class CarrierDnsTest {
    private val nodes = """{"error_code":0,"data":{"list":[{"id":6,"isp_name":"电信"},{"id":7,"isp_name":"移动"},{"id":8,"isp_name":"联通"}]}}"""
    private val result = """{"done":true,"id":"abc","list":[{"host":"EXAMPLE.org.","origin_ip":"9.9.9.9","node_id":6,"error_code":"0","records":[{"type":"A","value":"1.2.3.4","ip_isp":"移动"},{"type":"CNAME","value":"8.8.8.8"}]},{"host":"other.com","node_id":7,"error_code":0,"records":[{"type":"A","value":"1.1.1.1"}]}]}"""
    private class Transport(val replies: List<String>): ProbeTransport {
        val calls = mutableListOf<String>()
        override suspend fun fetch(url:String, follow:Boolean, head:Boolean, limit:Long): ProbeReply {
            assertFalse(follow); calls += url
            return ProbeReply(200,url.toHttpUrl(),Headers.Builder().build(),replies[calls.size-1])
        }
    }
    @Test fun selectionsAndAnswersAreBoundToTaskHostAndMeasuringIsp() {
        val selected = CarrierDns.nodes(JsonParser.parseString(nodes).asJsonObject)
        assertEquals(mapOf("移动" to 7,"联通" to 8,"电信" to 6), selected)
        val response = JsonParser.parseString(result).asJsonObject
        assertEquals(mapOf("电信" to listOf("1.2.3.4")),CarrierDns.answers(response,"abc","example.org",selected))
        assertTrue(CarrierDns.answers(response,"wrong","example.org",selected).isEmpty())
    }
    @Test fun missingAuthorizationOrPrivateOrLiteralNeverSubmitsTask() = runTest {
        val net = Transport(emptyList())
        for ((host,key) in listOf("example.org" to "", "host.local" to "fake", "8.8.8.8" to "fake")) assertTrue(CarrierDns.resolve(host,key,net).answers.isEmpty())
        assertTrue(net.calls.isEmpty())
    }
    @Test fun noPaidJobWithMissingCarrier() = runTest {
        val net = Transport(listOf(nodes.replace("电信","其他")))
        assertTrue(CarrierDns.resolve("example.org","fixture",net).answers.isEmpty()); assertEquals(1,net.calls.size)
    }
    @Test fun usesDocumentedApiAndDoesNotInventMissingNetworks() = runTest {
        val net = Transport(listOf(nodes,"""{"error_code":0,"data":{"id":"abc"}}""",result))
        val v = CarrierDns.resolve("example.org","fixture",net)
        assertEquals(setOf("电信"),v.answers.keys); assertTrue(v.note.contains("1/3"))
        assertEquals(listOf("/v3/node/list","/v3/task/create/dig","/v3/task/dig/abc"),net.calls.map { it.toHttpUrl().encodedPath }); assertEquals("7,8,6",net.calls[1].toHttpUrl().queryParameter("node_ids"))
    }
}
