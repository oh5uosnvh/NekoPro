package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.group.ClashDnsCandidates
import io.nekohasekai.sagernet.group.GroupDnsPolicy
import io.nekohasekai.sagernet.group.GroupHosts

/** The manager shortcut targets groups that already have DoH or Hosts content. */
internal object GroupDnsTargetPolicy {
    class Target(
        val group: ProxyGroup,
        val doh: String,
        val hosts: String,
        val detectedDoh: String = "",
        val hasDnsCandidates: Boolean = false,
        val hasMatchingHosts: Boolean = false,
    )

    fun eligible(group: ProxyGroup): Boolean = group.type == GroupType.BASIC || group.type == GroupType.SUBSCRIPTION

    /** null is the unified toolbar entry; a specific picker only shows its own matches. */
    fun hasContent(target: Target, forHosts: Boolean? = null): Boolean {
        if (!eligible(target.group)) return false
        val doh = target.group.dohOverride != null || target.hasDnsCandidates || when {
            target.doh.isBlank() -> false
            GroupDnsPolicy.isYaml(target.doh) ->
                runCatching { !GroupDnsPolicy.parse(target.doh).isEmpty }.getOrDefault(false)
            else -> true // An explicit user-set legacy resolver is not subscription detection.
        }
        val hosts = target.group.hostsOverride != null || target.hasMatchingHosts
        return when (forHosts) {
            true -> hosts
            false -> doh
            null -> doh || hosts
        }
    }

    fun hasSubscriptionCandidates(profile: ClashDnsCandidates.Profile?, hasNodeContext: Boolean): Boolean =
        hasNodeContext && profile?.privateCandidates() != null

    fun hasHosts(hosts: String): Boolean = runCatching { GroupHosts.parseHosts(hosts).isNotEmpty() }.getOrDefault(false)
}
