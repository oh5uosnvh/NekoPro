package io.nekohasekai.sagernet.ui

/** Change records use UTF-16 offsets, like Android's Editable. */
internal class ConfigEditHistory {
    data class Change(val start: Int, val before: String, val after: String) {
        val size get() = before.length + after.length
    }

    private val undo = ArrayDeque<Change>()
    private val redo = ArrayDeque<Change>()
    private var undoSize = 0
    val canUndo get() = undo.isNotEmpty()
    val canRedo get() = redo.isNotEmpty()

    fun clear() {
        undo.clear()
        redo.clear()
        undoSize = 0
    }

    fun record(change: Change) {
        if (change.before == change.after) return
        redo.clear()
        if (change.size > MAX_CHARS) {
            clear()
            return
        }
        pushUndo(change)
    }

    private fun pushUndo(change: Change) {
        while (undo.size >= 100 || undoSize + change.size > MAX_CHARS) undoSize -= undo.removeFirst().size
        undo.addLast(change)
        undoSize += change.size
    }

    fun undo(): Change? = undo.removeLastOrNull()?.let {
        undoSize -= it.size
        redo.addLast(it)
        Change(it.start, it.after, it.before)
    }

    fun redo(): Change? = redo.removeLastOrNull()?.also(::pushUndo)

    companion object {
        private const val MAX_CHARS = 16 * 1024 * 1024
    }
}

internal object ConfigEditorSearch {
    fun match(text: CharSequence, query: String, from: Int, backwards: Boolean): Int {
        if (query.isEmpty()) return -1
        val last = text.length - query.length
        if (last < 0) return -1
        if (backwards) {
            for (index in minOf(from, last) downTo 0) if (matchesAt(text, query, index)) return index
            for (index in last downTo (from + 1).coerceAtLeast(0)) if (matchesAt(text, query, index)) return index
        } else {
            for (index in from.coerceAtLeast(0)..last) if (matchesAt(text, query, index)) return index
            for (index in 0..minOf(from - 1, last)) if (matchesAt(text, query, index)) return index
        }
        return -1
    }

    fun matchesAt(text: CharSequence, query: String, start: Int): Boolean =
        query.isNotEmpty() && start >= 0 && start <= text.length - query.length &&
            text.regionMatches(start, query, 0, query.length)

    /** Replace non-overlapping matches left to right. A limit bounds edits before allocating output. */
    fun replaceAll(text: String, query: String, replacement: String, maxLength: Int): String? {
        if (query.isEmpty()) return null
        var match = text.indexOf(query)
        if (match < 0) return null
        val result = StringBuilder(minOf(text.length, maxLength))
        var consumed = 0
        while (match >= 0) {
            require(result.length.toLong() + match - consumed + replacement.length <= maxLength)
            result.append(text, consumed, match).append(replacement)
            consumed = match + query.length
            match = text.indexOf(query, consumed)
        }
        require(result.length.toLong() + text.length - consumed <= maxLength)
        return result.append(text, consumed, text.length).toString()
    }
}
