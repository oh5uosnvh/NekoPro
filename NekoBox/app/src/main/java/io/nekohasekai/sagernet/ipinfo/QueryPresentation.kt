package io.nekohasekai.sagernet.ipinfo

/** Red means not confirmed fully available in this run, not necessarily permanently blocked. */
internal val ProbeStatus.queryLabel get() = when (this) {
    ProbeStatus.AVAILABLE -> "可用"
    ProbeStatus.BLOCKED -> "不可用"
    ProbeStatus.LIMITED -> "仅部分可用"
    ProbeStatus.UNKNOWN -> "本次检测失败"
}

// These three probes test access to an HK-only service; their hard-coded HK tag is the
// target market, not a measured region for the user. Preserve the probe, omit the inferred flag.
internal fun ProbeResult.displayRegion(service: QueryService): String? = when (service) {
    QueryService.VIUTV, QueryService.HOYTV, QueryService.RTHK -> null
    else -> region.takeIf(String::isNotBlank)
}

internal fun <T> Iterable<T>.availableFirst(status: (T) -> ProbeStatus?) = sortedBy { status(it) != ProbeStatus.AVAILABLE }
internal fun AddressReport.showExtraFacts(manual: Boolean) = !manual || country != "CN"

/** Group by canonical IP, preserving every reporting carrier and explicit missing lines. */
internal fun CarrierDnsResult.section(detail: String): ReportSection {
    val lines = linkedMapOf<String, MutableList<String>>()
    val notes = mutableListOf<String>()
    if (note.isNotBlank()) notes += note
    for (carrier in listOf("移动", "联通", "电信")) {
        val ips = answers[carrier].orEmpty().mapNotNull(ReportAddress::literal).distinct()
        if (ips.isEmpty()) notes += "$carrier · 本次未取得解析结果"
        ips.forEach { lines.getOrPut(it) { mutableListOf() } += carrier }
    }
    return ReportSection(detail, notes, lines.map { (ip, carriers) -> ReportRow(ip, carriers.joinToString(" / ")) })
}

internal fun addressSection(detail: String, raw: List<String>): ReportSection {
    val rows = raw.mapNotNull(ReportAddress::literal).distinct().map { ReportRow(it) }
    return ReportSection(detail, if (rows.isEmpty()) listOf("本次未取得解析结果") else emptyList(), rows)
}
