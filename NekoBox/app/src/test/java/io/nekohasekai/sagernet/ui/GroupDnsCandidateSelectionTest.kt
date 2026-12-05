package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.group.ClashDnsCandidates
import io.nekohasekai.sagernet.group.ClashDnsCandidates.Category
import io.nekohasekai.sagernet.group.ClashDnsCandidates.Profile
import io.nekohasekai.sagernet.group.ClashDnsCandidates.Row
import io.nekohasekai.sagernet.group.ClashDnsCandidates.Status
import io.nekohasekai.sagernet.group.GroupDnsPolicy
import io.nekohasekai.sagernet.group.LocalDnsHeader
import org.junit.Assert.*
import org.junit.Test

class GroupDnsCandidateSelectionTest {
    @Test fun selectedLocalEndpointsKeepTheirSourceRuleAndChainOrder() {
        val doh = "https://dns.google/dns-query"
        val tcp = "tcp://192.0.2.53"
        val source = LocalDnsHeader.inspect("""
            dns:
              proxy-server-nameserver: [$doh, $tcp]
              nameserver-policy:
                '+.example': [$tcp, $doh, $tcp]
                specific.example: [$doh, $tcp]
            proxies: []
        """.trimIndent())
        val current = "nameserver-policy: {local.example: 'tls://192.0.2.54', specific.example: '$tcp'}"
        val chosen = GroupDnsPolicy.parse(mergeDetectedPolicy(current, source, linkedSetOf(tcp, doh)))
        assertEquals(listOf(doh, tcp), chosen.servers)
        assertEquals(listOf("+.example", "specific.example", "local.example"), chosen.rules.keys.toList())
        assertEquals(listOf(tcp, doh, tcp), chosen.rules["+.example"])
        assertEquals(listOf(doh, tcp), chosen.rules["specific.example"])
        val filtered = GroupDnsPolicy.parse(mergeDetectedPolicy(current, source, setOf(tcp)))
        assertEquals(listOf(tcp), filtered.servers)
        assertEquals(listOf(tcp, tcp), filtered.rules["+.example"])
        assertEquals(listOf(tcp), filtered.rules["specific.example"])
    }

