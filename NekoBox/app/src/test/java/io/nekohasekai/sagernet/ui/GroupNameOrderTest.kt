package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.ui.GroupNameOrder.Search
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupNameOrderTest {
    private val labels = listOf("personal", "[IKU] 1", "design", "HK02", "全球直連", "HK02", "[.*]", "🇸🇬", "netflix", "business", " [IKU] 1 ")
    private fun shown(search: Search): List<Int> = GroupNameOrder.displayed(labels.indices.toList(), search, { it != 5 }, labels::get)

    @Test fun emptyInputClassifiesAllGroupsInlineInSnapshotOrderIncludingDuplicateNames() {
        val open = Search.ByName()
        assertTrue(open.canClassify)
        val result = open.classify()
        assertEquals(Search.Classified, result)
        assertEquals(listOf(1, 3, 4, 5, 7, 8, 10), shown(result))
        assertEquals(result, result.classify())
        assertEquals(labels.indices.toList(), shown(open))
        assertEquals(labels.indices.filterNot { it == 5 }, shown(Search.Closed))
    }

    @Test fun typingReplacesClassificationWithLiteralSearchAndClearingDoesNotClassify() {
        assertEquals(listOf(6), shown(Search.Classified.type(".*")))
        assertEquals(listOf(1, 10), shown(Search.Classified.type("[iku]")))
        assertEquals(emptyList<Int>(), shown(Search.Classified.type("^iku")))
        val spaces = Search.Classified.type(" ")
        assertFalse(spaces.canClassify)
        assertEquals(spaces, spaces.classify())
        assertEquals(Search.ByName(), spaces.type(""))
        assertEquals(labels.indices.toList(), shown(spaces.type("")))
    }

    @Test fun classificationCanYieldNoCards() {
        assertTrue(GroupNameOrder.displayed(listOf("business", "design", "campus"), Search.Classified, { true }, { it }).isEmpty())
    }

    @Test fun restoresTheExactModeAndTextButCloseDiscardsBoth() {
        for (state in listOf(Search.Closed, Search.Classified, Search.ByName(), Search.ByName(" [a] "))) {
            assertEquals(state, Search.restore(state.isOpen, state.query, state == Search.Classified))
        }
        assertEquals(Search.ByName("abc"), Search.restore(true, "abc", true))
        val closed = Search.restore(false, "stale", true)
        assertEquals(Search.Closed, closed.type("late callback").classify())
    }

    @Test fun dragReordersVisibleSlotsWithoutMovingTheHiddenGroup() {
        assertEquals(listOf(3L, 2L, 4L, 1L), GroupNameOrder.replaceVisibleSlots(listOf(1L, 2L, 3L, 4L), listOf(3L, 4L, 1L)))
    }
}
