package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupNameOrderTest {
    private data class Row(val id: Long, val name: String)

    @Test fun classificationUsesAllRowsEvenWhenLiteralSearchShowsNone() {
        val rows = listOf("one", "ikuuu", "three", "four", "ikuu", "six", "seven", "eight", "iku鸡哥")
            .mapIndexed { index, name -> Row(index + 1L, name) }
        val query = "^iku"
        assertTrue(rows.none { GroupNameOrder.matchesSearch(it.name, query) })

        val preview = GroupNameOrder.classify(rows, Regex(query), Row::name)
        assertEquals(listOf(1L, 2L, 5L, 9L, 3L, 4L, 6L, 7L, 8L), preview.map(Row::id))
        assertEquals((1L..9L).toList(), rows.map(Row::id)) // Cancel simply discards the preview.
    }

    @Test fun searchIsCaseInsensitiveAndMatchesLiteralNameText() {
        assertTrue(GroupNameOrder.matchesSearch("香港 [IKU]", "[iku]"))
        assertTrue(GroupNameOrder.matchesSearch("香港 [IKU]", "香港"))
        assertTrue(GroupNameOrder.matchesSearch("香港 [IKU]", ""))
        assertFalse(GroupNameOrder.matchesSearch("香港 [IKU]", "^iku"))
    }

    @Test fun classificationPreservesDuplicateNamesAndSupportsUnanchoredRegex() {
        val rows = listOf(Row(1, "pre"), Row(2, "A hit"), Row(3, "miss"), Row(4, "A hit"))
        assertEquals(listOf(1L, 2L, 4L, 3L), GroupNameOrder.classify(rows, Regex("hit"), Row::name).map(Row::id))
    }

    @Test fun zeroOneOrAllHitsLeaveTheOrderUnchanged() {
        val rows = listOf("a", "b", "c")
        for (regex in listOf(Regex("z"), Regex("b"), Regex("."))) {
            assertEquals(rows, GroupNameOrder.classify(rows, regex) { it })
        }
        assertTrue(GroupNameOrder.classify(emptyList<String>(), Regex(".")) { it }.isEmpty())
    }

    @Test fun dragReordersVisibleSlotsWithoutMovingTheHiddenGroup() {
        assertEquals(
            listOf(3L, 2L, 4L, 1L),
            GroupNameOrder.replaceVisibleSlots(listOf(1L, 2L, 3L, 4L), listOf(3L, 4L, 1L)),
        )
    }
}
