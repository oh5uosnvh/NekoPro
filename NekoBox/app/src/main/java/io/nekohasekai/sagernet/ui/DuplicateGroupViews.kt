package io.nekohasekai.sagernet.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.Toolbar
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.group.DuplicateGroupScanner.Match
import io.nekohasekai.sagernet.group.DuplicateGroupScanner.Member
import io.nekohasekai.sagernet.ipinfo.AddressRedactor
import io.nekohasekai.sagernet.widget.MenuAppearance
import io.nekohasekai.sagernet.widget.ThemedChoiceStyle
import io.nekohasekai.sagernet.widget.showWithDialogBackdrop
import io.nekohasekai.sagernet.widget.withDialogBackdrop

internal fun duplicateGroupInk(context: Context): Int =
    if (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
        Configuration.UI_MODE_NIGHT_YES) Color.WHITE else Color.BLACK

private fun Context.dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
private fun Context.label(size: Float) = TextView(this).apply {
    textSize = size
    setTextColor(ContextCompat.getColor(context, R.color.surge_text_primary))
    gravity = Gravity.CENTER_VERTICAL
}

/** The name may ellipsize independently of the bold middot and count. */
private fun Context.memberPill(
    member: Member, selected: Boolean, nameWidthDp: Int? = null, click: (View) -> Unit,
): LinearLayout {
    val name = if (DataStore.hideNodeAddress) AddressRedactor.scrub(member.name) else member.name
    return LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(48)
        setPaddingRelative(dp(12), 0, dp(12), 0)
        background = ThemedChoiceStyle.itemCard(context, selected)
        isSelected = selected
        isFocusable = true
        contentDescription = context.getString(R.string.duplicate_group_member_label, name, member.count)
        addView(context.label(15f).apply {
            text = name
            setSingleLine()
            ellipsize = TextUtils.TruncateAt.END
            if (nameWidthDp != null) maxWidth = dp(nameWidthDp)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(if (nameWidthDp == null) 0 else ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT, if (nameWidthDp == null) 1f else 0f))
        addView(context.label(15f).apply {
            text = "·"
            setTypeface(typeface, Typeface.BOLD)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        addView(context.label(15f).apply {
            text = java.text.NumberFormat.getIntegerInstance().format(member.count)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        setOnClickListener(click)
    }
}

private fun Context.copiesPill(count: Int, click: (View) -> Unit) = label(13f).apply {
    id = R.id.duplicate_group_copies_button
    text = resources.getQuantityString(R.plurals.duplicate_group_copies, count, count)
    minHeight = dp(48)
    maxWidth = dp(136)
    maxLines = 2
    ellipsize = TextUtils.TruncateAt.END
    gravity = Gravity.CENTER
    setPaddingRelative(dp(8), 0, dp(8), 0)
    background = ThemedChoiceStyle.itemCard(context, true)
    isFocusable = true
    setOnClickListener(click)
}

/** Focusable and window-bounded; uses the group picker's panel, row padding and selected outline. */
internal class DuplicateGroupPopup {
    private var popup: PopupWindow? = null
    internal var list: RecyclerView? = null
        private set

    fun close() {
        popup?.dismiss()
        popup = null
        list = null
    }

    fun show(anchor: View, match: Match, selectedId: Long?, select: (Long) -> Unit) {
        close()
        if (!anchor.isAttachedToWindow || !anchor.isShown || match.duplicates.isEmpty()) return
        val context = anchor.context
        val rows = RecyclerView(context).apply {
            id = R.id.duplicate_group_popup_list
            layoutManager = LinearLayoutManager(context)
            setPadding(context.dp(12), context.dp(6), context.dp(12), context.dp(6))
            itemAnimator = null
            adapter = DuplicateGroupRowAdapter(match.duplicates) { member ->
                context.memberPill(member, member.id == selectedId) {
                    close()
                    select(member.id)
                }
            }
        }
        val window = PopupWindow(rows, minOf(context.dp(240), ThemedChoiceStyle.maximumPopupWidth(context)),
            ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
            isOutsideTouchable = true
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = context.dp(8).toFloat()
        }
        rows.background = MenuAppearance.popupBackground(context)
        rows.clipToOutline = true
        val gap = context.dp(4)
        window.height = minOf(window.getMaxAvailableHeight(anchor, gap).coerceAtLeast(1),
            context.dp(12) + context.dp(48) * match.duplicates.size.coerceAtMost(12))
        window.setOnDismissListener {
            if (popup === window) {
                popup = null
                list = null
            }
        }
        popup = window
        list = rows
        try {
            window.showAsDropDown(anchor, 0, gap, Gravity.END)
        } catch (_: android.view.WindowManager.BadTokenException) {
            // The modal/Activity can detach after a row click and before WindowManager adds it.
            close()
        }
    }
}

private class DuplicateGroupRowAdapter<T>(
    private val rows: List<T>,
    private val content: (T) -> View,
) : RecyclerView.Adapter<DuplicateGroupRowAdapter.Holder>() {
    class Holder(val row: LinearLayout) : RecyclerView.ViewHolder(row)

    override fun getItemCount() = rows.size
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(LinearLayout(parent.context).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    })
    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.row.removeAllViews()
        holder.row.addView(content(rows[position]), ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
}

internal class DuplicateGroupResults(
    private val context: Context,
    private val session: DuplicateGroupSession,
    private val select: (Match, Long) -> Unit,
) {
    private val popup = DuplicateGroupPopup()
    private var rendered: DuplicateGroupSession.State? = null
    internal var dialog: AlertDialog? = null
        private set
    internal val popupList get() = popup.list
    internal var confirm: AlertDialog? = null
        private set
    private var resultsList: RecyclerView? = null

    fun close(remember: Boolean = true) {
        popup.close()
        confirm?.dismiss()
        confirm = null
        if (remember) saveAnchor()
        resultsList = null
        rendered = null
        dialog?.setOnDismissListener(null)
        dialog?.dismiss()
        dialog = null
    }

    private fun saveAnchor() {
        val list = resultsList ?: return
        val layout = list.layoutManager as? LinearLayoutManager ?: return
        val position = layout.findFirstVisibleItemPosition()
        val first = layout.findViewByPosition(position) ?: return
        session.anchor = DuplicateGroupSession.Anchor(position, layout.getDecoratedTop(first) - list.paddingTop)
    }

    fun render(state: DuplicateGroupSession.State) {
        if (!state.showResults) {
            close()
            return
        }
        if (rendered == state && dialog?.isShowing == true) return
        close(remember = state.result != DuplicateGroupSession.Result.Scanning)
        rendered = state
        val result = state.result
        val builder = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.duplicate_group_title)
            .setNegativeButton(android.R.string.cancel, null)
        if (result == DuplicateGroupSession.Result.Scanning) {
            builder.setView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPaddingRelative(context.dp(24), context.dp(16), context.dp(24), context.dp(16))
                addView(ProgressBar(context), context.dp(28), context.dp(28))
                addView(context.label(15f).apply {
                    setText(R.string.duplicate_group_scanning)
                    setPaddingRelative(context.dp(12), 0, 0, 0)
                })
            })
        } else {
            if (result is DuplicateGroupSession.Result.Ready && result.matches.isNotEmpty()) {
                val layout = LinearLayoutManager(context)
                val matches = result.matches
                resultsList = RecyclerView(context).apply {
                    id = R.id.duplicate_group_result_list
                    layoutManager = layout
                    itemAnimator = null
                    setPadding(context.dp(16), context.dp(4), context.dp(16), context.dp(4))
                    adapter = DuplicateGroupRowAdapter(matches) { match -> resultRow(match) }
                    session.anchor?.takeIf { it.position in matches.indices }?.let {
                        layout.scrollToPositionWithOffset(it.position, it.offset)
                    }
                }
                val height = minOf(context.dp(56) * matches.size.coerceAtMost(10) + context.dp(8),
                    (context.resources.displayMetrics.heightPixels * .52f).toInt())
                builder.setView(LinearLayout(context).apply {
                    addView(resultsList, ViewGroup.LayoutParams.MATCH_PARENT, height)
                })
            } else {
                builder.setMessage(if (result == DuplicateGroupSession.Result.Failed) R.string.duplicate_group_scan_failed
                    else R.string.duplicate_group_empty)
            }
            builder.setNeutralButton(R.string.duplicate_group_rescan, null)
            if (state.hidden.isNotEmpty()) builder.setPositiveButton(R.string.duplicate_group_restore, null)
            else if (result is DuplicateGroupSession.Result.Ready && result.matches.isNotEmpty()) {
                builder.setPositiveButton(R.string.duplicate_group_hide, null)
            }
        }
        dialog = builder.create().withDialogBackdrop().apply {
            setOnDismissListener {
                close()
                session.dismissResults()
            }
            show()
            getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener { session.rescan() }
            getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                if (state.hidden.isNotEmpty()) session.clearFilter()
                else if (result is DuplicateGroupSession.Result.Ready) confirmHide(result)
            }
        }
    }

    private fun resultRow(match: Match) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = context.dp(56)
        val primary = context.memberPill(match.primary, true) { select(match, match.primary.id) }.apply {
            id = R.id.duplicate_group_primary
        }
        addView(primary, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = context.dp(6)
        })
        addView(context.copiesPill(match.duplicates.size) { anchor ->
            popup.show(anchor, match, null) { select(match, it) }
        })
    }

    private fun confirmHide(result: DuplicateGroupSession.Result.Ready) {
        popup.close()
        confirm = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.duplicate_group_hide)
            .setMessage(R.string.duplicate_group_confirm_hide)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ -> session.hideDuplicates(result) }
            .showWithDialogBackdrop()
    }
}

