package io.nekohasekai.sagernet.group

internal object SubscriptionUserAgentPolicy {
    const val INHERIT_MASK = -1
    const val ALL_PRESETS_MASK = 0b1111

    data class Preset(val bit: Int, val label: String, val userAgent: String)

    // Display order is also the permanent bit order. Do not compact it when a bit is off.
    val presets = listOf(
        Preset(1 shl 0, "clash.meta", "clash.meta"),
        Preset(1 shl 1, "clash-verge/v2.4.2", "clash-verge/v2.4.2"),
        Preset(1 shl 2, "singbox1.14", "sing-box/1.14.0"),
        // MatsuriDayo/NekoBoxForAndroid tag 1.4.2, commit 5768494d8ae3c74a057bb6d46c0f8dc071b0d821:
        // ktx/Nets.kt USER_AGENT + VERSION_NAME from nb4a.properties via Helpers.kt.
        Preset(1 shl 3, "NekoBox 1.4.2 官方 UA", "NekoBox/Android/1.4.2 (Prefer ClashMeta Format)"),
    )

    fun waves(
        groupMask: Int?, groupCustom: String?, globalMask: Int?, globalCustom: String?,
        defaultUserAgent: String,
    ): List<List<String>> {
        val explicitGroupMask = groupMask?.takeIf { it >= 0 }
        val custom = groupCustom?.trim()?.takeIf(String::isNotEmpty)
        // Older subscriptions have no group mask; their existing custom UA is an override.
        if (explicitGroupMask == null && custom != null) return listOf(listOf(custom))

        val mask = (explicitGroupMask ?: globalMask?.takeIf { it >= 0 } ?: ALL_PRESETS_MASK) and ALL_PRESETS_MASK
        if (mask == 0) {
            val effectiveCustom = if (explicitGroupMask != null) custom else globalCustom?.trim()?.takeIf(String::isNotEmpty)
            return listOf(listOf(effectiveCustom ?: defaultUserAgent))
        }
        return listOf(listOf(presets[0], presets[2]), listOf(presets[1], presets[3]))
            .map { wave -> wave.filter { it.bit and mask != 0 }.map { it.userAgent } }
            .filter { it.isNotEmpty() }
    }
}
