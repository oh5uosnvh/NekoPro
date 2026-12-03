package io.nekohasekai.sagernet.ui

import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatImageView
import androidx.appcompat.widget.AppCompatTextView
import androidx.appcompat.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.core.widget.NestedScrollView
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.AppBarLayout
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.template.BuiltInTemplates
import io.nekohasekai.sagernet.template.BuiltInTemplates.Kind
import io.nekohasekai.sagernet.template.TemplateText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream

class BuiltInTemplatesFragment : ToolbarFragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val context = inflater.context
        val inset = context.editorDp(16)
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(context.editorColor(R.color.pre26_card_canvas))
            addView(AppBarLayout(context).apply {
                id = R.id.appbar
                setBackgroundColor(Color.TRANSPARENT)
                stateListAnimator = null
                addView(Toolbar(context).apply {
                    id = R.id.toolbar
                    visibility = View.GONE
                })
                addView(LinearLayout(context).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPaddingRelative(inset, context.editorDp(12), inset, context.editorDp(12))
                    addView(context.editorIcon(R.drawable.ic_topbar_drawer, R.string.topbar_drawer_desc, capsule = true).apply {
                        id = R.id.compact_navigation_anchor
                        setOnClickListener { anchor ->
                            (activity as? MainActivity)?.showNavigationPopup(anchor)
                        }
                    }, LinearLayout.LayoutParams(context.editorDp(48), context.editorDp(48)))
                    addView(AppCompatTextView(context).apply {
                        setText(R.string.built_in_templates_title)
                        setTextColor(context.editorColor(R.color.surge_text_primary))
                        textSize = 22f
                        setTypeface(typeface, Typeface.BOLD)
                        ViewCompat.setAccessibilityHeading(this, true)
                    }, LinearLayout.LayoutParams(-1, -2).apply { marginStart = inset })
                }, AppBarLayout.LayoutParams(-1, -2))
            }, LinearLayout.LayoutParams(-1, -2))
            addView(NestedScrollView(context).apply {
                clipToPadding = false
                setPaddingRelative(inset, context.editorDp(16), inset, inset)
                ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                    view.updatePadding(bottom = inset + insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom)
                    insets
                }
                addView(templateCard(context), FrameLayout.LayoutParams(-1, -2))
            }, LinearLayout.LayoutParams(-1, 0, 1f))
        }
    }

    private fun templateCard(context: Context) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = editorShape(context.editorColor(R.color.pre26_card_surface),
            resources.getDimension(R.dimen.ui_unified_card_radius))
        clipToOutline = true
        val inset = context.editorDp(16)
        val rowMinimum = context.editorDp(60)
        templateOrder.forEachIndexed { index, kind ->
            if (index > 0) addView(View(context).apply {
                setBackgroundColor(context.editorColor(R.color.pre26_card_outline))
            }, LinearLayout.LayoutParams(-1, 1).apply {
                marginStart = inset
                marginEnd = inset
            })
            addView(LinearLayout(context).apply {
                minimumHeight = rowMinimum
                gravity = Gravity.CENTER_VERTICAL
                setPaddingRelative(inset, context.editorDp(8), inset, context.editorDp(8))
                val attrs = context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
                background = attrs.getDrawable(0)
                attrs.recycle()
                isFocusable = true
                addView(AppCompatTextView(context).apply {
                    setText(kind.titleRes)
                    setTextColor(context.editorColor(R.color.surge_text_primary))
                    textSize = 21f
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(AppCompatImageView(context).apply {
                    setImageResource(R.drawable.ic_built_in_template_chevron)
                    setColorFilter(context.editorColor(R.color.surge_text_secondary))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(context.editorDp(24), context.editorDp(24)).apply { marginStart = inset })
                setOnClickListener {
                    val manager = childFragmentManager
                    if (!manager.isStateSaved && manager.findFragmentByTag(EDITOR_TAG) == null) {
                        EditorDialog().apply {
                            arguments = Bundle().apply { putString(EDITOR_KIND, kind.name) }
                        }.showNow(manager, EDITOR_TAG)
                    }
                }
            })
        }
    }

    class EditorDialog : DialogFragment() {
        private val draft by lazy { ViewModelProvider(this)[TemplateDraft::class.java] }
        private val kind by lazy { Kind.valueOf(requireNotNull(requireArguments().getString(EDITOR_KIND))) }
        private val sheet get() = dialog as? LargeEditorSheet

        private val openDocument = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            draft.pendingDocument = uri
            importPendingDocument()
        }

        private fun importPendingDocument() {
            if (operationInProgress || draft.text == null) return
            val uri = draft.pendingDocument ?: return
            val app = requireContext().applicationContext
            edit(R.string.built_in_templates_upload_failed, {
                requireNotNull(app.contentResolver.openInputStream(uri)).use(::readTemplateText)
            }, onFailure = {
                draft.pendingDocument = null
            }) { text ->
                draft.pendingDocument = null
                replaceDraft(text)
            }
        }

        override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
            return LargeEditorSheet(
                requireActivity() as AppCompatActivity,
                kind.titleRes,
                requireParentFragment().view?.findViewById(R.id.appbar),
                R.drawable.ic_built_in_template_upload,
                R.string.built_in_templates_upload,
                withReset = true,
            ).apply {
                draft.text?.let { replaceDraft(it, draft.cursor) }
                input.doAfterTextChanged { draft.text = it.toString() }
                trash.setOnClickListener { this@EditorDialog.replaceDraft("") }
                reset?.setOnClickListener {
                    val app = context.applicationContext
                    endEditing()
                    edit(R.string.built_in_templates_read_failed, {
                        app.assets.open("built-in-templates/${kind.fileName}").use(::readTemplateText)
                    }, onSuccess = this@EditorDialog::replaceDraft)
                }
                secondary?.setOnClickListener {
                    endEditing()
                    try {
                        // Config and script MIME types vary across document providers.
                        openDocument.launch(arrayOf("*/*"))
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(context, R.string.built_in_templates_upload_failed, Toast.LENGTH_SHORT).show()
                    }
                }
                save.setOnClickListener {
                    val text = input.text.toString()
                    val app = context.applicationContext
                    edit(R.string.built_in_templates_save_failed, { BuiltInTemplates.save(app, kind, text) }) {
                        if (kind != Kind.CONFIG) (activity as? MainActivity)?.refreshTemplateOrdering()
                        dismissAllowingStateLoss()
                    }
                }
                renderBusy(draft.text == null)
            }
        }

        override fun onStart() {
            super.onStart()
            if (draft.text == null) {
                val app = requireContext().applicationContext
                edit(R.string.built_in_templates_read_failed, { BuiltInTemplates.read(app, kind) }, onFailure = {
                    dismissAllowingStateLoss()
                }) { text ->
                    replaceDraft(text)
                }
            } else {
                importPendingDocument()
            }
        }

        override fun onStop() {
            draft.cursor = sheet?.input?.selectionStart?.coerceAtLeast(0) ?: 0
            super.onStop()
        }

        private var operationInProgress = false

        private fun <T> edit(error: Int, operation: () -> T, onFailure: (() -> Unit)? = null, onSuccess: (T) -> Unit) {
            if (operationInProgress) return
            operationInProgress = true
            sheet?.renderBusy(true)
            lifecycleScope.launch {
                try {
                    val result = try {
                        withContext(Dispatchers.IO) { operation() }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        context?.let {
                            val message = (e as? BuiltInTemplates.TemplateException)?.localizedMessage(it) ?: it.getText(error)
                            Toast.makeText(it, message, Toast.LENGTH_SHORT).show()
                        }
                        onFailure?.invoke()
                        return@launch
                    }
                    onSuccess(result)
                } finally {
                    operationInProgress = false
                    sheet?.renderBusy(draft.text == null)
                }
                importPendingDocument()
            }
        }

        private fun replaceDraft(text: String) {
            draft.text = text
            draft.cursor = 0
            sheet?.apply {
                endEditing()
                replaceDraft(text)
            }
        }

        private fun LargeEditorSheet.renderBusy(busy: Boolean) {
            setDismissEnabled(!busy)
            input.isEnabled = !busy
            trash.isEnabled = !busy
            reset?.isEnabled = !busy
            secondary?.isEnabled = !busy
            save.isEnabled = !busy
        }
    }

    class TemplateDraft : ViewModel() {
        var text: String? = null
        var cursor = 0
        var pendingDocument: Uri? = null
    }

    private companion object {
        const val EDITOR_TAG = "built_in_template_editor"
        const val EDITOR_KIND = "kind"
        val templateOrder = listOf(Kind.CONFIG, Kind.REGION, Kind.FLAG, Kind.ORDER, Kind.SCRIPT)
    }
}

private fun readTemplateText(stream: InputStream): String {
    val bytes = ByteArray(TemplateText.MAX_BYTES + 1)
    var length = 0
    while (length < bytes.size) {
        val count = stream.read(bytes, length, bytes.size - length)
        if (count < 0) break
        length += count
    }
    if (length > TemplateText.MAX_BYTES) throw IOException("Template exceeds the editor size limit")
    return bytes.decodeToString(endIndex = length, throwOnInvalidSequence = true)
}

private val Kind.titleRes: Int
    get() = when (this) {
        Kind.CONFIG -> R.string.built_in_templates_config
        Kind.REGION -> R.string.built_in_templates_region
        Kind.FLAG -> R.string.built_in_templates_flag
        Kind.ORDER -> R.string.built_in_templates_order
        Kind.SCRIPT -> R.string.built_in_templates_script
    }
