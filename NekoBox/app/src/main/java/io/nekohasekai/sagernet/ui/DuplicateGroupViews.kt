package io.nekohasekai.sagernet.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.animation.LinearInterpolator
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.widget.AppCompatImageButton
import androidx.appcompat.widget.Toolbar
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.shape.ShapeAppearanceModel
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.group.DuplicateGroupScanner.Match
import io.nekohasekai.sagernet.ipinfo.AddressRedactor
import io.nekohasekai.sagernet.widget.canAnimateContent

internal fun duplicateGroupInk(context: Context): Int =
    if (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
        Configuration.UI_MODE_NIGHT_YES) Color.WHITE else Color.BLACK

private const val MATCH_PARENT = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP_CONTENT = ViewGroup.LayoutParams.WRAP_CONTENT

private fun Context.dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
internal fun String.duplicateGroupDisplayName(): String =
    if (DataStore.hideNodeAddress) AddressRedactor.scrub(this) else this

private fun Context.label(size: Float) = TextView(this).apply {
    textSize = size
    setTextColor(ContextCompat.getColor(context, R.color.surge_text_primary))
    gravity = Gravity.CENTER_VERTICAL
}

internal fun duplicateGroupSeparator(context: Context) = context.label(24f).apply {
    text = "⇅"
    gravity = Gravity.CENTER
    setTypeface(typeface, Typeface.BOLD)
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    minimumHeight = context.dp(32)
}

