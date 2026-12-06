package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.group.ClashDnsCandidates
import io.nekohasekai.sagernet.group.GroupHosts

/** The picker and detection are for groups with an actual local Clash/Mihomo source. */
internal object GroupDnsTargetPolicy {
    class Target(
        val group: ProxyGroup,
        val doh: String,
        val hosts: String,
        val detectedDoh: String = "",
        val hasClashSource: Boolean = false,
    )

    fun eligible(group: ProxyGroup): Boolean = group.type == GroupType.BASIC || group.type == GroupType.SUBSCRIPTION

    fun canPick(group: ProxyGroup, profile: ClashDnsCandidates.Profile?, matchingHosts: Boolean): Boolean =
        eligible(group) && (profile?.matchesPrivateNode == true || matchingHosts ||
            !group.dohOverride.isNullOrBlank() || group.manualNodeDns() != null ||
            group.hostsOverride?.let(::hasHosts) == true)

    fun hasHosts(hosts: String): Boolean = runCatching { GroupHosts.parseHosts(hosts).isNotEmpty() }.getOrDefault(false)
}
