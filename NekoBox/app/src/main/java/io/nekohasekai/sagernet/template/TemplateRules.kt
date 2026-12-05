package io.nekohasekai.sagernet.template

import java.text.Normalizer
import java.util.Locale

internal data class TemplateOrder(val regions: List<String>, val priority: List<String>, val protocols: List<String>)

internal class TemplateRules(
    regions: Map<String, List<String>>,
    private val flags: Map<String, String>,
    private val order: TemplateOrder,
) {
    private val regionRanks = (order.regions + regions.keys + flags.keys)
        .map(::fold).distinct().withIndex().associate { (index, region) -> region to index }
    private val protocolRanks = order.protocols.withIndex().associate { (index, protocol) -> fold(protocol) to index }
    private val keywords = order.priority.map(::fold)
    private val byFlag = flags.entries.filter { isFlag(it.value) }.associate { canonicalFlag(it.value) to it.key }
    private val tokens = HashMap<String, Int>()
    private val phrases = HashMap<String, MutableList<Phrase>>()
    private val literals = ArrayList<Pair<String, Int>>()
    private val regionNames = regions.keys.toList()

    private data class Phrase(val rest: List<String>, val rank: Int)

    init {
        regions.entries.forEachIndexed { index, (region, aliases) ->
            for (alias in (aliases + region).distinctBy(::fold)) {
                val value = fold(alias)
                if (hasHan.containsMatchIn(value)) {
                    literals.add(value to index)
                } else {
                    val parts = word.findAll(value).map { it.value }.toList()
                    when (parts.size) {
                        0 -> Unit
                        1 -> if (parts[0] !in tokens) tokens[parts[0]] = index
                        else -> phrases.getOrPut(parts[0]) { ArrayList() }.add(Phrase(parts.drop(1), index))
                    }
                }
            }
        }
        literals.sortByDescending { it.first.length }
    }

    private fun region(name: String, folded: String): String? {
        var tokenRank = Int.MAX_VALUE
        var phraseRank = Int.MAX_VALUE
        var phraseLength = 0
        val words = word.findAll(folded).map { it.value }.toList()
        for ((index, token) in words.withIndex()) {
            tokenRank = minOf(tokenRank, tokens[token] ?: Int.MAX_VALUE)
            // JP02 and SG27 are common, but an alias such as IN must never match inside a word.
            val letters = lettersAndNumber.matchEntire(token)?.groupValues?.get(1)
            if (letters != null) tokenRank = minOf(tokenRank, tokens[letters] ?: Int.MAX_VALUE)
            for (phrase in phrases[token].orEmpty()) {
                if ((phrase.rest.size > phraseLength || (phrase.rest.size == phraseLength && phrase.rank < phraseRank)) &&
                    phrase.rest.indices.all { words.getOrNull(index + 1 + it) == phrase.rest[it] }
                ) {
                    phraseLength = phrase.rest.size
                    phraseRank = phrase.rank
                }
            }
        }
        if (hasHan.containsMatchIn(folded)) {
            // Prefer the more specific alias, e.g. 白俄罗斯 over 俄罗斯.
            literals.firstOrNull { (literal, _) -> literal in folded }?.let { return regionNames[it.second] }
        }
        return regionNames.getOrNull(if (phraseLength > 0) phraseRank else tokenRank)
            ?: flagPattern.findAll(name).firstNotNullOfOrNull { byFlag[canonicalFlag(it.value)] }
    }

    fun name(name: String): String {
        if (name.isBlank() || existingFlag.containsMatchIn(name)) return name
        val folded = fold(name)
        if (isNotice(folded)) return name
        val flag = flags[region(name, folded)]?.takeIf(::isFlag) ?: return name
        return "$flag $name"
    }

    fun key(name: String, protocol: String = ""): BuiltInTemplates.SortKey {
        val folded = fold(name)
        if (isNotice(folded)) return noticeKey
        val region = region(name, folded) ?: return unknownKey
        val core = existingFlag.replace(folded, " ")
        return BuiltInTemplates.SortKey(
            regionRanks[fold(region)] ?: regionRanks.size,
            keywords.indexOfFirst { it in folded }.takeIf { it >= 0 } ?: keywords.size,
            protocolRanks[fold(protocol.trim())] ?: protocolRanks.size,
            coreSeparators.replace(core, " ").trim(),
            digits.findAll(core).map { it.value.trimStart('0').ifEmpty { "0" } }.toList(),
            core.substringBefore('|', "").trim(),
            isTunnel = tunnelLabel.containsMatchIn(core),
        )
    }

    companion object {
        private val regional = "[\\x{1F1E6}-\\x{1F1FF}]"
        private val flagPattern = Regex("$regional{2}|🏴[\\x{E0020}-\\x{E007E}]+\\x{E007F}|[🏴🏳🚩🎌🏁](?:\\uFE0F)?")
        private val existingFlag = Regex("${flagPattern.pattern}|$regional|🌐")
        private val unknownKey = BuiltInTemplates.SortKey(Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE, "", emptyList())
        private val noticeKey = BuiltInTemplates.SortKey(Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE, "", emptyList(), isNotice = true)
        private val infoPrefix = Regex("^\\s*(?:剩余流量|已用流量|总流量|套餐到期|订阅到期|流量重置|公告|官网|(?:remaining|used)\\s+traffic|(?:expires?|expiry)(?=[:：\\s]))")
        private val infoText = Regex("更新\\s*(?:下\\s*)?订阅|续费\\s*(?:官网|网址|地址|链接)|(?:售后\\s*)?qq\\s*群|(?:续费|售后|客服|官方群)\\s*[:：]")
        private val tunnelLabel = Regex("隧道|\\btunnel\\b")
        // A traffic unit such as GB is also a region alias.
        private fun isNotice(folded: String): Boolean {
            val label = existingFlag.replace(folded, " ")
            return infoPrefix.containsMatchIn(label) || infoText.containsMatchIn(label) || trafficAmount.containsMatchIn(label)
        }
        private val trafficAmount = Regex("[0-9]+(?:\\.[0-9]+)?\\s*(?:mb|gb|tb)(?![a-z0-9])")
        private const val LATIN = "a-z\\u00C0-\\u024F\\u1E00-\\u1EFF"
        private val word = Regex("[$LATIN\\p{Nd}]+")
        private val lettersAndNumber = Regex("([$LATIN]+)[0-9]+[a-z]?")
        private val hasHan = Regex("[\\u3400-\\u4DBF\\u4E00-\\u9FFF\\uF900-\\uFAFF]")
        private val coreSeparators = Regex("[0-9_\\p{Z}\\s-]+")
        private val digits = Regex("[0-9]+")

        fun fold(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        fun isFlag(text: String): Boolean = flagPattern.matches(text)
        fun canonicalFlag(text: String): String = text.replace("\uFE0F", "")
    }
}