/** Keeps the ordinary Group RecyclerView mounted; the review owns its own lists and toolbar. */
internal class DuplicateGroupReviewViews(
    private val normalList: RecyclerView,
    private val normalToolbar: Toolbar,
    private val session: DuplicateGroupSession,
    delete: (Match) -> Unit,
) {
    private val context = normalList.context
    private val summaries = SummaryAdapter(session::openDetail, delete)
    private val summaryList = makeList(R.id.duplicate_group_result_list).apply { adapter = summaries }
    val detailList = makeList(R.id.duplicate_group_detail_list)
    private val progress = ProgressBar(context)
    private val message = context.label(16f).apply {
        gravity = Gravity.CENTER
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val scanningContent = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        addView(progress, context.dp(32), context.dp(32))
        addView(context.label(16f).apply {
            gravity = Gravity.CENTER
            setText(R.string.duplicate_group_scanning)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = context.dp(12) })
    }
    private val statusText = FrameLayout(context).apply {
        id = R.id.duplicate_group_status
        addView(message, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
        addView(scanningContent, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
    }
    private val retry = MaterialButton(context).apply {
        id = R.id.duplicate_group_rescan
        shapeAppearanceModel = shapeAppearanceModel.toBuilder()
            .setAllCornerSizes(ShapeAppearanceModel.PILL).build()
        setText(R.string.duplicate_group_rescan)
        setOnClickListener { if (session.state.value.result != DuplicateGroupSession.Result.Scanning) session.rescan() }
    }
    private val status = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPaddingRelative(context.dp(24), 0, context.dp(24), normalList.paddingBottom)
        addView(statusText, WRAP_CONTENT, WRAP_CONTENT)
        addView(retry, WRAP_CONTENT, WRAP_CONTENT)
    }
    private val panel = FrameLayout(context).apply {
        visibility = View.GONE
        addView(summaryList, MATCH_PARENT, MATCH_PARENT)
        addView(detailList, MATCH_PARENT, MATCH_PARENT)
        addView(status, MATCH_PARENT, MATCH_PARENT)
        // Consume blank-area touches rather than letting them hit the ordinary list during a swap.
        isClickable = true
        (normalList.parent as ViewGroup).addView(this, MATCH_PARENT, MATCH_PARENT)
    }
    val toolbar: Toolbar = (normalToolbar.parent as ViewGroup).let { appBar ->
        // Inflate under the same toolbar theme as the app bar; preserve the normal instance and menu.
        val wrapper = android.view.LayoutInflater.from(context).inflate(R.layout.layout_appbar, appBar, false) as ViewGroup
        val reviewBar = wrapper.findViewById<Toolbar>(R.id.toolbar)
        wrapper.removeView(reviewBar)
        reviewBar.id = R.id.duplicate_group_toolbar
        reviewBar.visibility = View.GONE
        appBar.addView(reviewBar)
        reviewBar
    }
    private var content: View? = null
    private var chrome: Boolean? = null
    private var previousDetail: Match? = null
    private var lastMatches: List<Match>? = null
    private var motion: ValueAnimator? = null
    private var settleMotion: (() -> Unit)? = null
    private var scanningStatus: Boolean? = null
    private var statusMotion: ValueAnimator? = null
    private var summaryAnchor: DuplicateGroupSession.Anchor? = null

    fun render(state: DuplicateGroupSession.State, searchOpen: Boolean) {
        // While Configuration owns the screen, keep detail mounted in the retained fragment.
        val showReview = state.showResults || state.detail != null
        val detail = state.detail
        val result = state.result
        val matches = (result as? DuplicateGroupSession.Result.Ready)?.matches.orEmpty()
        val next = when {
            !showReview -> null
            detail != null -> detailList
            matches.isNotEmpty() -> summaryList
            else -> status
        }
        if (summaryList === content && next === detailList) saveSummaryAnchor()
        if (lastMatches !== matches) {
            lastMatches = matches
            if (result == DuplicateGroupSession.Result.Scanning || !showReview) summaryAnchor = null
            summaries.submitList(matches) { restoreSummaryAnchor() }
        }
        if (detail !== previousDetail && detail != null) detailList.scrollToPosition(0)
        previousDetail = detail
        summaries.setDeleting(state.deleting)
        if (next === status) {
            val scanning = result == DuplicateGroupSession.Result.Scanning
            if (!scanning) message.setText(if (result == DuplicateGroupSession.Result.Failed)
                R.string.duplicate_group_scan_failed else R.string.duplicate_group_empty)
            // Keep an existing capsule visually fixed during a rescan; ignore repeat taps.
            val empty = result is DuplicateGroupSession.Result.Ready
            retry.isVisible = empty || (scanning && state.keepRescanCapsule)
            retry.isClickable = empty
            showScanningStatus(scanning, content === status && motion == null && status.canAnimateContent())
        } else {
            stopStatusMotion()
            scanningStatus = null
            retry.isVisible = false
        }
        if (showReview) {
            toolbar.setTitle(if (detail == null) R.string.duplicate_group_title else R.string.duplicate_group_detail_title)
            if (toolbar.navigationIcon == null) toolbar.navigationIcon = context.reviewIcon(R.drawable.baseline_arrow_back_24)
            toolbar.setNavigationContentDescription(R.string.duplicate_group_back)
            toolbar.setNavigationOnClickListener {
                if (detail == null) session.dismissResults() else session.closeDetail()
            }
            toolbar.menu.findItem(R.id.action_duplicate_group_delete_all)?.apply {
                isVisible = detail == null && matches.isNotEmpty()
                isEnabled = !state.deleting
            }
        }
        if (!showReview) summaryAnchor = null
        val modeChanged = showReview != chrome
        val contentChanged = next !== content
        if (!modeChanged && !contentChanged) return
        val outgoing = if (chrome == true) listOfNotNull(content, toolbar.takeIf { !showReview })
            else listOfNotNull(normalList, normalToolbar.takeUnless { searchOpen })
        val entering = if (showReview) listOfNotNull(next, toolbar.takeIf { chrome != true })
            else listOfNotNull(normalList, normalToolbar.takeUnless { searchOpen })
        val animate = chrome != null && outgoing.any { it.canAnimateContent() }
        chrome = showReview
        content = next
        swap(outgoing, entering, animate) {
            normalList.visibility = if (showReview) View.INVISIBLE else View.VISIBLE
            normalToolbar.isVisible = !showReview && !searchOpen
            toolbar.isVisible = showReview
            panel.isVisible = showReview
            status.isVisible = next === status
            detailList.isVisible = next === detailList
            summaryList.isVisible = next === summaryList
            if (next === summaryList) restoreSummaryAnchor()
        }
    }

    private fun showScanningStatus(scanning: Boolean, animate: Boolean) {
        val previous = scanningStatus
        if (previous == scanning) return
        stopStatusMotion()
        scanningStatus = scanning
        if (!animate || previous == null) {
            settleStatus(scanning)
            return
        }
        val outgoing = if (previous) scanningContent else message
        val incoming = if (scanning) scanningContent else message
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = UiPageMotion.TOTAL_MS
            interpolator = LinearInterpolator()
            addUpdateListener {
                val fraction = it.animatedValue as Float
                val visible = 1f - UiPageMotion.phase(fraction, enter = false)
                if (visible > 0f) {
                    UiPageMotion.apply(outgoing, visible)
                } else {
                    if (outgoing.visibility != View.INVISIBLE) outgoing.visibility = View.INVISIBLE
                    val revealed = UiPageMotion.phase(fraction, enter = true)
                    UiPageMotion.apply(incoming, revealed)
                    if (incoming.visibility != View.VISIBLE) incoming.visibility = View.VISIBLE
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (statusMotion === animation) {
                        statusMotion = null
                        settleStatus(scanning)
                    }
                }
            })
        }
        statusMotion = animator
        animator.start()
    }

    private fun settleStatus(scanning: Boolean) {
        UiPageMotion.apply(message, 1f)
        UiPageMotion.apply(scanningContent, 1f)
        message.visibility = if (scanning) View.INVISIBLE else View.VISIBLE
        scanningContent.visibility = if (scanning) View.VISIBLE else View.INVISIBLE
    }

    private fun stopStatusMotion() {
        val previous = statusMotion ?: return
        statusMotion = null
        previous.cancel()
        scanningStatus?.let(::settleStatus)
    }

    private fun swap(outgoing: List<View>, entering: List<View>, animate: Boolean, update: () -> Unit) {
        finishMotion()
        val from = outgoing.filter { it.isVisible && it !in entering }
        val to = entering.filterNot { it in outgoing }
        if (!animate || from.isEmpty()) {
            update()
            return
        }
        // Suppress the outgoing accessibility tree while its final pixels are still fading.
        val accessibility = from.map { it.importantForAccessibility }
        from.forEach { it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
        var applied = false
        fun reveal() {
            if (applied) return
            applied = true
            update()
            from.forEachIndexed { i, view ->
                view.importantForAccessibility = accessibility[i]
                UiPageMotion.apply(view, 1f)
            }
        }
        settleMotion = {
            reveal()
            to.forEach { UiPageMotion.apply(it, 1f) }
        }
        val exit = UiPageMotion.EXIT_MS
        val enter = UiPageMotion.ENTER_MS
        val animator = ValueAnimator.ofFloat(0f, (exit + enter).toFloat()).apply {
            duration = exit + enter
            interpolator = LinearInterpolator()
            addUpdateListener {
                val elapsed = it.animatedValue as Float
                if (elapsed < exit) {
                    val remaining = 1f - UiPageMotion.easing.getInterpolation(elapsed / exit)
                    from.forEach { view -> UiPageMotion.apply(view, remaining) }
                } else {
                    reveal()
                    val fraction = ((elapsed - exit) / enter).coerceIn(0f, 1f)
                    to.forEach { view -> UiPageMotion.apply(view, UiPageMotion.easing.getInterpolation(fraction)) }
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (motion === animation) finishMotion()
                }
            })
        }
        motion = animator
        animator.start()
    }

    private fun finishMotion() {
        val previous = motion
        motion = null
        previous?.cancel()
        settleMotion?.invoke()
        settleMotion = null
    }

    fun close() {
        stopStatusMotion()
        if (content === summaryList) saveSummaryAnchor()
        finishMotion()
        summaryList.adapter = null
        detailList.adapter = null
        (panel.parent as? ViewGroup)?.removeView(panel)
        (toolbar.parent as? ViewGroup)?.removeView(toolbar)
    }

    private fun makeList(id: Int) = RecyclerView(context).apply {
        this.id = id
        layoutManager = LinearLayoutManager(context)
        val padding = context.dp(8)
        setPaddingRelative(padding, padding, padding,
            context.resources.getDimensionPixelSize(R.dimen.route_group_list_bottom_padding))
        clipToPadding = false
        itemAnimator?.changeDuration = 0L
        // The normal list handles its own insets. Review lists are siblings, not overlays on its adapter.
        ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
            val bottom = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars()).bottom
            val base = context.resources.getDimensionPixelSize(R.dimen.route_group_list_bottom_padding)
            view.setPaddingRelative(padding, padding, padding, base + bottom)
            insets
        }
    }

    private fun saveSummaryAnchor() {
        val layout = summaryList.layoutManager as LinearLayoutManager
        val position = layout.findFirstVisibleItemPosition()
        val row = layout.findViewByPosition(position) ?: return
        summaryAnchor = DuplicateGroupSession.Anchor(position, layout.getDecoratedTop(row) - summaryList.paddingTop)
        session.anchor = summaryAnchor
    }

    private fun restoreSummaryAnchor() {
        val layout = summaryList.layoutManager as LinearLayoutManager
        val anchor = summaryAnchor ?: session.anchor ?: return
        if (content !== summaryList || anchor.position !in 0 until summaries.itemCount) return
        layout.scrollToPositionWithOffset(anchor.position, anchor.offset)
        summaryAnchor = null
        session.anchor = null
    }
}

