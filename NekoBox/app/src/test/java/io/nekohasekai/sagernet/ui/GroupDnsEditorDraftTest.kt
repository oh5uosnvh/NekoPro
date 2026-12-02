package io.nekohasekai.sagernet.ui

import org.junit.Assert.*
import org.junit.Test

class GroupDnsEditorDraftTest {
    private val resolver = "https://dns.example/dns-query"
    private val mapping = "node.example: 192.0.2.1"
    private fun inherited() = GroupDnsEditorDraft(null, resolver, true, null, mapping)

    @Test fun independentEditsAndDohTogglePreserveUntouchedInheritance() {
        val draft = inherited()
        assertFalse(draft.hasChanges)
        draft.dohEnabled = false
        assertTrue(draft.hasChanges)
        assertNull(draft.doh.overrideForSave)
        assertNull(draft.hosts.overrideForSave)
        draft.hosts.edit("node.example: 192.0.2.2")
        assertNull(draft.doh.overrideForSave)
        assertEquals("node.example: 192.0.2.2", draft.hosts.overrideForSave)
        draft.hosts.edit(mapping)
        draft.dohEnabled = true
        assertFalse(draft.hasChanges)
    }

    @Test fun explicitClearAndSelectionCanReplaceAnInheritedValue() {
        val draft = GroupDnsEditorDraft(null, "", true, null, mapping)
        draft.doh.clear()
        assertTrue(draft.hasChanges)
        assertEquals("", draft.doh.overrideForSave)
        draft.hosts.select(mapping, setOf("node.example"))
        assertEquals(mapping, draft.hosts.overrideForSave)
        assertEquals(setOf("node.example"), draft.hosts.lastSelection)
        draft.hosts.edit("other.example: 192.0.2.3")
        assertNull(draft.hosts.lastSelection)
    }

    @Test fun hostSwapRebaselinesOnlyHostsUsingThePersistedText() {
        val draft = inherited()
        val endpoints = "$resolver\nhttps://mirror.example/dns-query"
        draft.doh.edit(endpoints)
        draft.hosts.edit(" $mapping\n")
        draft.hosts.markSaved(mapping)
        assertEquals(mapping, draft.hosts.text)
        assertEquals(mapping, draft.hosts.overrideForSave)
        assertFalse(draft.hosts.changed)
        assertTrue(draft.hasChanges)
        assertEquals(endpoints, draft.doh.overrideForSave)
    }

    @Test fun defaultsNeverRecheckExplicitlyClearedOrEditedDoh() {
        val draft = inherited()
        assertTrue(draft.doh.shouldDefaultPolicies)
        draft.doh.select("", emptySet())
        assertFalse(draft.doh.shouldDefaultPolicies)
        draft.doh.edit(resolver)
        assertFalse(draft.doh.shouldDefaultPolicies)
        assertNull(draft.doh.overrideForSave)
        assertFalse(GroupDnsEditorDraft("", "", true, null, "").doh.shouldDefaultPolicies)
    }
}
