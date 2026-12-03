package io.nekohasekai.sagernet.ui

internal object GroupNameOrder {
    fun matchesSearch(name: String, query: String): Boolean = name.contains(query, ignoreCase = true)

    /** A drag on the normal page permutes only its visible slots. */
    fun replaceVisibleSlots(allIds: List<Long>, visibleOrder: List<Long>): List<Long> {
        val visibleIds = visibleOrder.toHashSet()
        val ordered = visibleOrder.iterator()
        return allIds.map { if (it in visibleIds) ordered.next() else it }
    }

    /** Keep the prefix through the first hit, then put the remaining hits before the misses. */
    fun <T> classify(rows: List<T>, regex: Regex, name: (T) -> String): List<T> {
        val ordered = ArrayList<T>(rows.size)
        val misses = ArrayList<T>()
        var found = false
        for (row in rows) {
            if (regex.containsMatchIn(name(row))) {
                found = true
                ordered.add(row)
            } else if (found) {
                misses.add(row)
            } else {
                ordered.add(row)
            }
        }
        ordered.addAll(misses)
        return ordered
    }
}
