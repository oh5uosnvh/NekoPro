package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.ProxyGroup

/** The manager shortcut targets groups that already have DoH or Hosts content. */
internal object GroupDnsTargetPolicy {
    class Target(
        val group: ProxyGroup,
        val doh: String,
        val hosts: String,
        val hasDetectedDoh: Boolean = false,
        val detectedDoh: String = "",
        val hasSource: Boolean = false,
    )

    fun eligible(group: ProxyGroup): Boolean = group.type == GroupType.BASIC || group.type == GroupType.SUBSCRIPTION

    fun candidates(targets: List<Target>): List<Target> = targets.filter(::hasContent)

    fun hasContent(target: Target): Boolean =
        eligible(target.group) && (target.doh.isNotBlank() || hasHosts(target.hosts) || target.hasDetectedDoh)

    fun hasHosts(hosts: String): Boolean = hosts.isNotBlank() && !EMPTY_HOSTS.matches(hosts.trim())

    private val EMPTY_HOSTS = Regex("(?:hosts:\\s*)?\\{\\s*\\}")
}
