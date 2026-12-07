package io.nekohasekai.sagernet.ipinfo

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.delay
import okhttp3.HttpUrl.Companion.toHttpUrl

internal data class CarrierDnsResult(val answers: Map<String, List<String>> = emptyMap(), val note: String)

/** BOCE documented DNS API. Node ISP identifies the measuring network; record.ip_isp and origin_ip do not. */
internal object CarrierDns {
    private val carriers = listOf("移动", "联通", "电信")
    private fun JsonObject.str(key: String) = get(key)?.takeIf { it.isJsonPrimitive }?.asString
    private fun JsonObject.rows(key: String) = get(key)?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { if (it.isJsonObject) it.asJsonObject else null }.orEmpty()
    fun nodes(response: JsonObject): Map<String, Int> {
        if (response.str("error_code") != "0") return emptyMap()
        val rows = response.get("data")?.takeIf { it.isJsonObject }?.asJsonObject?.rows("list").orEmpty()
        return carriers.mapNotNull { isp -> rows.firstNotNullOfOrNull { row ->
            row.str("id")?.toIntOrNull()?.takeIf { it > 0 && row.str("isp_name") in setOf(isp, "中国$isp") }
        }?.let { isp to it } }.toMap()
    }
    fun answers(result: JsonObject, id: String, name: String, nodes: Map<String, Int>): Map<String,List<String>> {
        if (result.str("id") != id) return emptyMap()
        return nodes.mapValues { (_, node) -> result.rows("list").filter {
            it.str("node_id")?.toIntOrNull() == node && it.str("host")?.let(ReportAddress::host) == name && it.str("error_code") == "0"
        }.flatMap { it.rows("records") }.mapNotNull { r -> r.str("value")?.let(ReportAddress::literal)?.takeIf {
            (r.str("type") == "A" && ':' !in it) || (r.str("type") == "AAAA" && ':' in it)
        } }.distinct() }.filterValues { it.isNotEmpty() }
    }
    suspend fun resolve(host: String, key: String, transport: ProbeTransport): CarrierDnsResult {
        val name = ReportAddress.host(host) ?: return CarrierDnsResult(note="域名无效")
        if (ReportAddress.literal(name) != null || '.' !in name || name.endsWith(".local") || name.endsWith(".localhost") || name.endsWith(".internal") || name.endsWith(".home.arpa")) return CarrierDnsResult(note="不提交本地名称或 IP 到拨测平台")
        if (key.isBlank()) return CarrierDnsResult(note="未配置 BOCE 授权，未发起三网拨测")
        suspend fun request(path: String, vararg params: Pair<String,String>): JsonObject? {
            val url = "https://api.boce.com/v3/$path".toHttpUrl().newBuilder().addQueryParameter("key",key).apply { params.forEach { (k,v) -> addQueryParameter(k,v) } }.build()
            val r = transport.fetch(url.toString(), follow=false, head=false, limit=524288) ?: return null
            if (r.code != 200) return null
            return runCatching { JsonParser.parseString(r.body).asJsonObject }.getOrNull()
        }
        val nodes = request("node/list")?.let(::nodes).orEmpty()
        if (nodes.size != carriers.size || nodes.values.distinct().size != carriers.size) return CarrierDnsResult(note="未取得三个独立运营商节点，请检查 BOCE 授权；未创建任务")
        val task = request("task/create/dig", "node_ids" to nodes.values.joinToString(","), "host" to name, "type" to "A")
        val id = task?.takeIf { it.str("error_code") == "0" }?.get("data")?.takeIf { it.isJsonObject }?.asJsonObject?.str("id")?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,128}")) } ?: return CarrierDnsResult(note="BOCE 未创建 DNS 任务，请检查授权及额度")
        delay(1200)
        val first = request("task/dig/$id")
        val response = if (first?.str("done") == "true") first else { delay(3000); request("task/dig/$id") ?: first }
        val values = response?.let { answers(it,id,name,nodes) }.orEmpty()
        return CarrierDnsResult(values, "BOCE · A 记录 · ${values.size}/3 网取得应答" + if (values.size < 3) "，缺失线路不以本地解析补齐" else "")
    }
}
