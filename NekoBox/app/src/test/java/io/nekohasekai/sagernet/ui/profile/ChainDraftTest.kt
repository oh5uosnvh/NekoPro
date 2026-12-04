package io.nekohasekai.sagernet.ui.profile

import org.junit.Assert.assertEquals
import org.junit.Test

class ChainDraftTest {
    @Test fun oldChainsRoundTripWithoutReorderingOrTruncation() {
        for (ids in listOf(emptyList(), listOf(8L), listOf(8L, 3L), listOf(8L, 5L, 3L), listOf(8L, 5L, 1L, 3L, 11L))) {
            val draft = ChainDraft.fromSaved(ids)
            assertEquals(ids, draft.profileIds)
            assertEquals(ids, ChainDraft.restore(draft.snapshot()).profileIds)
        }
    }

    @Test fun frontAndExitCanRunWithoutTheMiddleSlot() {
        val draft = ChainDraft.fromSaved(emptyList()).replace(0, 8).replace(2, 3)
        assertEquals(listOf(8L, null, 3L), draft.slots)
        assertEquals(listOf(8L, 3L), draft.profileIds)
        assertEquals(listOf(8L, 5L, 3L), draft.add(5).profileIds)
        assertEquals(listOf(8L, 5L, 3L), draft.add(5).add(1).profileIds)
    }

    @Test fun removalAndRestorationOnlyAffectTheDraft() {
        val original = ChainDraft.fromSaved(listOf(8L, 5L, 1L, 3L))
        val draft = ChainDraft.restore(original.remove(1).remove(2).snapshot())
        assertEquals(listOf(8L, null, 3L), draft.slots)
        assertEquals(listOf(8L, 7L, 3L), draft.replace(1, 7).profileIds)
        assertEquals(listOf(8L, 5L, 1L, 3L), original.profileIds)
        assertEquals(listOf(3L, null, 8L), draft.swap(0, 2).slots)
    }
}
