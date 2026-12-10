package io.nekohasekai.sagernet.ui

import java.text.Normalizer
import java.util.Locale

/** Name-family ordering adapted from the NekoBox-UI pre26 GroupClassification. */
internal object GroupClassification {
    private data class NameSignature(
        val exact: String,
        val exactEligible: Boolean,
        val folded: String,
        val family: String,
        val latinEligible: Boolean,
    )

    private fun normalized(value: String) =
        Normalizer.normalize(value.trim(), Normalizer.Form.NFKC).lowercase(Locale.ROOT)

    private fun compact(value: String): String = normalized(value).filter { it.isLetterOrDigit() }

    // Split before extracting substrings: adjacent descriptors such as 高速专线
    // must not produce either a longer generic key or a fragment spanning its words.
    private val descriptors = Regex("魔改|机场|网络|配置|订阅|直连|检测|备用|节点|自建|聚合|高速|流量|到期|套餐|剩余|专线|加速器?|vpn|cloud|network")
    private val hanRun = Regex("[\\p{IsHan}]{2,}")
    private val repeatedLatin = Regex("([a-z])\\1+")

    private val familySuffix = Regex("(vpn|cloud|network|机场|网络|云)$")

    private fun signature(name: String): NameSignature {
        val exact = normalized(name)
        val first = exact.takeWhile { it.isLetterOrDigit() }
        val family = first.replace(familySuffix, "")
            .replace(repeatedLatin, "$1")
        return NameSignature(
            exact = exact,
            exactEligible = descriptors.replace(exact, "").count(Char::isLetter) >= 2,
            folded = exact.filter(Char::isLetterOrDigit).replace(repeatedLatin, "$1"),
            family = family,
            latinEligible = family.count { it in 'a'..'z' } >= 2 && !descriptors.containsMatchIn(family),
        )
    }

    private fun related(a: NameSignature, b: NameSignature): Boolean {
        // Exact spellings can identify a mixed-script brand (易X) even without
        // two Han or two Latin letters. Numeric/descriptor-only labels cannot.
        if (a.exact == b.exact) return a.exactEligible
        // Han brands are handled above this fallback. Do not let a common
        // modifier or a single Han character seed a loose prefix family here.
        if (!a.latinEligible || !b.latinEligible) return false
        if (a.family == b.family) return true
        val (shorter, longer) = if (a.folded.length <= b.folded.length) a.folded to b.folded else b.folded to a.folded
        return longer.startsWith(shorter) && longer.length - shorter.length <= 4
    }

    /** Contiguous Han sequences only: punctuation/Latin gaps cannot manufacture a match. */
    private fun hanTerms(value: String): Set<String> {
        val terms = linkedSetOf<String>()
        for (match in hanRun.findAll(descriptors.replace(normalized(value), " "))) {
            val run = match.value
            for (start in run.indices) for (length in 2..minOf(24, run.length - start)) {
                terms += run.substring(start, start + length)
            }
        }
        return terms
    }

    /**
     * Indexed two-or-more-character brand matching, including middle and suffix positions.
     * Every member matches the SAME term directly, never a transitive graph edge.
     * Coverage wins over a longer descriptive suffix (蓝猫 vs 蓝猫直连); on equal
     * coverage retain the longest shared brand. Root order and duplicate IDs survive.
     */
    private fun <T> hanClusters(source: List<T>, name: (T) -> String): List<GroupNameOrder.Cluster<T>> {
        val terms = source.map { hanTerms(name(it)) }
        val index = linkedMapOf<String, MutableList<Int>>()
        terms.forEachIndexed { i, values -> values.forEach { index.getOrPut(it) { ArrayList() } += i } }
        val consumed = BooleanArray(source.size)
        val result = ArrayList<GroupNameOrder.Cluster<T>>()
        source.indices.forEach { anchor ->
            if (consumed[anchor]) return@forEach
            val options = terms[anchor].mapNotNull { term ->
                val members = index[term].orEmpty().filterNot { consumed[it] }
                if (members.size < 2) null else term to members
            }
            val chosen = options.maxWithOrNull(compareBy<Pair<String, List<Int>>> { it.second.size }
                .thenBy { it.first.length }.thenBy { -name(source[anchor]).indexOf(it.first) })
                ?: return@forEach
            chosen.second.forEach { consumed[it] = true }
            val canonical = chosen.second.firstOrNull { compact(name(source[it])) == chosen.first }
            val label = canonical?.let { name(source[it]).trim() } ?: chosen.first
            result += GroupNameOrder.Cluster(label, chosen.second.map { source[it] })
        }
        return result
    }

