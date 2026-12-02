package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.group.ClashDnsCandidates

/** Only the validated, node-scoped resolver chain can fill DoH automatically. */
internal fun detectedDohDraft(profile: ClashDnsCandidates.Profile): String = profile.auto.joinToString("\n")

/** Applying a picker must not silently remove or move manually entered, unlisted resolvers. */
internal fun mergeDetectedDoh(current: String, chosen: String, selectable: Set<String>): String {
    val ordered = current.lineSequence().map(String::trim).filter(String::isNotEmpty).distinct().toList()
    val choices = chosen.lineSequence().map(String::trim).filter(String::isNotEmpty).distinct().toList()
    val keep = choices.toSet()
    return (ordered.filter { it !in selectable || it in keep } + choices.filterNot { it in ordered }).joinToString("\n")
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
            profile.auto.filter { it in selectable }.forEach(selected::add)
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
