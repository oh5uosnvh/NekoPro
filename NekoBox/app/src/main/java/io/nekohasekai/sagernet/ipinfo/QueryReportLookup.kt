package io.nekohasekai.sagernet.ipinfo

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.coroutines.coroutineContext

/** Incremental state for one lookup. Only snapshot() after completion/deadline is cacheable. */
internal class QueryReportLookup {
    private var section: ReportSection? = null
    private val reports = mutableMapOf<String, AddressReport?>()
    fun snapshot() = section?.let { it.copy(rows = it.rows.map { row -> row.copy(attribution = reports[row.ip]) }) }
        ?: ReportSection(notes = listOf("本次检测失败（查询失败或超时）"))

    suspend fun run(net: QuerySource, name: String?, manual: Boolean,
        resolved: (ReportSection) -> Unit, attributed: (String, AddressReport?) -> Unit) {
        val literal = name?.let(ReportAddress::literal)
        val found = when {
            name == null -> ReportSection(notes = listOf(if (manual) "请输入有效 IP 或域名" else "没有已连接的单一节点地址"))
            literal != null -> addressSection("", listOf(literal))
            else -> RegionalDns.resolve(name, net)
        }
        coroutineContext.ensureActive()
        section = found
        resolved(found)
        val limit = Semaphore(4)
        coroutineScope {
            found.rows.forEach { row -> launch {
                // Bound each IP independently; permit-queued addresses get a full attempt too.
                val result = try { limit.withPermit { withTimeoutOrNull(15_000L) { net.report(row.ip) } } }
                    catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                ensureActive()
                reports[row.ip] = result; attributed(row.ip, result)
            } }
        }
    }
}
