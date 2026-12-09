package io.nekohasekai.sagernet.ipinfo

internal fun AddressReport.showExtraFacts(manual: Boolean) = !manual || country != "CN"

internal fun addressSection(detail: String, raw: List<String>): ReportSection {
    val rows = raw.mapNotNull(ReportAddress::literal).distinct().map { ReportRow(it) }
    return ReportSection(detail, if (rows.isEmpty()) listOf("本次未取得解析结果") else emptyList(), rows)
}