private class SummaryHolder(val card: MaterialCardView, edit: (Match) -> Unit, delete: (Match) -> Unit) :
    RecyclerView.ViewHolder(card) {
    private val context = card.context
    private val primary = context.label(17f).apply {
        id = R.id.duplicate_group_primary
        setTypeface(typeface, Typeface.BOLD)
        // No pill truncation: the full name wraps before the fixed-size actions.
    }
    private val duplicates = context.label(14f).apply { id = R.id.duplicate_group_names }
    private var match: Match? = null
    private val pencil = action(R.id.duplicate_group_edit, R.drawable.ic_image_edit, R.string.duplicate_group_detail_title, edit)
    private val trash = action(R.id.duplicate_group_delete, R.drawable.ic_action_delete, R.string.duplicate_group_delete, delete)

    init {
        card.addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val padding = context.dp(12)
            setPaddingRelative(padding, 0, context.dp(4), padding)
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(primary, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(pencil, context.dp(48), context.dp(48))
                addView(trash, context.dp(48), context.dp(48))
            }, MATCH_PARENT, WRAP_CONTENT)
            addView(duplicateGroupSeparator(context), MATCH_PARENT, WRAP_CONTENT)
            addView(duplicates, MATCH_PARENT, WRAP_CONTENT)
        }, MATCH_PARENT, WRAP_CONTENT)
    }

    private fun action(id: Int, icon: Int, description: Int, click: (Match) -> Unit) =
        AppCompatImageButton(context).apply {
            this.id = id
            setImageDrawable(context.reviewIcon(icon))
            val ripple = TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true)
            if (ripple.resourceId != 0) setBackgroundResource(ripple.resourceId)
            contentDescription = context.getString(description)
            if (Build.VERSION.SDK_INT >= 26) tooltipText = contentDescription
            setOnClickListener { match?.let(click) }
        }

    fun bind(match: Match, deleting: Boolean) {
        this.match = match
        primary.text = match.primary.name.duplicateGroupDisplayName()
        val copies = match.duplicates.size
        val count = context.resources.getQuantityString(R.plurals.duplicate_group_copies, copies, copies)
        val names = match.duplicates.joinToString(" | ") { it.name.duplicateGroupDisplayName() }
        duplicates.text = context.getString(R.string.duplicate_group_summary, count, names)
        pencil.isEnabled = !deleting
        trash.isEnabled = !deleting
    }
}

