package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.group.ClashDnsCandidates.Category
import io.nekohasekai.sagernet.group.ClashDnsCandidates.Profile
import io.nekohasekai.sagernet.group.ClashDnsCandidates.Row
import io.nekohasekai.sagernet.group.ClashDnsCandidates.Status
import org.junit.Assert.*
import org.junit.Test

class GroupDnsCandidateSelectionTest {
    @Test fun detectKeepsUnlistedManualResolversInPlaceAndAddsOnlyCheckedCandidates() {
        val current = "https://manual.example/path\n$regular"
        assertEquals("$current\n$policy", mergeDetectedDoh(current, "$regular\n$policy", setOf(regular, policy)))
        assertEquals("https://manual.example/path\n$policy", mergeDetectedDoh(current, policy, setOf(regular, policy)))
    }
    @Test
    fun automaticDraftPrefersNodeDohAndLeavesUnrelatedUrlsForManualReview() {
        val node = "https://node-resolver.example/dns-query"
        val other = "https://general-resolver.example/dns-query"
        val scanned = Row(Category.SCANNED, null, "https://provider.example/download", Status.SELECTABLE)
        val plain = Row(Category.NODE, null, "203.0.113.10", Status.SELECTABLE)
        val default = Row(Category.DEFAULT, null, other, Status.SELECTABLE)
        assertEquals(node, detectedDohDraft(Profile(listOf(default, plain), listOf(node), true, false)))
        assertEquals("", detectedDohDraft(Profile(listOf(scanned, plain, default, default), emptyList(), true, false)))
        assertEquals("", detectedDohDraft(Profile(listOf(scanned, plain), emptyList(), true, false)))
        assertEquals("", detectedDohDraft(Profile(listOf(default), emptyList(), true, false, malformed = true)))
    }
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
    ), listOf(longPolicy), true, false)

    @Test fun onlyProvenPoliciesPreselectAndDuplicateRowsShareOneEndpoint() {
        val selection = GroupDnsCandidateSelection(profile, "$regular\n$invalid\n", selectPolicies = true)
        assertEquals(listOf(regular, longPolicy), selection.chosen.toList())
        selection.setChecked(longPolicy, false)
        selection.setChecked(invalid, true)
        selection.setChecked(policy, true)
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
