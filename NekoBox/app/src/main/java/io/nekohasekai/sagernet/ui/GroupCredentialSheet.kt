package io.nekohasekai.sagernet.ui

import android.os.Build
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.GroupCredentialStore
import io.nekohasekai.sagernet.group.CredentialDraft
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal fun showGroupCredentialSheet(activity: AppCompatActivity, owner: LifecycleOwner, groupId: Long,
                                      valid: () -> Boolean): LargeEditorSheet {
    val anchor: View? = if (activity is MainActivity) activity.activePageAppBar() else activity.findViewById(R.id.appbar)
    val sheet = LargeEditorSheet(activity, R.string.group_replace_credentials, anchor,
        centerTitle = true, alwaysExpanded = true)
    sheet.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    sheet.trash.visibility = View.GONE
    sheet.input.setHint(R.string.group_credentials_hint)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        sheet.input.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        sheet.input.imeOptions = sheet.input.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    }
    val cycle = SwitchCompat(activity).apply { setText(R.string.group_credentials_cycle) }
    sheet.setDetails(cycle)
    var busy = false
    var draft: CredentialDraft? = null
    fun validate() {
        draft = CredentialDraft.parse(sheet.input.text.toString(), cycle.isChecked)
        sheet.save.isEnabled = !busy && draft != null
    }
    sheet.input.doAfterTextChanged { validate() }
    cycle.setOnCheckedChangeListener { _, _ -> validate() }
    validate()
    sheet.save.setOnClickListener {
        if (!valid()) { sheet.dismiss(); return@setOnClickListener }
        val pending = draft ?: return@setOnClickListener
        if (busy) return@setOnClickListener
        busy = true
        sheet.save.isEnabled = false
        sheet.setDismissEnabled(false)
        sheet.endEditing()
        sheet.input.isEnabled = false
        cycle.isEnabled = false
        owner.lifecycleScope.launch {
            val saved = try {
                NodeCardOrderStore.awaitPending()
                valid() && GroupCredentialStore.replace(groupId, pending)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { false } // Never surface a decoder or database error containing credentials.
            if (saved || !valid()) sheet.dismiss() else {
                sheet.showNotice(R.string.group_credentials_save_failed)
                sheet.setDismissEnabled(true)
                // The group may no longer be eligible; reopen to obtain a fresh menu check.
            }
        }
    }
    val observer = object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) { sheet.dismiss() }
    }
    sheet.setOnDismissListener { owner.lifecycle.removeObserver(observer) }
    owner.lifecycle.addObserver(observer)
    sheet.show()
    return sheet
}