private class SummaryAdapter(private val edit: (Match) -> Unit, private val delete: (Match) -> Unit) :
    ListAdapter<Match, SummaryHolder>(object : DiffUtil.ItemCallback<Match>() {
        override fun areItemsTheSame(oldItem: Match, newItem: Match) = oldItem.primary.id == newItem.primary.id
        // Actions must always hold the exact snapshot that the session currently validates.
        override fun areContentsTheSame(oldItem: Match, newItem: Match) = oldItem === newItem
    }) {
    private var deleting = false

    init { setHasStableIds(true) }

    override fun getItemId(position: Int) = getItem(position).primary.id

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SummaryHolder {
        val context = parent.context
        val card = MaterialCardView(context).apply {
            layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                setMargins(context.dp(4), context.dp(4), context.dp(4), context.dp(4))
            }
            radius = resources.getDimension(R.dimen.ui_unified_card_radius)
            cardElevation = context.dp(1).toFloat()
            strokeWidth = 0
            setCardBackgroundColor(ContextCompat.getColor(context, R.color.pre26_card_surface))
        }
        return SummaryHolder(card, edit, delete)
    }

    override fun onBindViewHolder(holder: SummaryHolder, position: Int) = holder.bind(getItem(position), deleting)

    fun setDeleting(value: Boolean) {
        if (deleting == value) return
        deleting = value
        notifyItemRangeChanged(0, itemCount)
    }
}

private fun Context.reviewIcon(id: Int) = ContextCompat.getDrawable(this, id)?.mutate()?.also {
    DrawableCompat.setTint(it, duplicateGroupInk(this))
}
