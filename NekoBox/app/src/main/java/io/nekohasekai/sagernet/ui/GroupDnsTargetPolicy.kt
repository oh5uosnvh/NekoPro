package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.group.ClashDnsCandidates
import io.nekohasekai.sagernet.group.ClashDnsCandidates.Category

/** The manager shortcut targets groups that already have DoH or Hosts content. */
internal object GroupDnsTargetPolicy {
    class Target(
        val group: ProxyGroup,
        val doh: String,
        val hosts: String,
        val detectedDoh: String = "",
        val hasCandidates: Boolean = false,
    )

    fun eligible(group: ProxyGroup): Boolean = group.type == GroupType.BASIC || group.type == GroupType.SUBSCRIPTION

    fun candidates(targets: List<Target>): List<Target> = targets.filter(::hasContent)

    fun hasContent(target: Target): Boolean =
        eligible(target.group) && (target.doh.isNotBlank() || hasHosts(target.hosts) || target.hasCandidates)

    /** A subscription may have reviewable DNS without an automatically adoptable node chain. */
    fun hasSubscriptionCandidates(profile: ClashDnsCandidates.Profile?, hasNodeContext: Boolean): Boolean =
        hasNodeContext && profile?.enabled == true && (profile.smart.isNotEmpty() || profile.rows.any {
            it.selectable != null && it.category in subscriptionResolverCategories
        })

    private val subscriptionResolverCategories = setOf(Category.NODE, Category.DEFAULT, Category.SING_BOX, Category.SURGE)

    fun hasHosts(hosts: String): Boolean = hosts.isNotBlank() && !EMPTY_HOSTS.matches(hosts.trim())

    private val EMPTY_HOSTS = Regex("(?:hosts:\\s*)?\\{\\s*\\}")
}
