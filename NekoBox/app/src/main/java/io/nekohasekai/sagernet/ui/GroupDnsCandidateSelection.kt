package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.group.ClashDnsCandidates

/** Prefer a proven node resolver, then structured encrypted DNS from the profile. */
internal fun detectedDohDraft(profile: ClashDnsCandidates.Profile): String {
    fun encrypted(endpoint: String) = endpoint.startsWith("https://", true) || endpoint.startsWith("h3://", true)
    val automatic = profile.auto.filter(::encrypted)
    if (automatic.isNotEmpty()) return automatic.distinct().joinToString("\n")
    if (profile.malformed) return ""
    return profile.rows.filter { row ->
        row.category != ClashDnsCandidates.Category.SCANNED ||
            row.selectable?.substringBefore('#')?.endsWith("/dns-query", ignoreCase = true) == true
    }.mapNotNull { it.selectable }.filter(::encrypted).distinct().joinToString("\n")
}

/** One ordered selection even when the same resolver appears in several categories. */
internal class GroupDnsCandidateSelection(
    profile: ClashDnsCandidates.Profile,
    initialEndpoints: String,
    selectPolicies: Boolean,
) {
    private val selectable = profile.rows.mapNotNull { it.selectable }.toSet()
    private val selected = initialEndpoints.lineSequence().map(String::trim)
        .filter { it in selectable }.toCollection(linkedSetOf())

    init {
        if (selectPolicies) {
            profile.rows.filter { it.category.policy }.mapNotNull { it.selectable }.forEach(selected::add)
        }
    }

    val chosen: Set<String> get() = selected

    fun setChecked(endpoint: String, checked: Boolean) {
        if (checked && endpoint in selectable) selected.add(endpoint)
        if (!checked) selected.remove(endpoint)
    }

    fun canConfirm(allowEmpty: Boolean): Boolean =
        selected.isNotEmpty() || allowEmpty && selectable.isNotEmpty()
}
