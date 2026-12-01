package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.ProxyGroup

/** Empty ordinary groups are editable too. A picker is a fallback, not an extra first step. */
object GroupDnsTargetPolicy {
    fun eligible(group: ProxyGroup): Boolean = group.type == GroupType.BASIC || group.type == GroupType.SUBSCRIPTION
    fun current(groups: List<ProxyGroup>, selectedId: Long): ProxyGroup? =
        groups.firstOrNull { it.id == selectedId && eligible(it) }
    fun candidates(groups: List<ProxyGroup>): List<ProxyGroup> = groups.filter(::eligible)
}
