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

/** Keep missing carriers visible instead of filling holes from local DNS. */
internal fun CarrierDnsResult.displayGroups() = listOf("移动", "联通", "电信").map { carrier ->
    carrier to answers[carrier].orEmpty().mapNotNull(ReportAddress::literal).distinct()
}
