package io.nekohasekai.sagernet.ipinfo

import com.google.gson.JsonParser
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.HttpUrl.Companion.toHttpUrl

internal object RegionalDns {
    val views = mapOf(
        "广东移动" to "211.136.192.0/24", "广东联通" to "210.21.196.0/24", "广东电信" to "202.96.128.0/24",
        "上海移动" to "211.136.150.0/24", "上海联通" to "210.22.70.0/24", "上海电信" to "202.96.209.0/24",
        "北京移动" to "211.136.28.0/24", "北京联通" to "123.123.123.0/24", "北京电信" to "219.141.136.0/24",
    )
    private val reserved = listOf("localhost", "local", "lan", "internal", "home", "arpa", "onion", "invalid", "test", "example")
    private fun publicName(host: String) = '.' in host && reserved.none { host == it || host.endsWith(".$it") }

    // Empty is a valid negative answer. Null is a failed, incomplete, or unconfirmed view.
    fun answer(raw: String, host: String, type: Int, subnet: String): List<String>? = runCatching {
        val json = JsonParser.parseString(raw).asJsonObject
        val q = json["Question"].asJsonObject
        require(q["type"].asInt == type && q["name"].asString.trimEnd('.').equals(host, true))
        require(!json["TC"].asBoolean && json["edns_client_subnet"].asString == subnet)
        val status = json["Status"].asInt
        require(status == 0 || status == 3)
        if (status == 3) return emptyList()
        val records = json.getAsJsonArray("Answer")?.map { it.asJsonObject }.orEmpty()
        val aliases = records.filter { it["type"].asInt == 5 }.associate {
            it["name"].asString.trimEnd('.').lowercase() to it["data"].asString.trimEnd('.').lowercase()
        }
        var name = host.lowercase()
        val names = mutableSetOf(name)
        while (true) { name = aliases[name] ?: break; if (!names.add(name)) break }
        records.filter { it["type"].asInt == type && it["name"].asString.trimEnd('.').lowercase() in names }
            .mapNotNull { ReportAddress.literal(it["data"].asString) }.filter { (':' in it) == (type == 28) }.distinct()
    }.getOrNull()

    private suspend fun guarded(work: suspend () -> List<String>?): List<String>? = try {
        withTimeoutOrNull(5000L) { work() }
    } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { null }

    suspend fun resolve(host: String, source: QuerySource): ReportSection = coroutineScope {
        val local = async { guarded { source.addresses(host) }.orEmpty() }
        val limit = Semaphore(5)
        val simulated = publicName(host)
        suspend fun query(subnet: String, type: Int) = guarded {
            limit.withPermit {
                val url = "https://dns.alidns.com/resolve".toHttpUrl().newBuilder()
                    .addQueryParameter("name", host)
                    .addQueryParameter("type", if (type == 1) "A" else "AAAA")
                    .addQueryParameter("edns_client_subnet", subnet).build()
                source.fetch(url.toString(), follow = false, limit = 32 * 1024L)
                    ?.takeIf { it.code == 200 }?.let { answer(it.body, host, type, subnet) }
            }
        }
        val jobs = if (!simulated) emptyList() else views.map { (label, subnet) ->
            async {
                val ipv4 = async { query(subnet, 1) }
                val ipv6 = async { query(subnet, 28) }
                label to awaitAll(ipv4, ipv6)
            }
        }
        val labels = linkedMapOf<String, MutableList<String>>()
        val notes = mutableListOf<String>()
        fun merge(label: String, ips: List<String>) {
            ips.mapNotNull(ReportAddress::literal).distinct().forEach { labels.getOrPut(it) { mutableListOf() }.add(label) }
        }
        val localIps = local.await()
        merge("本机 DNS", localIps)
        if (localIps.isEmpty()) notes += "本机 DNS · 未取得地址"
        val failed = mutableListOf<String>(); val partial = mutableListOf<String>(); val empty = mutableListOf<String>()
        for ((label, families) in jobs.awaitAll()) {
            val ips = families.filterNotNull().flatten()
            merge("$label（模拟）", ips)
            when {
                families.all { it == null } -> failed += label
                families.any { it == null } -> partial += label
                ips.isEmpty() -> empty += label
            }
        }
        if (failed.isNotEmpty()) notes += "查询失败：${failed.joinToString("、")}"
        if (partial.isNotEmpty()) notes += "A / AAAA 部分查询失败：${partial.joinToString("、")}"
        if (empty.isNotEmpty()) notes += "无地址记录：${empty.joinToString("、")}"
        val detail = if (simulated) "$host · 本机 DNS / 阿里公共 DNS（ECS 模拟）" else "$host · 本机 DNS"
        ReportSection(detail, notes, labels.map { (ip, sources) -> ReportRow(ip, sources.joinToString(" / ")) })
    }
}
