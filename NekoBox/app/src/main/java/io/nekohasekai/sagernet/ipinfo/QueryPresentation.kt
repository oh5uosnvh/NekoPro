package io.nekohasekai.sagernet.ipinfo

/** Red means not confirmed fully available in this run, not necessarily permanently blocked. */
internal val ProbeStatus.queryLabel get() = when (this) {
    ProbeStatus.AVAILABLE -> "可用"
    ProbeStatus.BLOCKED -> "不可用"
    ProbeStatus.LIMITED -> "仅部分可用"
    ProbeStatus.FLAGGED -> "访问受限"
    ProbeStatus.UNKNOWN -> "本次检测失败"
}

internal fun <T> Iterable<T>.availableFirst(status: (T) -> ProbeStatus?) = sortedBy { status(it) != ProbeStatus.AVAILABLE }
internal fun AddressReport.showExtraFacts(manual: Boolean) = !manual || country != "CN"

internal fun addressSection(detail: String, raw: List<String>): ReportSection {
    val rows = raw.mapNotNull(ReportAddress::literal).distinct().map { ReportRow(it) }
    return ReportSection(detail, if (rows.isEmpty()) listOf("本次未取得解析结果") else emptyList(), rows)
}
