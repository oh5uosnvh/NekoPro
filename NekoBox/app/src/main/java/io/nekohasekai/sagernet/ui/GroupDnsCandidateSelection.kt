package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.group.ClashDnsCandidates
import io.nekohasekai.sagernet.group.GroupDnsPolicy

internal fun selectedPolicyEndpoints(current: String): String {
    if (!GroupDnsPolicy.isYaml(current)) return ""
    val policy = runCatching { GroupDnsPolicy.parse(current) }.getOrNull() ?: return ""
    return (listOf(policy.servers) + policy.serverRules.values + policy.rules.values).flatten().distinct().joinToString("\n")
}

/** Keep each source rule and its own fallback order; never save a scoped URL as a group default. */
internal fun mergeDetectedPolicy(current: String, source: GroupDnsPolicy, selected: Set<String>): String {
    val existing = when {
        GroupDnsPolicy.isYaml(current) -> GroupDnsPolicy.parse(current)
        current.isBlank() -> GroupDnsPolicy.Empty
        else -> GroupDnsPolicy(servers = current.lineSequence().map(String::trim)
            .filter(String::isNotEmpty).distinct().toList())
    }
    fun merge(saved: Map<String, List<String>>, candidates: Map<String, List<String>>) =
        linkedMapOf<String, List<String>>().apply {
            // Selection filters the chain; it must not reorder or deduplicate the source.
            candidates.forEach { (pattern, chain) ->
                chain.filter { it in selected }.takeIf { it.isNotEmpty() }?.let { put(pattern, it) }
            }
            saved.forEach { (pattern, chain) -> if (pattern !in candidates) put(pattern, chain) }
        }
    val servers = if (source.servers.isEmpty()) existing.servers else
        source.servers.filter { it in selected } + existing.servers.filterNot { it in source.servers }
    return GroupDnsPolicy(merge(existing.rules, source.rules), merge(existing.serverRules, source.serverRules),
        servers, existing.bootstrap).toEditorText()
}

/** Only the validated, node-scoped resolver chain can fill DoH automatically. */
internal fun detectedDohDraft(profile: ClashDnsCandidates.Profile): String = profile.auto.joinToString("\n")

internal fun recommendedDohDraft(profile: ClashDnsCandidates.Profile): String = profile.recommended.joinToString("\n")

/** Apply the chosen order to candidate slots while keeping unlisted manual resolvers. */
internal fun mergeDetectedDoh(current: String, chosen: String, selectable: Set<String>): String {
    val ordered = current.lineSequence().map(String::trim).filter(String::isNotEmpty).distinct().toList()
    val choices = chosen.lineSequence().map(String::trim).filter(String::isNotEmpty).distinct().toList()
    val remaining = choices.iterator()
    return buildList {
        for (endpoint in ordered) {
            if (endpoint !in selectable) add(endpoint)
            else if (remaining.hasNext()) add(remaining.next())
        }
        while (remaining.hasNext()) add(remaining.next())
    }.joinToString("\n")
}

/** One ordered selection even when the same resolver appears in several categories. */
internal class GroupDnsCandidateSelection(
    profile: ClashDnsCandidates.Profile,
    initialEndpoints: String,
    suggestDefaults: Boolean = false,
) {
    private val selectable = profile.rows.mapNotNull { it.selectable }.toSet()
    private val smart = profile.smart.filter { it in selectable }
    private val selected = if (suggestDefaults && initialEndpoints.isBlank()) smart.toCollection(linkedSetOf())
    else initialEndpoints.lineSequence().map(String::trim).filter { it in selectable }.toCollection(linkedSetOf())
    private val allowDeselectAll = selected.isNotEmpty()

    val chosen: Set<String> get() = selected

    fun setChecked(endpoint: String, checked: Boolean) {
        if (checked && endpoint in selectable) selected.add(endpoint)
        if (!checked) selected.remove(endpoint)
    }

    fun clear() = selected.clear()

    fun selectSmart() {
        selected.clear()
        selected.addAll(smart)
    }

    fun canConfirm(allowEmpty: Boolean): Boolean =
        selected.isNotEmpty() || allowEmpty && allowDeselectAll
}
