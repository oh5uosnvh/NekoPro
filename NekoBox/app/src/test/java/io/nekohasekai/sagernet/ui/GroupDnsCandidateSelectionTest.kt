package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.group.ClashDnsCandidates.Category
import io.nekohasekai.sagernet.group.ClashDnsCandidates.Profile
import io.nekohasekai.sagernet.group.ClashDnsCandidates.Row
import io.nekohasekai.sagernet.group.ClashDnsCandidates.Status
import org.junit.Assert.*
import org.junit.Test

class GroupDnsCandidateSelectionTest {
    private val regular = "https://ordinary.example/dns-query"
    private val longPolicy = "https://dns.example/dns-query/" + "x".repeat(400)
    private val policy = "https://policy.example/dns-query"
    private val invalid = "https://unavailable.example/dns-query"
    private val profile = Profile(listOf(
        Row(Category.DEFAULT, null, regular, Status.SELECTABLE),
        Row(Category.NODE_POLICY, "+.example", longPolicy, Status.SELECTABLE),
        Row(Category.POLICY, "another.example", longPolicy, Status.SELECTABLE),
        Row(Category.POLICY, "policy.example", policy, Status.SELECTABLE),
        Row(Category.POLICY, "local.example", invalid, Status.LOCAL),
    ), emptyList(), true, false)

    @Test fun policiesAppendInOrderAndDuplicateRowsShareOneUnmodifiedEndpoint() {
        val selection = GroupDnsCandidateSelection(profile, "$regular\n$invalid\n", selectPolicies = true)
        assertEquals(listOf(regular, longPolicy, policy), selection.chosen.toList())
        selection.setChecked(longPolicy, false)
        selection.setChecked(invalid, true)
        selection.setChecked(longPolicy, true)
        assertEquals(listOf(regular, policy, longPolicy), selection.chosen.toList())
    }

    @Test fun managerCanConfirmEmptyButLegacyPickerCannot() {
        val selection = GroupDnsCandidateSelection(profile, "", selectPolicies = false)
        assertTrue(selection.chosen.isEmpty())
        assertTrue(selection.canConfirm(allowEmpty = true))
        assertFalse(selection.canConfirm(allowEmpty = false))
        val unavailable = GroupDnsCandidateSelection(Profile(listOf(profile.rows.last()), emptyList(), true, false), "", true)
        assertFalse(unavailable.canConfirm(allowEmpty = true))
    }
}
