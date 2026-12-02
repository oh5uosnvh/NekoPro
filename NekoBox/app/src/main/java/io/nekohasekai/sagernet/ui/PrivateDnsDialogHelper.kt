package io.nekohasekai.sagernet.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.group.ClashDnsCandidates
import io.nekohasekai.sagernet.group.GroupDnsManagement
import io.nekohasekai.sagernet.group.GroupHostMapping
import io.nekohasekai.sagernet.group.GroupHosts
import io.nekohasekai.sagernet.group.RawUpdater
import io.nekohasekai.sagernet.group.SubscriptionConfigStore
import io.nekohasekai.sagernet.ui.GroupDnsTargetPolicy.Target
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColour
import io.nekohasekai.sagernet.widget.ReferenceSwitch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One editor for a group's DoH and Hosts, with the subscription DNS candidate picker shared. */
object PrivateDnsDialogHelper {
    private const val DIALOG_PADDING_DP = 20

    fun showForCurrentGroup(fragment: Fragment, hosts: Boolean = false, onSaved: (() -> Unit)? = null) {
        val activity = fragment.activity as? AppCompatActivity ?: return
        val owner = fragment.viewLifecycleOwnerLiveData.value ?: return
        val selectedId = DataStore.selectedGroup
        owner.lifecycleScope.launch {
            val selected = withContext(Dispatchers.IO) {
                SagerDatabase.groupDao.getById(selectedId)?.takeIf(GroupDnsTargetPolicy::eligible)?.let(::loadTarget)
            }
            fun canShow() = fragment.viewLifecycleOwnerLiveData.value === owner && !activity.isFinishing && !activity.isDestroyed
            if (!canShow()) return@launch
            if (selected != null && GroupDnsTargetPolicy.hasContent(selected)) {
                presentManagerDialog(activity, selected, hosts, false, onSaved)
                return@launch
            }
            val candidates = withContext(Dispatchers.IO) {
                GroupDnsTargetPolicy.candidates(SagerDatabase.groupDao.allGroups()
                    .filter(GroupDnsTargetPolicy::eligible).map(::loadTarget))
            }
            if (!canShow()) return@launch
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.group_dns_manager_pick)
                .setNegativeButton(android.R.string.cancel, null)
                .apply {
                    if (candidates.isEmpty()) setMessage(R.string.group_dns_manager_no_groups)
                    else setItems(candidates.map { it.group.displayName() }.toTypedArray()) { _, index ->
                        if (canShow()) showGroupEditor(activity, candidates[index].group.id, hosts, false, onSaved)
                    }
                }.show()
        }
    }

    fun showManagerForGroup(
        activity: AppCompatActivity,
        groupId: Long,
        autoInspectDns: Boolean = false,
        onSaved: (() -> Unit)? = null,
    ) = showGroupEditor(activity, groupId, false, autoInspectDns, onSaved)

    private fun showGroupEditor(
        activity: AppCompatActivity,
        groupId: Long,
        hosts: Boolean,
        autoInspectDns: Boolean,
        onSaved: (() -> Unit)?,
    ) {
        activity.lifecycleScope.launch {
            val target = withContext(Dispatchers.IO) { SagerDatabase.groupDao.getById(groupId)?.let(::loadTarget) }
            if (target == null || activity.isFinishing || activity.isDestroyed) return@launch
            presentManagerDialog(activity, target, hosts, autoInspectDns, onSaved)
        }
    }

    private fun loadTarget(group: ProxyGroup): Target {
        // Keep editable DoH visible with the switch off, but honor auto-adoption when inheriting.
        val doh = group.dohOverride ?: group.subscription?.takeIf { group.type == GroupType.SUBSCRIPTION &&
            it.autoAdoptNodeDns == true }?.adoptedNodeDns.orEmpty()
        val hosts = group.hostsOverride ?: hostsText(GroupDnsManagement.inheritedHosts(group))
        val detected = if (group.dohOverride == null && group.manualNodeDns() == null && doh.isBlank()) {
            SubscriptionConfigStore.read(group.id)?.let {
                detectedDohDraft(ClashDnsCandidates.parseOrScanInteractive(it.content))
            }.orEmpty()
        } else ""
        return Target(group, doh, hosts, detected.isNotEmpty(), detected)
    }

    private fun hostsText(hosts: Map<String, List<String>>): String =
        if (hosts.isEmpty()) "" else GroupHosts.dump(hosts.mapValues { (_, values) ->
            if (values.size == 1) values.single() else values
        }).trimEnd()

    private fun candidateScroll(context: Context, container: LinearLayout) = ScrollView(context).apply {
        addView(container, FrameLayout.LayoutParams(-1, -2))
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
     * @param context UI context for dialog construction.
     * @param profile Parsed DNS candidate profile.
     * @param initialEndpoints Previously configured DNS endpoints (newline-separated).
     * @param onSelected Callback receiving the chosen ordered DNS endpoints (newline-separated).
     */
    internal fun showCandidatePickerDialog(
        context: Context,
        profile: ClashDnsCandidates.Profile,
        initialEndpoints: String,
        selectPolicies: Boolean = false,
        manager: Boolean = false,
        onSelected: (String) -> Unit,
    ): AlertDialog {
        val pad = dp2px(DIALOG_PADDING_DP)
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
        }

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

        val selection = GroupDnsCandidateSelection(profile, initialEndpoints, selectPolicies)
        val checkBoxes = ArrayList<Pair<String, CheckBox>>()

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.group_dns_candidates_title)
            .setView(candidateScroll(context, container))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.group_dns_candidates_use, null)
            .create()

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
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = selection.canConfirm(allowEmpty = manager)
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

        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
            if (selection.canConfirm(allowEmpty = manager)) {
                onSelected(selection.chosen.joinToString("\n"))
            }
            dialog.dismiss()
        }
        refreshOrderLabels()
        return dialog
    }


    private fun presentManagerDialog(
        activity: AppCompatActivity,
        target: Target,
        showHosts: Boolean,
        autoInspectDns: Boolean,
        onSaved: (() -> Unit)?,
    ) {
        val group = target.group
        val draft = GroupDnsEditorDraft(
            group.dohOverride, target.doh, group.dohEnabled, group.hostsOverride, target.hosts,
        )
        val pad = dp2px(DIALOG_PADDING_DP)
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp2px(8), pad, dp2px(4))
            isFocusableInTouchMode = true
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

        fun tab(label: Int) = MaterialButton(activity, null, R.attr.materialButtonOutlinedStyle).apply {
            id = View.generateViewId()
            setText(label)
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        val doh = tab(R.string.group_dns_manager_doh)
        val hosts = tab(R.string.group_dns_manager_hosts)
        val tabs = MaterialButtonToggleGroup(activity).apply {
            isSingleSelection = true
            isSelectionRequired = true
            addView(doh)
            addView(hosts)
        }
        root.addView(tabs)

        val manualDnsNotice = group.manualNodeDns()?.let {
            TextView(activity).apply {
                wrapCandidate()
                setText(R.string.group_dns_manager_manual_priority)
                textSize = 12f
                setPadding(0, dp2px(8), 0, 0)
            }.also(root::addView)
        }

        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine(false)
            setHorizontallyScrolling(false)
            isVerticalScrollBarEnabled = true
            gravity = Gravity.TOP or Gravity.START
            typeface = Typeface.MONOSPACE
            textSize = 14f
            setPadding(dp2px(12), dp2px(10), dp2px(12), dp2px(10))
            background = GradientDrawable().apply {
                setStroke(dp2px(1), MaterialColors.getColor(root, R.attr.colorOutline, 0xFF777777.toInt()))
                cornerRadius = dp2px(4).toFloat()
            }
        }
        val editorHeight = (activity.resources.configuration.screenHeightDp * 0.42f).toInt().coerceIn(128, 260)
        root.addView(input, LinearLayout.LayoutParams(-1, dp2px(editorHeight)).apply {
            topMargin = dp2px(10)
        })
        input.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> if (view.canScrollVertically(1) || view.canScrollVertically(-1)) {
                    view.parent.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    view.parent.requestDisallowInterceptTouchEvent(false)
            }
            false
        }

        fun action(label: Int) = MaterialButton(activity, null, R.attr.borderlessButtonStyle).apply {
            setText(label)
            isAllCaps = false
            minimumWidth = 0
            minWidth = 0
            setPadding(dp2px(2), 0, dp2px(2), 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        val clear = action(R.string.group_dns_manager_clear)
        val cancel = action(android.R.string.cancel)
        val detect = action(R.string.group_dns_manager_detect)
        val save = action(R.string.save)
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(candidateScroll(activity, root), LinearLayout.LayoutParams(-1, 0, 1f))
            addView(LinearLayout(activity).apply {
                val actionPad = dp2px(12)
                setPadding(actionPad, 0, actionPad, dp2px(4))
                addView(clear)
                addView(cancel)
                addView(detect)
                addView(save)
            })
        }
        val config = MaterialButton(activity, null, R.attr.borderlessButtonStyle).apply {
            setText(R.string.subscription_config_card_btn)
            isAllCaps = false
            contentDescription = activity.getText(R.string.subscription_config_view_edit)
        }
        val title = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, dp2px(8), pad / 2, 0)
            addView(TextView(activity).apply {
                setText(R.string.group_dns_manager_title)
                textSize = 20f
                setTypeface(typeface, Typeface.BOLD)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(config)
        }
        val dialog = MaterialAlertDialogBuilder(activity)
            .setCustomTitle(title)
            .setView(body)
            .create()

        var hostsTab = showHosts
        var rendering = false
        var busy = false
        var detectionJob: Job? = null
        val canOpenConfig = group.subscription?.link?.isNotBlank() == true || SubscriptionConfigStore.exists(group.id)
        val canDetect = canOpenConfig || group.type == GroupType.SUBSCRIPTION
        config.setOnClickListener { activity.startActivity(SubscriptionConfigActivity.intent(activity, group.id, focusDns = true)) }

        fun renderActions() {
            clear.isEnabled = !busy
            cancel.isEnabled = !busy
            save.isEnabled = !busy && draft.hasChanges
            detect.isEnabled = !busy && canDetect && detectionJob == null
            config.isEnabled = !busy && canOpenConfig
            config.visibility = if (hostsTab) View.GONE else View.VISIBLE
            input.isEnabled = !busy
            doh.isEnabled = !busy
            hosts.isEnabled = !busy
            toggle.isEnabled = !busy
            swap.isEnabled = !busy && (mapped || GroupDnsTargetPolicy.hasHosts(draft.hosts.text))
            swap.contentDescription = activity.getText(R.string.group_dns_manager_swap)
            ViewCompat.setStateDescription(swap, activity.getString(
                if (mapped) R.string.group_dns_manager_mapping_on else R.string.group_dns_manager_mapping_off,
            ))
            dialog.setCancelable(!busy)
            dialog.setCanceledOnTouchOutside(!busy)
        }

        fun showTab(isHosts: Boolean) {
            hostsTab = isHosts
            if (!isHosts) draft.doh.autofill(target.detectedDoh)
            rendering = true
            toggle.visibility = if (isHosts) View.GONE else View.VISIBLE
            swap.visibility = if (isHosts) View.VISIBLE else View.GONE
            manualDnsNotice?.visibility = if (isHosts) View.GONE else View.VISIBLE
            input.hint = activity.getText(if (isHosts) R.string.group_dns_manager_hosts_hint else R.string.group_dns_manager_doh_hint)
            input.setText(if (isHosts) draft.hosts.text else draft.doh.text)
            input.setSelection(0)
            input.scrollTo(0, 0)
            input.error = null
            rendering = false
            renderActions()
        }
        tabs.check(if (hostsTab) hosts.id else doh.id)
        tabs.addOnButtonCheckedListener { _, id, checked ->
            if (checked) {
                detectionJob?.cancel()
                showTab(id == hosts.id)
            }
        }
        input.doAfterTextChanged {
            if (!rendering) {
                (if (hostsTab) draft.hosts else draft.doh).edit(it.toString())
                renderActions()
            }
        }
        toggle.setOnCheckedChangeListener { _, checked ->
            draft.dohEnabled = checked
            renderActions()
        }
        groupLabel.setOnClickListener { if (!hostsTab && !busy) toggle.performClick() }
        clear.setOnClickListener {
            (if (hostsTab) draft.hosts else draft.doh).clear()
            showTab(hostsTab)
        }
        cancel.setOnClickListener { dialog.dismiss() }
        dialog.setOnDismissListener { detectionJob?.cancel() }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        root.requestFocus()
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
                } catch (_: Exception) {
                    if (dialog.isShowing) Toast.makeText(activity, failure, Toast.LENGTH_SHORT).show()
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
            val overrideDoh = draft.doh.overrideForSave
            val overrideHosts = draft.hosts.overrideForSave
            val enabled = draft.dohEnabled
            runChange(R.string.group_dns_manager_save_failed, {
                GroupDnsManagement.save(group.id, overrideDoh, enabled, overrideHosts)
            }, { dialog.dismiss() })
        }

        fun detectCandidates(automatic: Boolean = false) {
            if (detectionJob != null) return
            val forHosts = hostsTab
            if (!automatic) {
                val keyboard = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                keyboard?.hideSoftInputFromWindow(input.windowToken, 0)
                Toast.makeText(activity, R.string.group_dns_candidates_loading, Toast.LENGTH_SHORT).show()
            }
            val job = activity.lifecycleScope.launch(start = CoroutineStart.LAZY) {
                try {
                    val result = withContext(Dispatchers.IO) { loadCandidates(group, forHosts) }
                    if (!dialog.isShowing || hostsTab != forHosts || busy) return@launch
                    if (!forHosts && result.doh != null && group.manualNodeDns() == null &&
                        draft.doh.autofill(detectedDohDraft(result.doh))
                    ) {
                        showTab(false)
                    } else if (automatic) {
                        return@launch
                    } else if (forHosts && result.hosts.isNotEmpty()) {
                        val checked = draft.hosts.lastSelection ?: if (draft.hosts.shouldDefaultPolicies) {
                            null
                            null
                        } else {
                            runCatching { GroupHosts.parseHosts(draft.hosts.text).keys }.getOrDefault(emptySet())
                        }
                        showHostsCandidatePicker(activity, result.hosts, checked) { text, selection ->
                            draft.hosts.select(text, selection)
                            showTab(hostsTab)
                        }
                    } else if (!forHosts && result.doh?.rows?.isNotEmpty() == true) {
                        showCandidatePickerDialog(
                            activity, result.doh, draft.doh.text,
                            selectPolicies = draft.doh.shouldDefaultPolicies,
                            manager = true,
                        ) { text ->
                            draft.doh.select(text, text.lineSequence().filter { it.isNotBlank() }.toSet())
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

    private suspend fun loadCandidates(group: ProxyGroup, forHosts: Boolean): Detection {
        val link = group.subscription?.link.orEmpty()
        if (forHosts) {
            val inherited = GroupDnsManagement.inheritedHosts(group)
            if (inherited.isNotEmpty() || link.isBlank() || SubscriptionConfigStore.isLocalEdit(group.id)) {
                return Detection(hosts = inherited)
            }
            // Fetch the document itself. DNS inspection only caches responses with selectable DoH,
            // which leaves a Hosts-only subscription undetectable.
            val domains = SagerDatabase.proxyDao.getByGroup(group.id).mapNotNull {
                GroupHostMapping.originalAddress(it.requireBean())
            }
            if (domains.isEmpty()) return Detection()
            fun matchingHosts(text: String): Map<String, List<String>> = runCatching {
                GroupHosts.nodeRelevantHosts(GroupHosts.fromSubscription(text), domains)
            }.getOrDefault(emptyMap())
            val (body, _) = RawUpdater.fetchSubscriptionConfigText(
                link = link,
                customUserAgent = group.subscription?.customUserAgent,
                preferDocument = { matchingHosts(it).isNotEmpty() },
            )
            return Detection(hosts = matchingHosts(body))
        }
        val profile = if (link.isNotBlank()) {
            RawUpdater.inspectSubscriptionDns(
                link = link,
                userAgents = RawUpdater.DNS_CANDIDATE_USER_AGENTS,
                forceProxy = DataStore.serviceState.connected,
                customUserAgent = group.subscription?.customUserAgent,
                groupId = group.id,
                preferCached = true,
            )
        } else {
            ClashDnsCandidates.parseOrScanInteractive(SubscriptionConfigStore.read(group.id)?.content.orEmpty())
        }
        return Detection(doh = profile)
    }

    private fun showHostsCandidatePicker(
        context: Context,
        candidates: Map<String, List<String>>,
        previouslySelected: Set<String>?,
        onSelected: (String, Set<String>) -> Unit,
    ) {
        val pad = dp2px(DIALOG_PADDING_DP)
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        val chosen = (previouslySelected?.intersect(candidates.keys) ?: candidates.keys).toMutableSet()
        for ((name, values) in candidates) {
            container.addView(CheckBox(context).apply {
                wrapCandidate()
                text = hostsText(mapOf(name to values))
                isChecked = name in chosen
                setOnCheckedChangeListener { _, checked -> if (checked) chosen.add(name) else chosen.remove(name) }
            }, LinearLayout.LayoutParams(-1, -2))
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.group_dns_manager_hosts_candidates)
            .setView(candidateScroll(context, container))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.group_dns_candidates_use) { _, _ ->
                onSelected(hostsText(candidates.filterKeys { it in chosen }), chosen.toSet())
            }.show()
    }
}
