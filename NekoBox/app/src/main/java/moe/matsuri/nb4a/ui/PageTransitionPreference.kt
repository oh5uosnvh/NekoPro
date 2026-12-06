package moe.matsuri.nb4a.ui

import android.content.Context
import android.content.DialogInterface
import android.text.InputType
import android.util.AttributeSet
import android.widget.EditText
import android.widget.FrameLayout
import androidx.preference.Preference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ui.PageTransitionTiming
import io.nekohasekai.sagernet.widget.withDialogBackdrop
import java.util.Locale

class PageTransitionPreference @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    Preference(context, attrs) {
    private fun display(value: Float) = String.format(Locale.US, "%.1f", value)

    init {
        summaryProvider = SummaryProvider<PageTransitionPreference> {
            context.getString(R.string.ui_page_transition_summary, display(DataStore.pageTransitionSpeed))
        }
    }

    override fun onClick() {
        val input = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setSingleLine(true)
            setText(display(DataStore.pageTransitionSpeed))
            setSelection(text.length)
        }
        val inset = (24 * context.resources.displayMetrics.density).toInt()
        val content = FrameLayout(context).apply {
            setPaddingRelative(inset, 0, inset, 0)
            addView(input, FrameLayout.LayoutParams(-1, -2))
        }
        val dialog = MaterialAlertDialogBuilder(context).setTitle(title)
            .setMessage(R.string.ui_page_transition_help).setView(content)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(android.R.string.cancel, null).create().withDialogBackdrop()
        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val value = PageTransitionTiming.parse(input.text.toString())
                if (value == null) {
                    input.error = context.getString(R.string.ui_page_transition_help)
                } else if (callChangeListener(display(value))) {
                    DataStore.pageTransitionSpeed = value
                    notifyChanged()
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }
}
