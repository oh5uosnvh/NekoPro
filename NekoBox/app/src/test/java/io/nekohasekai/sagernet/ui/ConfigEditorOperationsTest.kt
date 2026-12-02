package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConfigEditorOperationsTest {
    @Test
    fun searchWrapsBothWaysAndMatchesLiteralText() {
        val value = "β[a]\r\n[a]"
        assertEquals(6, ConfigEditorSearch.match(value, "[a]", 4, backwards = false))
        assertEquals(1, ConfigEditorSearch.match(value, "[a]", 9, backwards = false))
        assertEquals(6, ConfigEditorSearch.match(value, "[a]", 0, backwards = true))
        assertEquals(1, ConfigEditorSearch.match(value, "[a]", 5, backwards = true))
        assertEquals(-1, ConfigEditorSearch.match(value, "[A]", 0, backwards = false))
        assertEquals(-1, ConfigEditorSearch.match(value, "", 0, backwards = false))
    }

    @Test
    fun replaceAllIsLiteralNonOverlappingAndOneUndoStep() {
        val original = "\uFEFFaaa\r\n# keep\r\n"
        val updated = checkNotNull(ConfigEditorSearch.replaceAll(original, "aa", "$", 30))
        assertEquals("\uFEFF\$a\r\n# keep\r\n", updated)
        val history = ConfigEditHistory()
        val replace = ConfigEditHistory.Change(0, original, updated)
        history.record(replace)
        assertEquals(ConfigEditHistory.Change(0, updated, original), history.undo())
        assertEquals(replace, history.redo())
        history.undo()
        history.record(ConfigEditHistory.Change(1, "a", "b"))
        assertNull(history.redo())
        assertNull(ConfigEditorSearch.replaceAll(original, "missing", "", 30))
    }

    @Test(expected = IllegalArgumentException::class)
    fun replacementExpansionIsBounded() {
        ConfigEditorSearch.replaceAll("aaaa", "a", "1234", 10)
    }
}
