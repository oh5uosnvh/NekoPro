package io.nekohasekai.sagernet.widget

import android.app.Dialog
import android.os.Bundle
import androidx.fragment.app.DialogFragment
import androidx.preference.ListPreference
import androidx.preference.ListPreferenceDialogFragmentCompat
import androidx.preference.MultiSelectListPreference
import androidx.preference.MultiSelectListPreferenceDialogFragmentCompat
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat

class BackdropListPreferenceDialog : ListPreferenceDialogFragmentCompat() {
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
        super.onCreateDialog(savedInstanceState).withDialogBackdrop()
}

class BackdropMultiSelectPreferenceDialog : MultiSelectListPreferenceDialogFragmentCompat() {
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
        super.onCreateDialog(savedInstanceState).withDialogBackdrop()
}

/** Preserve AndroidX's default dialog tag, target fragment and choice persistence. */
@Suppress("DEPRECATION")
internal fun showChoicePreferenceDialog(caller: PreferenceFragmentCompat, pref: Preference): Boolean {
    val create: () -> DialogFragment = when (pref) {
        is ListPreference -> ::BackdropListPreferenceDialog
        is MultiSelectListPreference -> ::BackdropMultiSelectPreferenceDialog
        else -> return false
    }
    val manager = caller.parentFragmentManager
    val tag = "androidx.preference.PreferenceFragment.DIALOG"
    if (!manager.isStateSaved && manager.findFragmentByTag(tag) == null) {
        create().apply {
            arguments = Bundle().apply { putString("key", pref.key) }
            setTargetFragment(caller, 0)
        }.show(manager, tag)
    }
    return true
}
