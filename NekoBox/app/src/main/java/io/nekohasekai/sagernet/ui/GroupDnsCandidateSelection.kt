package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.group.ClashDnsCandidates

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
