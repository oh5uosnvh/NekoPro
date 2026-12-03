package io.nekohasekai.sagernet.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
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
import androidx.core.widget.NestedScrollView
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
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
import io.nekohasekai.sagernet.widget.withDialogBackdrop
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
                SagerDatabase.groupDao.getById(selectedId)?.takeIf(GroupDnsTargetPolicy::eligible)?.let(::loadTarget)
            }
            fun canShow() = fragment.viewLifecycleOwnerLiveData.value === owner && !activity.isFinishing && !activity.isDestroyed
            if (!canShow()) return@launch
            if (selected != null && (GroupDnsTargetPolicy.hasContent(selected) || selected.hasSource)) {
                presentManagerDialog(activity, selected, hosts, false, onSaved, null)
                return@launch
            }
            val candidates = withContext(Dispatchers.IO) {
                GroupDnsTargetPolicy.candidates(SagerDatabase.groupDao.allGroups()
                    .filter(GroupDnsTargetPolicy::eligible).map(::loadTarget))
            }
            if (!canShow()) return@launch
            val rows = candidateRows(activity)
            val picker = CandidateSheet(activity, R.string.group_dns_manager_pick, rows)
            if (candidates.isEmpty()) {
                rows.addView(AppCompatTextView(activity).apply {
                    setText(R.string.group_dns_manager_no_groups)
                    setPadding(0, dp2px(8), 0, dp2px(8))
                })
            } else {
                candidates.forEach { target ->
                    rows.addView(MaterialButton(activity, null, R.attr.borderlessButtonStyle).apply {
                        isAllCaps = false
                        gravity = Gravity.START or Gravity.CENTER_VERTICAL
                        text = target.group.displayName()
                        setOnClickListener {
                            picker.dialog.dismiss()
                            if (canShow()) showGroupEditor(activity, target.group.id, hosts, false, onSaved)
                        }
                    }, LinearLayout.LayoutParams(-1, -2))
                }
            }
            picker.dialog.show()
        }
    }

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
            presentManagerDialog(activity, target, hosts, autoInspectDns, onSaved, draftSource)
        }
    }

    private fun loadTarget(group: ProxyGroup): Target = loadTarget(group, null)

    private fun loadTarget(group: ProxyGroup, draftSource: String?): Target {
        val doh = group.dohOverride ?: group.manualNodeDns() ?: group.subscription?.takeIf {
            draftSource == null && group.type == GroupType.SUBSCRIPTION
        }?.effectiveNodeDns().orEmpty()
        val hosts = group.hostsOverride ?: hostsText(if (draftSource == null) {
            GroupDnsManagement.inheritedHosts(group)
        } else {
            GroupDnsManagement.draftHosts(draftSource)
        })
        val detected = if (group.dohOverride == null && group.manualNodeDns() == null && doh.isBlank()) {
            val source = draftSource ?: SubscriptionConfigStore.read(group.id)?.content
            source?.let {
                // A Basic group can contain nodes from several files. Use this YAML's own scope.
                val domains = if (draftSource == null && group.type == GroupType.SUBSCRIPTION) {
                    GroupDnsManagement.nodeAddresses(group.id)
                } else null
                recommendedDohDraft(ClashDnsCandidates.parse(it, domains))
            }.orEmpty()
        } else ""
        return Target(group, doh, hosts, detected.isNotEmpty(), detected, SubscriptionConfigStore.exists(group.id))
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

    private class CandidateSheet(
        activity: AppCompatActivity,
        title: Int,
        rows: LinearLayout,
        onConfirm: (() -> Unit)? = null,
    ) {
        val dialog = BottomSheetDialog(activity)
        val confirm = onConfirm?.let { action ->
            MaterialButton(activity).apply {
                setText(R.string.group_dns_candidates_use)
                isAllCaps = false
                setOnClickListener {
                    action()
                    dialog.dismiss()
                }
            }
        }

        init {
            val inset = activity.editorDp(DIALOG_PADDING_DP)
            dialog.setContentView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(AppCompatTextView(activity).apply {
                    setText(title)
                    setTextColor(activity.editorColor(R.color.surge_text_primary))
                    setTypeface(typeface, Typeface.BOLD)
                    textSize = 20f
                    setPaddingRelative(inset, activity.editorDp(16), inset, activity.editorDp(8))
                    ViewCompat.setAccessibilityHeading(this, true)
                }, LinearLayout.LayoutParams(-1, -2))
                addView(NestedScrollView(activity).apply {
                    id = R.id.large_editor_candidate_list
                    isSmoothScrollingEnabled = true
                    isVerticalScrollBarEnabled = true
                    addView(rows, FrameLayout.LayoutParams(-1, -2))
                }, LinearLayout.LayoutParams(-1, 0, 1f))
                addView(LinearLayout(activity).apply {
                    gravity = Gravity.END or Gravity.CENTER_VERTICAL
                    setPaddingRelative(inset, activity.editorDp(4), inset, activity.editorDp(8))
                    addView(MaterialButton(activity, null, R.attr.borderlessButtonStyle).apply {
                        setText(android.R.string.cancel)
                        isAllCaps = false
                        setOnClickListener { dialog.dismiss() }
                    })
                    confirm?.let {
                        addView(it, LinearLayout.LayoutParams(-2, -2).apply { marginStart = activity.editorDp(8) })
                    }
                }, LinearLayout.LayoutParams(-1, -2))
            })
            dialog.behavior.apply {
                val height = activity.window.decorView.height.takeIf { it > 0 }
                    ?: activity.resources.displayMetrics.heightPixels
                maxHeight = (height * 0.84f).toInt()
                skipCollapsed = true
                // Give list drags to the nested scroller, including when it is at its top edge.
                isDraggable = false
                state = BottomSheetBehavior.STATE_EXPANDED
            }
            dialog.withDialogBackdrop()
        }
    }

    private fun TextView.wrapCandidate() {
        setSingleLine(false)
        setHorizontallyScrolling(false)
        maxLines = Int.MAX_VALUE
        ellipsize = null
    }

    /**
     * Opens the ordered multi-select DNS candidate picker dialog for a parsed [ClashDnsCandidates.Profile].
     *
     * @param activity UI host for the candidate sheet.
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
    ): BottomSheetDialog {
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

        val picker = CandidateSheet(activity, R.string.group_dns_candidates_title, container) {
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
            picker.confirm?.isEnabled = selection.canConfirm(allowEmpty = manager)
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
        return picker.dialog.apply { show() }
    }


    private fun presentManagerDialog(
        activity: AppCompatActivity,
        target: Target,
        showHosts: Boolean,
        autoInspectDns: Boolean,
        onSaved: (() -> Unit)?,
        draftSource: String?,
    ) {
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
        root.addView(LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp2px(48)
            addView(groupLabel, LinearLayout.LayoutParams(0, -2, 1f))
            addView(toggle)
            addView(swap)
        })

        val actionHeight = activity.editorDp(48)
        fun textAction(label: Int, capsule: Boolean) = AppCompatButton(activity).apply {
            setText(label)
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            setPaddingRelative(dp2px(8), 0, dp2px(8), 0)
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            textSize = 14f
            letterSpacing = 0f
            val ink = activity.editorColor(R.color.large_editor_action_text)
            setTextColor(ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                intArrayOf(ColorUtils.setAlphaComponent(ink, 97), ink),
            ))
            supportBackgroundTintList = null
            background = RippleDrawable(
                ColorStateList.valueOf(ColorUtils.setAlphaComponent(ink, 30)),
                if (capsule) activity.editorCapsule() else null,
                editorShape(Color.WHITE, dp2px(30).toFloat()),
            )
        }
        val doh = textAction(R.string.group_dns_manager_doh, capsule = false)
        val hosts = textAction(R.string.group_dns_manager_hosts, capsule = false)
        val normalTypeface = doh.typeface
        val tabStrip = FrameLayout(activity).apply {
            background = activity.editorCapsule()
            clipToOutline = true
            setPadding(dp2px(4), 0, dp2px(4), 0)
        }
        val selectedPill = View(activity).apply {
            background = editorShape(activity.editorColor(R.color.large_editor_segment_selected), dp2px(30).toFloat())
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        tabStrip.addView(selectedPill, FrameLayout.LayoutParams(0, dp2px(40)).apply {
            gravity = Gravity.CENTER_VERTICAL
        })
        val tabs = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(doh, LinearLayout.LayoutParams(0, actionHeight, 1f))
            addView(hosts, LinearLayout.LayoutParams(0, actionHeight, 1f))
        }
        tabStrip.addView(tabs, FrameLayout.LayoutParams(-1, -1))
        val detect = textAction(R.string.group_dns_manager_detect, capsule = true).apply {
            contentDescription = activity.getText(R.string.group_dns_manager_detect)
        }
        val config = textAction(R.string.subscription_config_card_btn, capsule = true).apply {
            visibility = if (activity is SubscriptionConfigActivity) View.GONE else View.VISIBLE
            contentDescription = activity.getText(R.string.subscription_config_view_edit)
        }
        root.addView(LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(tabStrip, LinearLayout.LayoutParams(dp2px(128), actionHeight))
            addView(View(activity), LinearLayout.LayoutParams(0, 0, 1f))
            for (action in listOf(detect, config)) {
                addView(action, LinearLayout.LayoutParams(-2, actionHeight).apply { marginStart = dp2px(6) })
            }
        })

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
            if (activity is MainActivity) activity.activePageAppBar() else activity.findViewById(R.id.appbar),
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
        val canOpenConfig = group.subscription?.link?.isNotBlank() == true || SubscriptionConfigStore.exists(group.id)
        val canDetect = draftSource != null || SubscriptionConfigStore.exists(group.id) ||
            SubscriptionConfigStore.readImportedHosts(group.id) != null
        config.setOnClickListener { activity.startActivity(SubscriptionConfigActivity.intent(activity, group.id, focusDns = true)) }

        fun renderActions() {
            dialog.trash.isEnabled = !busy
            save.isEnabled = !busy && draft.hasChanges
            previewNotice.visibility = if (!hostsTab && draft.doh.isPreview) View.VISIBLE else View.GONE
            detect.isEnabled = !busy && canDetect && detectionJob == null
            config.isEnabled = !busy && canOpenConfig
            input.isEnabled = !busy
            doh.isEnabled = !busy
            hosts.isEnabled = !busy
            toggle.isEnabled = !busy
            swap.isEnabled = !busy && (mapped || GroupDnsTargetPolicy.hasHosts(draft.hosts.text))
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
            toggle.visibility = if (isHosts) View.GONE else View.VISIBLE
            swap.visibility = if (isHosts) View.VISIBLE else View.GONE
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
        dialog.setOnDismissListener { detectionJob?.cancel() }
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
                    val result = withContext(Dispatchers.IO) { loadCandidates(group, forHosts, draftSource) }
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

    private fun loadCandidates(group: ProxyGroup, forHosts: Boolean, draftSource: String?): Detection {
        if (forHosts) return Detection(hosts = if (draftSource == null) GroupDnsManagement.inheritedHosts(group)
            else GroupDnsManagement.draftHosts(draftSource))
        val source = draftSource ?: SubscriptionConfigStore.read(group.id)?.content ?: return Detection()
        val domains = if (draftSource == null && group.type == GroupType.SUBSCRIPTION) {
            GroupDnsManagement.nodeAddresses(group.id)
        } else null
        return Detection(doh = ClashDnsCandidates.parseOrScanInteractive(source, domains))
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
        CandidateSheet(activity, R.string.group_dns_manager_hosts_candidates, container) {
            onSelected(chosen.toSet())
        }.dialog.show()
    }
}
