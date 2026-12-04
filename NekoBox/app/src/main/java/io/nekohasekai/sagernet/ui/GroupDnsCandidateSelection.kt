package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.group.ClashDnsCandidates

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
    private val recommended = profile.recommended.filter { it in selectable }
    private val defaults = if (suggestDefaults && initialEndpoints.isBlank()) recommendedDohDraft(profile) else initialEndpoints
    private val selected = defaults.lineSequence().map(String::trim)
        .filter { it in selectable }.toCollection(linkedSetOf())
    private val allowDeselectAll = selected.isNotEmpty()

    val chosen: Set<String> get() = selected

    fun setChecked(endpoint: String, checked: Boolean) {
        if (checked && endpoint in selectable) selected.add(endpoint)
        if (!checked) selected.remove(endpoint)
    }

    fun clear() = selected.clear()

    fun selectRecommended() {
        selected.clear()
        selected.addAll(recommended)
    }

    fun canConfirm(allowEmpty: Boolean): Boolean =
        selected.isNotEmpty() || allowEmpty && allowDeselectAll
}