    /** Find directly shared Chinese brands first, then the existing bounded Latin families. */
    fun <T> namedClusters(source: List<T>, name: (T) -> String): List<GroupNameOrder.Cluster<T>> {
        if (source.size < 2) return emptyList()
        val chinese = hanClusters(source, name)
        val chineseMembers = chinese.flatMap { it.members }.toSet()
        val remaining = source.filterNot { it in chineseMembers }
        return (chinese + boundedClusters(remaining, name)).sortedBy { cluster ->
            source.indexOfFirst { it in cluster.members }
        }
    }

    private fun <T> boundedClusters(source: List<T>, name: (T) -> String): List<GroupNameOrder.Cluster<T>> {
        if (source.size < 2) return emptyList()
        val signatures = source.map { signature(name(it)) }
        val consumed = BooleanArray(source.size)
        val result = ArrayList<GroupNameOrder.Cluster<T>>()
        source.indices.forEach { anchorIndex ->
            if (consumed[anchorIndex]) return@forEach
            val initialAnchor = signatures[anchorIndex]
            val candidates = source.indices.filter { index ->
                !consumed[index] && related(initialAnchor, signatures[index])
            }
            if (candidates.size < 2) return@forEach
            // Use the shortest directly-related spelling as the family anchor;
            // all accepted spellings must match this one anchor directly.
            val canonicalIndex = candidates.minWithOrNull(
                compareBy<Int> { signatures[it].folded.length }.thenBy { it }
            ) ?: return@forEach
            val anchor = signatures[canonicalIndex]
            val memberIndexes = source.indices.filter { index ->
                !consumed[index] && related(anchor, signatures[index])
            }
            if (memberIndexes.size < 2) return@forEach
            memberIndexes.forEach { consumed[it] = true }
            result += GroupNameOrder.Cluster(
                label = name(source[canonicalIndex]).trim().ifEmpty { "(unnamed)" },
                members = memberIndexes.map { source[it] },
            )
        }
        return result
    }

    private val sequenceSuffix = Regex("""(?:[\s_#.-]*(?:v|no\.?)?[0-9]{1,4})$""")

    /** Refine only the membership already chosen by the first pass. A linked map at each
     * level keeps families and exact spellings in first-seen order, and never drops IDs. */
    fun <T> refineSections(sections: List<GroupNameOrder.Cluster<T>>, name: (T) -> String): List<GroupNameOrder.Cluster<T>> =
        sections.map { section ->
            val stacks = linkedMapOf<String, LinkedHashMap<String, MutableList<T>>>()
            for (row in section.members) {
                val label = Normalizer.normalize(name(row).trim(), Normalizer.Form.NFKC).lowercase(Locale.ROOT)
                val exact = compact(label).ifEmpty { label }
                val stem = compact(label.replace(sequenceSuffix, ""))
                val family = if (stem.count(Char::isLetter) >= 2) stem else exact
                stacks.getOrPut(family) { linkedMapOf() }.getOrPut(exact) { arrayListOf() }.add(row)
            }
            section.copy(members = stacks.values.flatMap { it.values.flatten() })
        }

    /** Return a stable order with repeated, directly-related families contiguous. */
    fun <T> stableClusterOrder(source: List<T>, clusters: List<GroupNameOrder.Cluster<T>>): List<T> {
        if (source.size < 2) return source.toList()
        if (clusters.isEmpty()) return source.toList()
        val byItem = HashMap<T, GroupNameOrder.Cluster<T>>()
        clusters.forEach { cluster -> cluster.members.forEach { byItem[it] = cluster } }
        val emitted = HashSet<GroupNameOrder.Cluster<T>>()
        val result = ArrayList<T>(source.size)
        source.forEach { item ->
            val cluster = byItem[item]
            if (cluster == null) result += item
            else if (emitted.add(cluster)) result.addAll(cluster.members)
        }
        return result
    }
}