internal class DuplicateGroupToolbar(private val toolbar: Toolbar) {
    private val popup = DuplicateGroupPopup()
    private var row: LinearLayout? = null
    internal val popupList get() = popup.list

    fun closePopup() = popup.close()

    fun close() {
        closePopup()
        row?.let(toolbar::removeView)
        row = null
    }

    fun render(browse: DuplicateGroupSession.Browse, back: () -> Unit, select: (Match, Long) -> Unit) {
        close()
        val context = toolbar.context
        toolbar.visibility = View.VISIBLE
        toolbar.title = null
        toolbar.subtitle = null
        toolbar.navigationIcon = ContextCompat.getDrawable(context, R.drawable.baseline_arrow_back_24)?.mutate()?.also {
            DrawableCompat.setTint(it, duplicateGroupInk(context))
        }
        toolbar.setNavigationContentDescription(R.string.duplicate_group_back)
        toolbar.setNavigationOnClickListener { back() }
        val match = browse.match
        row = LinearLayout(context).apply {
            id = R.id.duplicate_group_browse_bar
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPaddingRelative(0, 0, context.dp(6), 0)
            val nameWidth = (context.resources.configuration.screenWidthDp - 222).coerceIn(20, 144)
            val primary = context.memberPill(match.primary, true, nameWidthDp = nameWidth) {
                select(match, match.primary.id)
            }.apply {
                id = R.id.duplicate_group_primary
                isSelected = browse.groupId == match.primary.id
            }
            addView(primary, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = context.dp(6) })
            addView(context.copiesPill(match.duplicates.size) { anchor ->
                popup.show(anchor, match, browse.groupId) { select(match, it) }
            })
        }.also {
            toolbar.addView(it, Toolbar.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END or Gravity.CENTER_VERTICAL))
        }
    }
}
