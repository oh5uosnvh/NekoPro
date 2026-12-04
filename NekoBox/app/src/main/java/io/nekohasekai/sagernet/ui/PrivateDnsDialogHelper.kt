package io.nekohasekai.sagernet.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatButton
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.group.ClashDnsCandidates
import io.nekohasekai.sagernet.group.GroupDnsManagement
import io.nekohasekai.sagernet.group.GroupHosts
import io.nekohasekai.sagernet.group.SubscriptionConfigStore
import io.nekohasekai.sagernet.ui.GroupDnsTargetPolicy.Target
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColour
import io.nekohasekai.sagernet.widget.ReferenceSwitch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One editor for a group's DoH and Hosts, with the subscription DNS candidate picker shared. */
object PrivateDnsDialogHelper {
    private const val DIALOG_PADDING_DP = 20

    fun showForCurrentGroup(fragment: Fragment, hosts: Boolean = false, onSaved: (() -> Unit)? = null, groupId: Long? = null) {
        val activity = fragment.activity as? AppCompatActivity ?: return
        val owner = fragment.viewLifecycleOwnerLiveData.value ?: return
        val selectedId = groupId ?: DataStore.selectedGroup
        owner.lifecycleScope.launch {
            val selected = withContext(Dispatchers.IO) {
                SagerDatabase.groupDao.getById(selectedId)?.takeIf(GroupDnsTargetPolicy::eligible)?.let { loadTarget(it) }
            }
            fun canShow() = fragment.viewLifecycleOwnerLiveData.value === owner && !activity.isFinishing && !activity.isDestroyed
            if (!canShow()) return@launch
            if (selected != null && GroupDnsTargetPolicy.hasContent(selected.target)) {
                presentManagerDialog(activity, selected, hosts, autoInspectDns = false, onSaved = onSaved)
                return@launch
            }
            showGroupChoices(activity, owner) { group ->
                if (canShow()) showGroupEditor(activity, group.id, hosts, autoInspectDns = false, onSaved = onSaved)
            }
        }
    }

