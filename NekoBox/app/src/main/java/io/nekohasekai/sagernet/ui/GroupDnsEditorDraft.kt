package io.nekohasekai.sagernet.ui

/** An unchanged inherited value stays inherited, even when the other tab is edited. */
internal class GroupDnsEditorDraft(
    dohOverride: String?,
    dohText: String,
    initialEnabled: Boolean,
    hostsOverride: String?,
    hostsText: String,
) {
    val doh = Field(dohOverride, dohText)
    val hosts = Field(hostsOverride, hostsText)
    var dohEnabled = initialEnabled

    val hasChanges get() = doh.changed || hosts.changed || dohEnabled != initialDohEnabled
    private val initialDohEnabled = initialEnabled

    internal class Field(private var savedOverride: String?, savedText: String) {
        private var baseline = savedText
        var text = savedText
            private set
        var lastSelection: Set<String>? = null
            private set
        private var hasUserInput = false
        private var explicitOverride = false

        val shouldDefaultPolicies: Boolean get() = !hasUserInput && savedOverride == null
        val overrideForSave: String? get() = if (explicitOverride || text != baseline) text else savedOverride
        val changed: Boolean get() = overrideForSave != savedOverride
        val canAutofill: Boolean get() = savedOverride == null && !hasUserInput && text.isBlank()

        fun autofill(value: String): Boolean {
            if (!canAutofill || value.isBlank()) return false
            text = value
            return true
        }

        fun edit(value: String) {
            text = value
            lastSelection = null
            hasUserInput = true
            explicitOverride = false
        }

        fun clear() {
            edit("")
            explicitOverride = true
        }

        fun select(value: String, selection: Set<String>) {
            text = value
            lastSelection = selection
            hasUserInput = true
            explicitOverride = true
        }

        fun markSaved(value: String) {
            savedOverride = value
            baseline = value
            text = value
            explicitOverride = false
        }
    }
}
