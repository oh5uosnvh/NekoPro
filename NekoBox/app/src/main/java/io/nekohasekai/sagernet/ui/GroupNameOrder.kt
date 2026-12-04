package io.nekohasekai.sagernet.ui

import java.util.regex.PatternSyntaxException

internal object GroupNameOrder {
    sealed interface Search {
        data object Closed : Search
        data class ByName(override val query: String = "") : Search

        val isOpen: Boolean get() = this != Closed
        val query: String get() = ""

        fun type(text: String): Search = if (isOpen) ByName(text) else this
    }

    data class Cluster<T>(val label: String, val members: List<T>)

    /** Each top-level regex alternative is a separate section, in the order typed. */
    fun <T> searchClusters(
        rows: List<T>, query: String, name: (T) -> String, checkActive: () -> Unit = {},
    ): List<Cluster<T>> {
        val terms = alternatives(query)
        val patterns = terms.map { term ->
            checkActive()
            try {
                Regex(term, RegexOption.IGNORE_CASE)
            } catch (_: PatternSyntaxException) {
                // Treat an unfinished expression as literal until the user completes it.
                null
            } catch (_: StackOverflowError) {
                null
            }
        }
        val matches = List(terms.size) { ArrayList<T>() }
        for (row in rows) {
            checkActive()
            val label = name(row)
            val first = terms.indices.firstOrNull { index ->
                val pattern = patterns[index]
                if (pattern == null) label.contains(terms[index], ignoreCase = true)
                else matchesSafely(pattern, label)
            }
            if (first != null) matches[first].add(row)
        }
        return terms.indices.mapNotNull { i ->
            matches[i].takeIf { it.isNotEmpty() }?.let { Cluster(terms[i], it) }
        }
    }

    private fun alternatives(query: String): List<String> = buildList {
        var start = 0
        var groupDepth = 0
        var classDepth = 0
        var quoted = false
        var index = 0
        while (index < query.length) {
            val symbol = query[index++]
            if (symbol == '\\' && index < query.length) {
                val next = query[index]
                if (!quoted || next == 'E') {
                    when {
                        !quoted && next == 'Q' -> quoted = true
                        quoted && next == 'E' -> quoted = false
                    }
                    index++
                }
            } else if (!quoted) when (symbol) {
                '[' -> classDepth++
                ']' -> if (classDepth > 0) classDepth-- else Unit
                '(' -> if (classDepth == 0) groupDepth++ else Unit
                ')' -> if (classDepth == 0 && groupDepth > 0) groupDepth-- else Unit
                '|' -> if (classDepth == 0 && groupDepth == 0) {
                    add(query.substring(start, index - 1).trim())
                    start = index
                } else Unit
            }
        }
        add(query.substring(start).trim())
    }.filter { it.isNotEmpty() }.distinct()

    /** Keep pathological expressions from doing unbounded backtracking on the UI thread. */
    private fun matchesSafely(regex: Regex, label: String): Boolean = try {
        regex.containsMatchIn(BoundedLabel(label))
    } catch (_: RegexWorkLimit) {
        false
    } catch (_: StackOverflowError) {
        false
    }

    private object RegexWorkLimit : RuntimeException() {
        // The four-argument constructor is unavailable on Android 5 and 6.
        override fun fillInStackTrace(): Throwable = this
    }
    private class BoundedLabel(private val text: String, private var left: Int = 8192) : CharSequence {
        override val length: Int get() = text.length
        override fun get(index: Int): Char {
            if (--left < 0) throw RegexWorkLimit
            return text[index]
        }
        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
            BoundedLabel(text.substring(startIndex, endIndex), left)
        override fun toString(): String = text
    }

    /** Put the search sections at the first hit, keeping all other groups in original order. */
    fun <T> stackMatches(source: List<T>, sections: List<Cluster<T>>): List<T> {
        val ordered = sections.flatMap { it.members }
        val selected = ordered.toHashSet()
        val first = source.indexOfFirst { it in selected }
        if (first < 0) return source
        return source.take(first) + ordered + source.drop(first).filterNot { it in selected }
    }

    /** A drag or classification on the normal page permutes only its visible slots. */
    fun replaceVisibleSlots(allIds: List<Long>, visibleOrder: List<Long>): List<Long> {
        val visibleIds = visibleOrder.toHashSet()
        val ordered = visibleOrder.iterator()
        return allIds.map { if (it in visibleIds) ordered.next() else it }
    }

    /** Explicit delay so six retained cards move at 0, 50, 100, 150, 200, 250 ms. */
    fun retainedMoveDelay(index: Int): Long = index * 50L
}
