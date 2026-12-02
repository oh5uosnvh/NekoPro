package moe.matsuri.nb4a.proxy.anytls

internal fun AnyTLSBean.readClashRealityOptions(raw: Any) {
    require(raw is Map<*, *>) { "AnyTLS reality-opts must be a mapping" }
    for ((key, value) in raw) {
        if (value == null) continue
        when (key?.toString()?.replace('_', '-')) {
            "public-key" -> {
                require(value is String) { "AnyTLS Reality public-key must be a string" }
                realityPubKey = value.trim()
            }
            "short-id" -> {
                require(value is String) { "AnyTLS Reality short-id must be a quoted string" }
                realityShortId = value.trim()
            }
        }
    }
    require(!realityPubKey.isNullOrBlank()) { "AnyTLS reality-opts requires a public-key" }
}

internal fun anyTLSClashSessionDuration(raw: Any): String {
    val value = raw.toString().trim()
    // Clash's numeric fields are seconds; sing-box expects a unit-bearing duration.
    val seconds = value.toLongOrNull() ?: return value
    require(seconds >= 0) { "AnyTLS idle session duration must not be negative" }
    return "${seconds}s"
}