    private fun showGroupChoices(activity: AppCompatActivity, owner: LifecycleOwner, onChosen: (ProxyGroup) -> Unit) {
        val rows = candidateRows(activity)
        val picker = BottomChoiceSheet(
            activity, R.string.group_dns_manager_title, rows,
            subtitle = activity.getText(R.string.group_dns_manager_pick),
            anchor = activity.dnsSheetAnchor(),
            heightFraction = 0.84f,
        )
        val status = AppCompatTextView(activity).apply {
            setText(R.string.group_dns_manager_searching_groups)
            setPadding(0, activity.editorDp(8), 0, activity.editorDp(8))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        rows.addView(status)
        val observer = object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) { picker.dismiss() }
        }
        owner.lifecycle.addObserver(observer)
        picker.show()
        val discovery = owner.lifecycleScope.launch {
            val candidates = withContext(Dispatchers.IO) {
                SagerDatabase.groupDao.allGroups().filter { group ->
                    ensureActive()
                    GroupDnsTargetPolicy.eligible(group) && try {
                        hasMatchingCachedYaml(group)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // An unreadable profile must not prevent other local groups from appearing.
                        false
                    }
                }
            }
            if (!picker.isShowing) return@launch
            if (candidates.isEmpty()) {
                status.setText(R.string.group_dns_manager_no_groups)
                return@launch
            }
            rows.removeView(status)
            candidates.chunked(2).forEachIndexed { index, pair ->
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    for ((column, group) in pair.withIndex()) {
                        addView(themePill(activity, group.displayName()).apply {
                            setOnClickListener {
                                picker.dismiss()
                                onChosen(group)
                            }
                        }, LinearLayout.LayoutParams(0, activity.editorDp(48), 1f).apply {
                            if (column == 0) marginEnd = activity.editorDp(8)
                        })
                    }
                    if (pair.size == 1) addView(View(activity), LinearLayout.LayoutParams(0, 0, 1f))
                }
                rows.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = activity.editorDp(8) })
                row.alpha = 0f
                row.translationY = activity.editorDp(22).toFloat()
                row.animate().alpha(1f).translationY(0f).setDuration(220)
                    .setStartDelay(index.coerceAtMost(5) * 32L).setInterpolator(DecelerateInterpolator()).start()
            }
        }
        picker.setOnDismissListener {
            discovery.cancel()
            owner.lifecycle.removeObserver(observer)
        }
    }

    /** Node-menu group choices already resolved by the caller; no discovery or filtering here. */
    internal fun showTargetChoices(
        activity: AppCompatActivity,
        title: Int,
        labels: Array<out CharSequence>,
        onChosen: (Int) -> Unit,
    ) {
        val rows = candidateRows(activity)
        val picker = BottomChoiceSheet(activity, title, rows, anchor = activity.dnsSheetAnchor())
        labels.forEachIndexed { index, label ->
            rows.addView(themePill(activity, label, filled = false).apply {
                wrapCandidate()
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                minimumHeight = activity.editorDp(48)
                setOnClickListener {
                    picker.dismiss()
                    onChosen(index)
                }
            }, LinearLayout.LayoutParams(-1, -2))
        }
        picker.show()
    }

    private fun AppCompatActivity.dnsSheetAnchor(): View? =
        if (this is MainActivity) activePageAppBar() else findViewById(R.id.appbar)

    /** Inspect the editor's draft when supplied, without saving the source. */
    fun showManagerForGroup(
        activity: AppCompatActivity,
        groupId: Long,
        autoInspectDns: Boolean = false,
        onSaved: (() -> Unit)? = null,
        draftSource: String? = null,
    ) = showGroupEditor(activity, groupId, false, autoInspectDns, onSaved, draftSource)

    private fun showGroupEditor(
        activity: AppCompatActivity,
        groupId: Long,
        hosts: Boolean,
        autoInspectDns: Boolean,
        onSaved: (() -> Unit)?,
        draftSource: String? = null,
    ) {
        activity.lifecycleScope.launch {
            val target = withContext(Dispatchers.IO) {
                SagerDatabase.groupDao.getById(groupId)?.let { loadTarget(it, draftSource) }
            }
            if (target == null || activity.isFinishing || activity.isDestroyed) return@launch
            presentManagerDialog(activity, target, hosts, autoInspectDns, onSaved)
        }
    }

    private class EditorTarget(
        val target: Target,
        val source: LocalGroupDnsSource?,
        val dnsNodes: List<String>,
        val hostsNodes: List<String>,
    )

    private fun hasMatchingCachedYaml(group: ProxyGroup): Boolean {
        val source = LocalGroupDnsSource.parse(SubscriptionConfigStore.read(group.id)?.content) ?: return false
        val addresses = GroupDnsManagement.nodeAddresses(group.id)
        val dnsNodes = if (group.type == GroupType.BASIC && source.inlineNodes.isNotEmpty()) source.inlineNodes else addresses
        return source.hasMatchingSettings(dnsNodes, addresses)
    }

    private fun loadTarget(group: ProxyGroup, draftSource: String? = null): EditorTarget {
        val source = LocalGroupDnsSource.parse(draftSource ?: SubscriptionConfigStore.read(group.id)?.content)
        val addresses = when {
            source == null -> emptyList()
            draftSource != null -> source.inlineNodes
            else -> GroupDnsManagement.nodeAddresses(group.id)
        }
        val dnsNodes = if (group.type == GroupType.BASIC && !source?.inlineNodes.isNullOrEmpty()) {
            checkNotNull(source).inlineNodes
        } else addresses
        val doh = group.dohOverride ?: group.manualNodeDns() ?: group.subscription?.takeIf {
            draftSource == null && group.type == GroupType.SUBSCRIPTION
        }?.effectiveNodeDns().orEmpty()
        val hosts = group.hostsOverride ?: hostsText(if (draftSource == null) {
            GroupDnsManagement.inheritedHosts(group)
        } else {
            source?.hosts(addresses).orEmpty()
        })
        val detected = if (group.dohOverride == null && group.manualNodeDns() == null && doh.isBlank()) {
            source?.doh(dnsNodes)?.let(::recommendedDohDraft).orEmpty()
        } else ""
        return EditorTarget(Target(group, doh, hosts, detected.isNotEmpty(), detected), source, dnsNodes, addresses)
    }

    private fun hostsText(hosts: Map<String, List<String>>): String =
        if (hosts.isEmpty()) "" else GroupHosts.dump(hosts.mapValues { (_, values) ->
            if (values.size == 1) values.single() else values
        }).trimEnd()

    private fun candidateRows(context: Context) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val padding = context.editorDp(DIALOG_PADDING_DP)
        setPaddingRelative(padding, context.editorDp(4), padding, context.editorDp(4))
    }

    private fun themePillColor(context: Context): Int =
        context.obtainStyledAttributes(intArrayOf(R.attr.colorMaterial300)).let { colors ->
            try {
                colors.getColor(0, context.editorColor(R.color.large_editor_segment_selected))
            } finally {
                colors.recycle()
            }
        }

    private fun themePill(context: Context, label: CharSequence, filled: Boolean = true) = AppCompatButton(context).apply {
        text = label
        isAllCaps = false
        val touchWidth = context.editorDp(if (filled) 60 else 48)
        minimumWidth = touchWidth
        minWidth = touchWidth
        setSingleLine(true)
        ellipsize = TextUtils.TruncateAt.END
        textSize = 14f
        letterSpacing = 0f
        val ink = context.editorColor(R.color.large_editor_action_text)
        setTextColor(ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(ColorUtils.setAlphaComponent(ink, 97), ink),
        ))
        val radius = context.editorDp(30).toFloat()
        supportBackgroundTintList = null
        val ripple = RippleDrawable(
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(ink, 30)),
            if (filled) editorShape(themePillColor(context), radius) else null,
            editorShape(Color.WHITE, radius),
        )
        // Give actions a visible capsule without shrinking their 48dp touch target.
        val inset = context.editorDp(6)
        background = if (filled) InsetDrawable(ripple, 0, inset, 0, inset) else ripple
        val pad = context.editorDp(if (filled) 14 else 10)
        setPaddingRelative(pad, 0, pad, 0)
    }

    private fun candidateSheet(
        activity: AppCompatActivity,
        title: Int,
        rows: LinearLayout,
        onConfirm: () -> Unit,
    ) = BottomChoiceSheet(
        activity, title, rows, anchor = activity.dnsSheetAnchor(),
        confirmLabel = R.string.group_dns_candidates_use, onConfirm = onConfirm,
    )

    private fun TextView.wrapCandidate() {
        setSingleLine(false)
        setHorizontallyScrolling(false)
        maxLines = Int.MAX_VALUE
        ellipsize = null
    }

    /**
     * Opens the ordered multi-select DNS candidate picker dialog for a parsed [ClashDnsCandidates.Profile].
     *
     * @param activity UI host for the candidate modal.
     * @param profile Parsed DNS candidate profile.
     * @param initialEndpoints Previously configured DNS endpoints (newline-separated).
     * @param onSelected Callback receiving the chosen ordered DNS endpoints (newline-separated).
     */
    internal fun showCandidatePickerDialog(
        activity: AppCompatActivity,
        profile: ClashDnsCandidates.Profile,
        initialEndpoints: String,
        manager: Boolean = false,
        suggestDefaults: Boolean = false,
        onSelected: (String) -> Unit,
    ): BottomChoiceSheet {
        val context = activity
        val pad = dp2px(DIALOG_PADDING_DP)
        val container = candidateRows(context)

        fun addParagraph(text: CharSequence, isBold: Boolean = false): TextView =
            TextView(context).apply {
                wrapCandidate()
                this.text = text
                setTextColor(context.getColour(if (isBold) R.color.surge_text_primary else R.color.surge_text_secondary))
                textSize = if (isBold) 13.5f else 12.5f
                if (isBold) setTypeface(typeface, Typeface.BOLD)
                setPadding(0, pad / 4, 0, pad / 4)
            }.also(container::addView)

        addParagraph(context.getText(
            if (manager) R.string.group_dns_manager_candidates_help else R.string.group_dns_candidates_help,
        ))
        if (profile.truncated) {
            addParagraph(context.getString(R.string.group_dns_candidates_truncated, ClashDnsCandidates.MAX_ROWS))
        }

        val selection = GroupDnsCandidateSelection(profile, initialEndpoints, suggestDefaults)
        val checkBoxes = ArrayList<Pair<String, CheckBox>>()

        val picker = candidateSheet(activity, R.string.group_dns_candidates_title, container) {
            if (selection.canConfirm(allowEmpty = manager)) onSelected(selection.chosen.joinToString("\n"))
        }

        fun refreshOrderLabels() {
            val orderByEndpoint = selection.chosen.withIndex().associate { it.value to (it.index + 1) }
            for ((endpoint, checkBox) in checkBoxes) {
                val orderIndex = orderByEndpoint[endpoint]
                checkBox.isChecked = orderIndex != null
                checkBox.text = if (orderIndex == null) {
                    endpoint
                } else {
                    context.getString(R.string.group_dns_candidates_order, orderIndex, endpoint)
                }
            }
            picker.confirmButton?.isEnabled = selection.canConfirm(allowEmpty = manager)
        }

        var previousCategory: ClashDnsCandidates.Category? = null
        for (row in profile.rows) {
            if (row.category != previousCategory) {
                addParagraph(row.category.key, isBold = true)
                previousCategory = row.category
            }
            row.policy?.let { addParagraph(context.getString(R.string.group_dns_candidates_policy, it)) }
            val endpoint = row.selectable
            if (endpoint != null) {
                val box = CheckBox(context).apply {
                    wrapCandidate()
                    setTextColor(context.getColour(R.color.surge_text_primary))
                    setOnClickListener {
                        selection.setChecked(endpoint, isChecked)
                        refreshOrderLabels()
                    }
                }
                container.addView(box, LinearLayout.LayoutParams(-1, -2))
                checkBoxes.add(endpoint to box)
            } else {
                val reasonRes = when (row.status) {
                    ClashDnsCandidates.Status.SELF_REFERENCE -> R.string.group_dns_candidates_self
                    ClashDnsCandidates.Status.LOCAL -> R.string.group_dns_candidates_local
                    ClashDnsCandidates.Status.UNSUPPORTED -> R.string.group_dns_candidates_unsupported
                    ClashDnsCandidates.Status.UNSAFE -> R.string.group_dns_candidates_unsafe
                    else -> R.string.group_dns_candidates_invalid
                }
                val unavailableText = if (row.label == null) {
                    context.getText(reasonRes)
                } else {
                    context.getString(R.string.group_dns_candidates_unavailable, row.label, context.getText(reasonRes))
                }
                addParagraph(unavailableText)
            }
        }

        refreshOrderLabels()
        return picker.apply { show() }
    }


    private fun presentManagerDialog(
        activity: AppCompatActivity,
        editorTarget: EditorTarget,
        showHosts: Boolean,
        autoInspectDns: Boolean,
        onSaved: (() -> Unit)?,
    ) {
        val target = editorTarget.target
        val group = target.group
        val draft = GroupDnsEditorDraft(
            group.dohOverride, target.doh, group.dohEnabled, group.hostsOverride, target.hosts,
        )
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        val toggle = ReferenceSwitch(activity).apply {
            isChecked = draft.dohEnabled
            contentDescription = activity.getText(R.string.group_dns_manager_doh_enabled)
            setPadding(dp2px(2), 0, dp2px(2), 0)
        }
        var mapped = group.rewriteHosts
        val swap = MaterialButton(activity, null, R.attr.borderlessButtonStyle).apply {
            text = "⇆"
            textSize = 24f
            setTypeface(typeface, Typeface.BOLD)
            minimumWidth = dp2px(48)
            minWidth = dp2px(48)
            setPadding(0, 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(dp2px(48), -2)
        }
        val groupLabel = TextView(activity).apply {
            text = activity.getString(R.string.group_dns_manager_current, group.displayName())
            textSize = 14f
        }
        val tabControl = FrameLayout(activity).apply {
            addView(toggle, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            addView(swap, FrameLayout.LayoutParams(activity.editorDp(48), -2, Gravity.CENTER))
        }
        root.addView(LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp2px(48)
            addView(groupLabel, LinearLayout.LayoutParams(0, -2, 1f))
            addView(tabControl, LinearLayout.LayoutParams(activity.editorDp(52), -2))
        })

        val actionHeight = activity.editorDp(48)
        fun textAction(label: Int, capsule: Boolean) = themePill(activity, activity.getText(label), filled = capsule)
        val doh = textAction(R.string.group_dns_manager_doh, capsule = false)
        val hosts = textAction(R.string.group_dns_manager_hosts, capsule = false)
        val normalTypeface = doh.typeface
        val tabStrip = FrameLayout(activity).apply {
            background = activity.editorCapsule()
            clipToOutline = true
            setPadding(dp2px(4), 0, dp2px(4), 0)
        }
        val selectedPill = View(activity).apply {
            background = editorShape(themePillColor(activity), dp2px(30).toFloat())
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        tabStrip.addView(selectedPill, FrameLayout.LayoutParams(0, dp2px(40)).apply {
            gravity = Gravity.CENTER_VERTICAL
        })
        val tabs = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(doh, LinearLayout.LayoutParams(-2, actionHeight))
            addView(hosts, LinearLayout.LayoutParams(-2, actionHeight))
        }
        tabStrip.addView(tabs, FrameLayout.LayoutParams(-2, -1))
        val detect = textAction(R.string.group_dns_manager_detect, capsule = true).apply {
            contentDescription = activity.getText(R.string.group_dns_manager_detect)
        }
        val config = textAction(R.string.subscription_config_card_btn, capsule = true).apply {
            visibility = if (activity is SubscriptionConfigActivity) View.GONE else View.VISIBLE
            contentDescription = activity.getText(R.string.subscription_config_view_edit)
        }
        val actionButtons = LinearLayout(activity).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            for (action in listOf(detect, config)) {
                addView(action, LinearLayout.LayoutParams(-2, actionHeight).apply { marginStart = dp2px(6) })
            }
        }
        root.addView(object : LinearLayout(activity) {
            init {
                addView(tabStrip, LayoutParams(-2, actionHeight).apply { gravity = Gravity.START })
                addView(actionButtons, LayoutParams(-1, -2))
            }

            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                // On a narrow card or with larger fonts, put the actions below the tabs.
                val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                tabs.measure(free, free)
                val tabWidth = tabs.measuredWidth + tabStrip.paddingLeft + tabStrip.paddingRight
                actionButtons.measure(free, free)
                orientation = if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED &&
                    tabWidth + actionButtons.measuredWidth > MeasureSpec.getSize(widthMeasureSpec)
                ) VERTICAL else HORIZONTAL
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }, LinearLayout.LayoutParams(-1, -2))

        val manualDnsNotice = group.manualNodeDns()?.let {
            TextView(activity).apply {
                wrapCandidate()
                setText(R.string.group_dns_manager_manual_priority)
                textSize = 12f
                setPadding(0, dp2px(8), 0, 0)
            }.also(root::addView)
        }
        val previewNotice = TextView(activity).apply {
            wrapCandidate()
            setText(R.string.group_dns_manager_preview)
            textSize = 12f
            setPadding(0, dp2px(8), 0, 0)
        }.also(root::addView)

        val dialog = LargeEditorSheet(
            activity,
            R.string.group_dns_manager_title,
            activity.dnsSheetAnchor(),
        )
        val input = dialog.input.apply {
            typeface = Typeface.MONOSPACE
            textSize = 14f
        }
        val save = dialog.save
        dialog.setDetails(root)

        var hostsTab = showHosts
        var rendering = false
        var busy = false
        var detectionJob: Job? = null
        val canDetect = editorTarget.source != null
        detect.visibility = if (canDetect) View.VISIBLE else View.GONE
        config.setOnClickListener {
            dialog.endEditing()
            activity.startActivity(SubscriptionConfigActivity.intent(activity, group.id, focusDns = true))
        }

        fun renderActions() {
            dialog.trash.isEnabled = !busy
            save.isEnabled = !busy && draft.hasChanges
            previewNotice.visibility = if (!hostsTab && draft.doh.isPreview) View.VISIBLE else View.GONE
            detect.isEnabled = !busy && canDetect && detectionJob == null
            config.isEnabled = !busy
            input.isEnabled = !busy
            doh.isEnabled = !busy
            hosts.isEnabled = !busy
            toggle.isEnabled = !busy && !hostsTab
            swap.isEnabled = hostsTab && !busy && (mapped || GroupDnsTargetPolicy.hasHosts(draft.hosts.text))
            swap.contentDescription = activity.getText(R.string.group_dns_manager_swap)
            ViewCompat.setStateDescription(swap, activity.getString(
                if (mapped) R.string.group_dns_manager_mapping_on else R.string.group_dns_manager_mapping_off,
            ))
            dialog.setDismissEnabled(!busy)
        }

        fun positionSelectedPill(isHosts: Boolean, animated: Boolean) {
            val target = if (isHosts) hosts else doh
            if (target.width == 0) return
            val targetX = (tabs.left + target.left).toFloat()
            selectedPill.animate().cancel()
            if (selectedPill.layoutParams.width != target.width) {
                selectedPill.layoutParams = selectedPill.layoutParams.apply { width = target.width }
            }
            if (animated && selectedPill.width > 0) {
                selectedPill.animate().x(targetX).setDuration(180).start()
            } else {
                selectedPill.x = targetX
            }
        }
        tabs.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (l != oldL || t != oldT || r != oldR || b != oldB) positionSelectedPill(hostsTab, false)
        }

        fun showTabControl(isHosts: Boolean, animated: Boolean) {
            fun applyVisibility() {
                toggle.visibility = if (isHosts) View.GONE else View.VISIBLE
                swap.visibility = if (isHosts) View.VISIBLE else View.GONE
            }
            if (!animated) {
                tabControl.animate().cancel()
                applyVisibility()
                tabControl.scaleX = 1f
                tabControl.scaleY = 1f
                return
            }
            tabControl.animate().cancel()
            tabControl.animate().scaleX(0f).scaleY(0f).setDuration(90).withEndAction {
                applyVisibility()
                tabControl.animate().scaleX(1f).scaleY(1f).setDuration(145)
                    .setInterpolator(DecelerateInterpolator()).start()
            }.start()
        }

        fun showTab(isHosts: Boolean) {
            val changedTab = hostsTab != isHosts
            hostsTab = isHosts
            doh.isSelected = !isHosts
            hosts.isSelected = isHosts
            doh.setTypeface(normalTypeface, if (isHosts) Typeface.NORMAL else Typeface.BOLD)
            hosts.setTypeface(normalTypeface, if (isHosts) Typeface.BOLD else Typeface.NORMAL)
            positionSelectedPill(isHosts, changedTab)
            if (!isHosts) draft.doh.autofill(target.detectedDoh)
            rendering = true
            showTabControl(isHosts, changedTab)
            manualDnsNotice?.visibility = if (isHosts) View.GONE else View.VISIBLE
            input.hint = activity.getText(if (isHosts) R.string.group_dns_manager_hosts_hint else R.string.group_dns_manager_doh_hint)
            dialog.replaceDraft(if (isHosts) draft.hosts.text else draft.doh.text)
            input.error = null
            rendering = false
            renderActions()
        }
        listOf(doh to false, hosts to true).forEach { (button, isHosts) ->
            button.setOnClickListener {
                if (hostsTab == isHosts) return@setOnClickListener
                detectionJob?.cancel()
                dialog.endEditing()
                showTab(isHosts)
            }
        }
        input.doAfterTextChanged {
            if (!rendering) {
                input.error = null
                (if (hostsTab) draft.hosts else draft.doh).edit(it.toString())
                renderActions()
            }
        }
        toggle.setOnCheckedChangeListener { _, checked ->
            draft.dohEnabled = checked
            renderActions()
        }
        groupLabel.setOnClickListener { if (!hostsTab && !busy) toggle.performClick() }
        dialog.trash.setOnClickListener {
            dialog.endEditing()
            (if (hostsTab) draft.hosts else draft.doh).clear()
            showTab(hostsTab)
        }
        dialog.setOnDismissListener {
            detectionJob?.cancel()
            tabControl.animate().cancel()
        }
        showTab(hostsTab)
        dialog.show()

        fun <T> runChange(failure: Int, change: suspend () -> T, completed: (T) -> Unit) {
            busy = true
            detectionJob?.cancel()
            renderActions()
            activity.lifecycleScope.launch {
                val result = try {
                    change()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (dialog.isShowing) {
                        when (e) {
                            is GroupDnsManagement.InvalidDns -> {
                                showTab(false)
                                input.error = activity.getString(R.string.group_dns_manager_invalid_doh, e.lineNumber)
                            }
                            is GroupDnsManagement.InvalidHosts -> {
                                showTab(true)
                                input.error = activity.getText(R.string.group_dns_manager_invalid_hosts)
                            }
                            else -> Toast.makeText(activity, failure, Toast.LENGTH_SHORT).show()
                        }
                    }
                    return@launch
                } finally {
                    busy = false
                    if (dialog.isShowing) renderActions()
                }
                if (dialog.isShowing) completed(result)
                onSaved?.invoke()
            }
        }
        swap.setOnClickListener {
            val text = draft.hosts.text
            runChange(R.string.group_dns_manager_swap_failed, {
                GroupDnsManagement.swapHosts(group.id, text)
            }, { applied ->
                mapped = applied
                draft.hosts.markSaved(text.trim())
                showTab(isHosts = true)
                Toast.makeText(activity, if (applied) R.string.group_dns_manager_mapping_on
                    else R.string.group_dns_manager_mapping_off, Toast.LENGTH_SHORT).show()
            })
        }
        save.setOnClickListener {
            if (busy || !draft.hasChanges) return@setOnClickListener
            val overrideDoh = draft.doh.overrideChange
            val overrideHosts = draft.hosts.overrideChange
            val enabled = draft.enabledChange
            runChange(R.string.group_dns_manager_save_failed, {
                GroupDnsManagement.save(group.id, overrideDoh, enabled, overrideHosts)
            }, { dialog.dismiss() })
        }

        fun detectCandidates(automatic: Boolean = false) {
            if (detectionJob != null) return
            val forHosts = hostsTab
            if (!automatic) {
                dialog.endEditing()
                Toast.makeText(activity, R.string.group_dns_candidates_loading, Toast.LENGTH_SHORT).show()
            }
            val job = activity.lifecycleScope.launch(start = CoroutineStart.LAZY) {
                try {
                    val result = withContext(Dispatchers.IO) { loadCandidates(editorTarget, forHosts) }
                    if (!dialog.isShowing || hostsTab != forHosts || busy) return@launch
                    if (automatic && !forHosts && result.doh != null && group.manualNodeDns() == null &&
                        draft.doh.autofill(recommendedDohDraft(result.doh))
                    ) {
                        showTab(false)
                    } else if (automatic) {
                        return@launch
                    } else if (forHosts && result.hosts.isNotEmpty()) {
                        val current = runCatching { GroupHosts.parseHosts(draft.hosts.text) }.getOrElse {
                            Toast.makeText(activity, R.string.group_dns_manager_save_failed, Toast.LENGTH_SHORT).show()
                            return@launch
                        }
                        val checked = if (draft.hosts.shouldDefaultPolicies) null else current.keys
                        showHostsCandidatePicker(activity, result.hosts, checked) { selection ->
                            val merged = GroupDnsManagement.mergeDetectedHosts(current, result.hosts, selection)
                            draft.hosts.select(hostsText(merged), selection)
                            showTab(hostsTab)
                        }
                    } else if (!forHosts && result.doh?.rows?.isNotEmpty() == true) {
                        showCandidatePickerDialog(
                            activity, result.doh, draft.doh.text,
                            manager = true,
                            suggestDefaults = draft.doh.canAutofill,
                        ) { text ->
                            val selectable = result.doh.rows.mapNotNull { it.selectable }.toSet()
                            val selected = mergeDetectedDoh(draft.doh.text, text, selectable)
                            draft.doh.select(selected, selected.lineSequence().filter(String::isNotEmpty).toSet())
                            showTab(hostsTab)
                        }
                    } else {
                        Toast.makeText(activity, R.string.group_dns_manager_empty_candidates, Toast.LENGTH_SHORT).show()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (!automatic && dialog.isShowing) {
                        Toast.makeText(activity, R.string.group_dns_candidates_failed, Toast.LENGTH_SHORT).show()
                    }
                } finally {
                    detectionJob = null
                    if (dialog.isShowing) renderActions()
                }
            }
            detectionJob = job
            renderActions()
            job.start()
        }
        detect.setOnClickListener { detectCandidates() }
        if (autoInspectDns && !hostsTab && canDetect && group.manualNodeDns() == null && draft.doh.canAutofill) {
            detectCandidates(automatic = true)
        }
    }

    private data class Detection(val doh: ClashDnsCandidates.Profile? = null, val hosts: Map<String, List<String>> = emptyMap())

    private fun loadCandidates(target: EditorTarget, forHosts: Boolean): Detection {
        val source = target.source ?: return Detection()
        return if (forHosts) Detection(hosts = source.hosts(target.hostsNodes))
        else Detection(doh = source.doh(target.dnsNodes))
    }

    private fun showHostsCandidatePicker(
        activity: AppCompatActivity,
        candidates: Map<String, List<String>>,
        previouslySelected: Set<String>?,
        onSelected: (Set<String>) -> Unit,
    ) {
        val container = candidateRows(activity)
        val chosen = (previouslySelected?.intersect(candidates.keys) ?: candidates.keys).toMutableSet()
        for ((name, values) in candidates) {
            container.addView(CheckBox(activity).apply {
                wrapCandidate()
                text = hostsText(mapOf(name to values))
                isChecked = name in chosen
                setOnCheckedChangeListener { _, checked -> if (checked) chosen.add(name) else chosen.remove(name) }
            }, LinearLayout.LayoutParams(-1, -2))
        }
        candidateSheet(activity, R.string.group_dns_manager_hosts_candidates, container) {
            onSelected(chosen.toSet())
        }.show()
    }
}
