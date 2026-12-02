package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.widget.withDialogBackdrop
import io.nekohasekai.sagernet.widget.showWithDialogBackdrop
import android.content.Context
import android.graphics.Rect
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
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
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
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.group_dns_manager_pick)
                .setNegativeButton(android.R.string.cancel, null)
                .apply {
                    if (candidates.isEmpty()) setMessage(R.string.group_dns_manager_no_groups)
                    else setItems(candidates.map { it.group.displayName() }.toTypedArray()) { _, index ->
                        if (canShow()) showGroupEditor(activity, candidates[index].group.id, hosts, false, onSaved)
                    }
                }.showWithDialogBackdrop()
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

    private fun candidateScroll(context: Context, container: LinearLayout) = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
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
        manager: Boolean = false,
        suggestDefaults: Boolean = false,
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

        val selection = GroupDnsCandidateSelection(profile, initialEndpoints, suggestDefaults)
        val checkBoxes = ArrayList<Pair<String, CheckBox>>()

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.group_dns_candidates_title)
            .setView(candidateScroll(context, container))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.group_dns_candidates_use, null)
            .create().withDialogBackdrop()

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
        draftSource: String?,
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

        fun tab(label: Int) = MaterialButton(activity, null, R.attr.borderlessButtonStyle).apply {
            setText(label)
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            insetTop = 0
            insetBottom = 0
            setPadding(dp2px(12), 0, dp2px(12), 0)
            val selectedColor = MaterialColors.getColor(this, R.attr.colorOnPrimary, 0xFFFFFFFF.toInt())
            val normalColor = MaterialColors.getColor(this, R.attr.colorOnSurface, 0xFF777777.toInt())
            fun colors(active: Int, idle: Int) = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_selected), intArrayOf()), intArrayOf(active, idle),
            )
            setTextColor(colors(selectedColor, normalColor))
            background = null
            backgroundTintList = null
        }
        val doh = tab(R.string.group_dns_manager_doh)
        val hosts = tab(R.string.group_dns_manager_hosts)
        val tabStrip = FrameLayout(activity).apply {
            minimumHeight = dp2px(44)
            clipChildren = false
        }
        val selectedPill = View(activity).apply {
            background = androidx.core.content.ContextCompat.getDrawable(activity, R.drawable.private_dns_selected_pill)
        }
        tabStrip.addView(selectedPill, FrameLayout.LayoutParams(0, dp2px(36)).apply {
            gravity = Gravity.CENTER_VERTICAL
        })
        tabStrip.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(doh, LinearLayout.LayoutParams(-2, dp2px(44)))
            addView(hosts, LinearLayout.LayoutParams(-2, dp2px(44)))
        }, FrameLayout.LayoutParams(-1, -1))
        root.addView(tabStrip)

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

        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine(false)
            setHorizontallyScrolling(false)
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            gravity = Gravity.TOP or Gravity.START
            typeface = Typeface.MONOSPACE
            textSize = 14f
            setPadding(dp2px(12), dp2px(10), dp2px(12), dp2px(10))
            background = GradientDrawable().apply {
                setStroke(dp2px(1), MaterialColors.getColor(root, R.attr.colorOutline, 0xFF777777.toInt()))
                cornerRadius = dp2px(14).toFloat()
            }
        }
        fun editorHeight(focused: Boolean) = (activity.resources.configuration.screenHeightDp *
            if (focused) 0.58f else 0.42f).toInt().coerceIn(128, 360)
        root.addView(input, LinearLayout.LayoutParams(-1, dp2px(editorHeight(false))).apply {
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
            background = androidx.core.content.ContextCompat.getDrawable(activity, R.drawable.private_dns_selected_pill)
            setTextColor(MaterialColors.getColor(this, R.attr.colorOnPrimary, 0xFFFFFFFF.toInt()))
            isAllCaps = false
            textSize = 14f
            minWidth = 0
            minimumWidth = 0
            setSingleLine(true)
            setPaddingRelative(dp2px(8), 0, dp2px(8), 0)
            visibility = if (activity is SubscriptionConfigActivity) View.GONE else View.VISIBLE
            contentDescription = activity.getText(R.string.subscription_config_view_edit)
        }
        val title = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(pad, dp2px(8), pad - dp2px(8), 0)
            addView(androidx.appcompat.widget.AppCompatTextView(activity).apply {
                setText(R.string.group_dns_manager_title)
                textSize = 20f
                maxLines = 1
                gravity = Gravity.CENTER_VERTICAL
                ellipsize = android.text.TextUtils.TruncateAt.END
                androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                    this, 12, 20, 1, android.util.TypedValue.COMPLEX_UNIT_SP,
                )
                setTypeface(typeface, Typeface.BOLD)
            }, LinearLayout.LayoutParams(0, dp2px(48), 1f).apply { marginEnd = dp2px(4) })
            addView(config, LinearLayout.LayoutParams(-2, dp2px(36)))
        }
        val dialog = MaterialAlertDialogBuilder(activity)
            .setCustomTitle(title)
            .setView(body)
            .create().withDialogBackdrop()

        var hostsTab = showHosts
        var rendering = false
        var busy = false
        var detectionJob: Job? = null
        val canOpenConfig = group.subscription?.link?.isNotBlank() == true || SubscriptionConfigStore.exists(group.id)
        val canDetect = draftSource != null || SubscriptionConfigStore.exists(group.id) ||
            SubscriptionConfigStore.readImportedHosts(group.id) != null
        config.setOnClickListener { activity.startActivity(SubscriptionConfigActivity.intent(activity, group.id, focusDns = true)) }

        fun renderActions() {
            clear.isEnabled = !busy
            cancel.isEnabled = !busy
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
            dialog.setCancelable(!busy)
            dialog.setCanceledOnTouchOutside(!busy)
        }

        fun animateSelectedPill(isHosts: Boolean) {
            val target = if (isHosts) hosts else doh
            val targetWidth = target.width.coerceAtLeast(dp2px(1))
            val targetX = target.left.toFloat()
            val params = selectedPill.layoutParams as FrameLayout.LayoutParams
            if (selectedPill.width == 0) {
                params.width = targetWidth
                selectedPill.layoutParams = params
                selectedPill.x = targetX
            } else {
                selectedPill.animate().x(targetX).setDuration(180).start()
                params.width = targetWidth
                selectedPill.layoutParams = params
            }
        }

        fun showTab(isHosts: Boolean) {
            hostsTab = isHosts
            doh.isSelected = !isHosts
            hosts.isSelected = isHosts
            tabStrip.post { animateSelectedPill(hostsTab) }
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
        listOf(doh to false, hosts to true).forEach { (button, isHosts) ->
            button.setOnClickListener {
                if (hostsTab == isHosts) return@setOnClickListener
                detectionJob?.cancel()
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
        clear.setOnClickListener {
            (if (hostsTab) draft.hosts else draft.doh).clear()
            showTab(hostsTab)
        }
        cancel.setOnClickListener { dialog.dismiss() }
        dialog.setOnDismissListener { detectionJob?.cancel() }
        root.requestFocus()
        showTab(hostsTab)
        dialog.show()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        val visible = Rect()
        val position = IntArray(2)
        val activityDecor = activity.window.decorView
        var lastShift = 0f
        body.viewTreeObserver.addOnGlobalLayoutListener {
            activityDecor.getWindowVisibleDisplayFrame(visible)
            activityDecor.getLocationOnScreen(position)
            val keyboardShown = position[1] + activityDecor.height - visible.bottom > dp2px(120) ||
                ViewCompat.getRootWindowInsets(body)?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true
            val editing = input.hasFocus() && keyboardShown
            val height = dp2px(editorHeight(editing))
            if (input.layoutParams.height != height) input.layoutParams = input.layoutParams.apply { this.height = height }
            val decor = dialog.window?.decorView ?: return@addOnGlobalLayoutListener
            decor.getLocationOnScreen(position)
            val baseTop = position[1] - decor.translationY
            val shift = if (editing) (baseTop - visible.top - dp2px(8)).coerceIn(0f, dp2px(96).toFloat()) else 0f
            if (lastShift != shift) {
                lastShift = shift
                decor.animate().translationY(-shift).setDuration(180).start()
            }
        }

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
                val keyboard = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                keyboard?.hideSoftInputFromWindow(input.windowToken, 0)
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
        context: Context,
        candidates: Map<String, List<String>>,
        previouslySelected: Set<String>?,
        onSelected: (Set<String>) -> Unit,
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
                onSelected(chosen.toSet())
            }.showWithDialogBackdrop()
    }
}
