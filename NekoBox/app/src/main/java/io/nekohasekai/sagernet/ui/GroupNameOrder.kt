package io.nekohasekai.sagernet.ui

internal object GroupNameOrder {
    sealed interface Search {
        data object Closed : Search
        data class ByName(override val query: String = "") : Search
        data object Classified : Search

        val isOpen: Boolean get() = this != Closed
        val query: String get() = ""
        val canClassify: Boolean get() = this is ByName && query.isEmpty()

        fun type(text: String): Search = if (isOpen) ByName(text) else this
        fun classify(): Search = if (canClassify) Classified else this

        companion object {
            fun restore(isOpen: Boolean, query: String, classified: Boolean): Search = when {
                !isOpen -> Closed
                classified && query.isEmpty() -> Classified
                else -> ByName(query)
            }
        }
    }

    // The existing IKU subscription naming convention, common aliases from the built-in
    // region/order templates, and service groups named in the built-in configuration.
    // Keep short Latin codes bounded so, e.g., "design" is not a Singapore match.
    private val presets = listOf(
        Regex("""(?:^\s*|[\[【(（]\s*)iku""", RegexOption.IGNORE_CASE),
        Regex(
            """[\x{1F1E6}-\x{1F1FF}]{2}|香港|九[龍龙]|澳[門门]|[台臺][湾灣北]|新加坡|[獅狮]城|日本|[東东]京|大阪""" +
                """|[韓韩][國国]|首[爾尔]|[美英德法][國国]|加拿大|澳大利[亞亚]|澳洲|新西[蘭兰]|[馬马][來来]西[亞亚]|泰[國国]|印尼|越南|菲律[賓宾]""" +
                """|(?<![a-z0-9])(?:hong[ -]?kong|macau|macao|taiwan|singapore|japan|korea|usa|united states""" +
                """|united kingdom|germany|france|canada|australia|new zealand|malaysia|thailand|indonesia|vietnam|philippines)(?![a-z0-9])""" +
                """|(?<![a-z0-9])(?:hkg?|sg|tw|jp|kr|us|uk|de|fr|ca|au|nz|th|vn|ph)[0-9]*(?![a-z0-9])""",
            RegexOption.IGNORE_CASE,
        ),
        Regex(
            """[節节][點点][選选][擇择]|谷歌服[務务]|[蘋苹]果服[務务]|微[軟软]服[務务]|[國国]外媒[體体]""" +
                """|[廣广]告[攔拦]截|全球直[連连]|漏[網网]之[魚鱼]""" +
                """|(?<![a-z0-9])(?:telegram|youtube|google|twitter|facebook|instagram|tiktok|netflix""" +
                """|openai|apple services|microsoft services)(?![a-z0-9])""",
            RegexOption.IGNORE_CASE,
        ),
    )

    fun matchesSearch(name: String, query: String): Boolean = name.contains(query, ignoreCase = true)

    /** An inline projection only: both search modes retain the snapshot's saved order. */
    fun <T> displayed(
        rows: List<T>,
        search: Search,
        normallyVisible: (T) -> Boolean,
        name: (T) -> String,
    ): List<T> = when (search) {
        Search.Closed -> rows.filter(normallyVisible)
        is Search.ByName -> if (search.query.isEmpty()) rows else rows.filter { matchesSearch(name(it), search.query) }
        Search.Classified -> rows.filter { row ->
            val label = name(row)
            presets.any { it.containsMatchIn(label) }
        }
    }

    /** A drag on the normal page permutes only its visible slots. */
    fun replaceVisibleSlots(allIds: List<Long>, visibleOrder: List<Long>): List<Long> {
        val visibleIds = visibleOrder.toHashSet()
        val ordered = visibleOrder.iterator()
        return allIds.map { if (it in visibleIds) ordered.next() else it }
    }

}