    @Test fun detectKeepsUnlistedManualResolversInPlaceAndAddsOnlyCheckedCandidates() {
        val current = "https://manual.example/path\n$regular"
        assertEquals("$current\n$policy", mergeDetectedDoh(current, "$regular\n$policy", setOf(regular, policy)))
        assertEquals("https://manual.example/path\n$policy", mergeDetectedDoh(current, policy, setOf(regular, policy)))
        assertEquals("https://manual.example/path\n$policy\n$regular", mergeDetectedDoh(current, "$policy\n$regular", setOf(regular, policy)))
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

    @Test fun explicitValuesPreselectAndDuplicateRowsShareOneEndpoint() {
        val selection = GroupDnsCandidateSelection(profile, "$regular\n$invalid\n")
        assertEquals(listOf(regular), selection.chosen.toList())
        selection.setChecked(longPolicy, true)
        selection.setChecked(longPolicy, false)
        selection.setChecked(invalid, true)
        selection.setChecked(policy, true)
        selection.setChecked(longPolicy, true)
        assertEquals(listOf(regular, policy, longPolicy), selection.chosen.toList())
    }

    @Test fun managerCanRemoveSelectedCandidatesButAnUntouchedEmptyPickerCannotClear() {
        val selection = GroupDnsCandidateSelection(profile, "")
        assertTrue(selection.chosen.isEmpty())
        assertFalse(selection.canConfirm(allowEmpty = true))
        assertFalse(selection.canConfirm(allowEmpty = false))
        val existing = GroupDnsCandidateSelection(profile, regular)
        existing.setChecked(regular, false)
        assertTrue(existing.canConfirm(allowEmpty = true))
        assertFalse(existing.canConfirm(allowEmpty = false))
    }

    @Test fun loopbackAndGlobalDefaultsLeavePickerUncheckedUnlessExplicitlySelected() {
        val text = """
            proxies: [{server: entry.example}]
            dns:
              enable: true
              listen: ':7874'
              proxy-server-nameserver: ['udp://127.0.0.1:7874']
              nameserver: [$regular]
              fallback: [$policy]
              default-nameserver: [$longPolicy]
        """.trimIndent()
        val parsed = io.nekohasekai.sagernet.group.ClashDnsCandidates.parseOrScanInteractive(text)
        assertEquals(Status.SELF_REFERENCE, parsed.rows.first().status)
        val draft = GroupDnsEditorDraft(null, "", true, null, "")
        assertFalse(draft.doh.autofill(detectedDohDraft(parsed)))
        assertTrue(GroupDnsCandidateSelection(parsed, draft.doh.text).chosen.isEmpty())
        assertEquals(listOf(regular), GroupDnsCandidateSelection(parsed, regular).chosen.toList())
    }

    @Test fun sharedPrivatePolicyIsPreselectedWithoutSilentlyAdoptingIt() {
        val text = """
            proxies: [{server: actual-node.example}]
            dns:
              enable: true
              nameserver: [https://doh.pub/dns-query, https://dns.alidns.com/dns-query]
              nameserver-policy:
                normal.example: [$longPolicy, $policy]
                pro.example: [$longPolicy, $policy]
        """.trimIndent()
        val parsed = io.nekohasekai.sagernet.group.ClashDnsCandidates.parse(text)
        assertTrue(parsed.auto.isEmpty())
        assertEquals(listOf(longPolicy, policy), parsed.recommended)
        val draft = GroupDnsEditorDraft(null, "", true, null, "")
        assertTrue(draft.doh.autofill(recommendedDohDraft(parsed)))
        assertFalse(draft.hasChanges)
        assertEquals(listOf(longPolicy, policy), GroupDnsCandidateSelection(parsed, "", true).chosen.toList())
        assertEquals(listOf(policy), GroupDnsCandidateSelection(parsed, policy, true).chosen.toList())
        draft.doh.clear()
        assertTrue(GroupDnsCandidateSelection(parsed, draft.doh.text, draft.doh.canAutofill).chosen.isEmpty())

        val conflicting = text.replace("pro.example: [$longPolicy, $policy]", "pro.example: [$policy, $longPolicy]")
        assertTrue(io.nekohasekai.sagernet.group.ClashDnsCandidates.parse(conflicting).recommended.isEmpty())
        val mixed = text.replace(policy, "https://doh.pub/dns-query")
        assertTrue(io.nekohasekai.sagernet.group.ClashDnsCandidates.parse(mixed).recommended.isEmpty())
    }

    @Test fun smartSelectsOrderedMatchingPolicyWithoutAdoptingOrSelectingGlobalDns() {
        val public = "https://doh.pub/dns-query"
        val text = """
            proxies: [{server: edge.nodes.example}, {server: unmatched.example}]
            dns:
              enable: true
              proxy-server-nameserver: [system]
              nameserver: [$regular]
              default-nameserver: [1.1.1.1]
              nameserver-policy:
                '+.nodes.example': [$policy, $public, $policy]
                unrelated.example: $longPolicy
        """.trimIndent()
        val parsed = ClashDnsCandidates.parse(text)
        assertEquals("", detectedDohDraft(parsed))
        assertEquals("", recommendedDohDraft(parsed))
        assertEquals(listOf(policy, public), GroupDnsCandidateSelection(parsed, "", true).chosen.toList())
        val selection = GroupDnsCandidateSelection(parsed, regular, true)
        assertEquals(listOf(regular), selection.chosen.toList())
        selection.selectSmart()
        assertEquals(listOf(policy, public), selection.chosen.toList())
        selection.clear()
        assertTrue(selection.chosen.isEmpty())

        val conflict = text.replace("unrelated.example: $longPolicy", "unmatched.example: $longPolicy")
        val local = text.replace(public, "127.0.0.1")
        val lossy = text.replace(public, "'$public#ecs=192.0.2.1/24'")
        val disabled = text.replace("enable: true", "enable: false")
        val dynamic = text.replace("'+.nodes.example':", "'geosite:example': $regular\n    '+.nodes.example':")
        listOf(conflict, local, lossy, disabled, dynamic).forEach { body ->
            val unavailable = GroupDnsCandidateSelection(ClashDnsCandidates.parse(body), regular)
            unavailable.selectSmart()
            assertTrue(unavailable.chosen.isEmpty())
        }
    }
}
