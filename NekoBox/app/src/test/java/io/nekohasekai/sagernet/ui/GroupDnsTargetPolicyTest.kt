package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.ProxyGroup
import org.junit.Assert.*
import org.junit.Test

class GroupDnsTargetPolicyTest {
    @Test fun emptyCurrentBasicGroupIsDirectlyEditableRatherThanPickingAnotherSubscription() {
        val basic = ProxyGroup(id = 1)
        val subscription = ProxyGroup(id = 2, type = GroupType.SUBSCRIPTION)
        assertSame(basic, GroupDnsTargetPolicy.current(listOf(subscription, basic), 1))
        assertSame(subscription, GroupDnsTargetPolicy.current(listOf(basic, subscription), 2))
    }
    @Test fun onlyMissingOrUnsupportedCurrentGroupFallsBackToEligiblePicker() {
        val basic = ProxyGroup(id = 1)
        val subscription = ProxyGroup(id = 2, type = GroupType.SUBSCRIPTION)
        val unsupported = ProxyGroup(id = 3, type = -999)
        val groups = listOf(basic, unsupported, subscription)
        assertNull(GroupDnsTargetPolicy.current(groups, 3))
        assertNull(GroupDnsTargetPolicy.current(groups, 88))
        assertEquals(listOf(basic, subscription), GroupDnsTargetPolicy.candidates(groups))
        assertTrue(GroupDnsTargetPolicy.candidates(emptyList()).isEmpty())
    }
}
