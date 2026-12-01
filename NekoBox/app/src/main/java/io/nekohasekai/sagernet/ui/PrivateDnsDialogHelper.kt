package io.nekohasekai.sagernet.ui

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.text.InputType
import android.view.Gravity
import androidx.fragment.app.Fragment
import io.nekohasekai.sagernet.group.GroupHostMapping
import io.nekohasekai.sagernet.group.GroupHosts
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.GroupManager
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.group.ClashDnsCandidates
import io.nekohasekai.sagernet.group.RawUpdater
import io.nekohasekai.sagernet.group.SubscriptionConfigStore
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColour
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.widget.ReferenceSwitch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.matsuri.nb4a.SingBoxDnsServerParser

/**
 * Surge-styled quick manager for per-group Private Node DNS (`subscriptionNodeDns` /
 * `autoAdoptNodeDns`) and interactive DoH candidate selection, accessible directly from
 * the Main Screen `⋮` menu and `SubscriptionConfigActivity`.
 */
object PrivateDnsDialogHelper {

    private fun LinearLayout.addSwitch(labelRes: Int, checked: Boolean): ReferenceSwitch {
        val label = TextView(context).apply {
            setText(labelRes)
            setTextColor(context.getColour(R.color.surge_text_primary))
        }
        val toggle = ReferenceSwitch(context).apply {
            isChecked = checked
            contentDescription = label.text
        }
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(label, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(toggle)
            label.setOnClickListener { toggle.performClick() }
        })
        return toggle
    }
    /** Stable toolbar entry; empty basic/subscription groups can create their first setting. */
    fun showForCurrentGroup(fragment: Fragment, hosts: Boolean = false, onSaved: (() -> Unit)? = null) {
        val activity = fragment.activity as? AppCompatActivity ?: return
        val selectedId = DataStore.selectedGroup
        activity.lifecycleScope.launch {
            val groups = withContext(Dispatchers.IO) { SagerDatabase.groupDao.allGroups() }
            if (!fragment.isAdded || activity.isFinishing || activity.isDestroyed) return@launch
            fun open(group: ProxyGroup) {
                if (hosts) showHostsManagerForGroup(activity, group.id, onSaved)
                else showManagerForGroup(activity, group.id, onSaved = onSaved)
            }
            GroupDnsTargetPolicy.current(groups, selectedId)?.let { open(it); return@launch }
            val candidates = GroupDnsTargetPolicy.candidates(groups)
            if (candidates.isEmpty()) {
                Toast.makeText(activity, R.string.group_hosts_no_groups, Toast.LENGTH_SHORT).show()
            } else {
                MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.doh_manager_pick_target)
                    .setItems(candidates.map { it.displayName() }.toTypedArray()) { _, index -> open(candidates[index]) }
                    .setNegativeButton(android.R.string.cancel, null).show()
            }
        }
    }

    fun showHostsManagerForGroup(activity: AppCompatActivity, groupId: Long, onSaved: (() -> Unit)? = null) {
        activity.lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val group = SagerDatabase.groupDao.getById(groupId) ?: return@withContext null
                val inherited = if (group.type == GroupType.SUBSCRIPTION) runCatching {
                    val all = GroupHosts.fromSubscription(SubscriptionConfigStore.read(groupId)?.content.orEmpty())
                    val nodeDomains = SagerDatabase.proxyDao.getByGroup(groupId).mapNotNull { it.requireBean().serverAddress }
                    GroupHosts.nodeRelevantHosts(all, nodeDomains)
                }.getOrDefault(emptyMap()) else emptyMap()
                group to inherited
            } ?: return@launch
            if (activity.isFinishing || activity.isDestroyed) return@launch
            val (group, inherited) = loaded
            val pad = dp2px(DIALOG_PADDING_DP)
            val root = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad / 2, pad, pad / 2)
            }
            root.addView(TextView(activity).apply { setText(R.string.group_hosts_help) })
            val inherit = CheckBox(activity).apply {
                setText(R.string.group_hosts_inherit)
                isChecked = group.hostsOverride == null
            }
            if (group.type == GroupType.SUBSCRIPTION) root.addView(inherit)
            else inherit.isChecked = false
            val input = EditText(activity).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                setSingleLine(false)
                minLines = 5
                maxLines = 12
                gravity = Gravity.TOP or Gravity.START
                setText(group.hostsOverride ?: if (inherited.isEmpty()) "" else GroupHosts.dump(inherited))
                isEnabled = !inherit.isChecked
                hint = "node.example: [192.0.2.1, 2001:db8::1]\nalias.example: node.example"
            }
            root.addView(input)
            inherit.setOnCheckedChangeListener { _, checked -> input.isEnabled = !checked }
            val apply = root.addSwitch(R.string.group_hosts_apply, group.applyHosts)
            root.addView(TextView(activity).apply { setText(R.string.group_hosts_restore_help) })
            val dialog = MaterialAlertDialogBuilder(activity)
                .setTitle(activity.getString(R.string.group_hosts_title, group.displayName()))
                .setView(ScrollView(activity).apply { addView(root) })
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(R.string.group_hosts_clear, null)
                .setPositiveButton(R.string.save, null).create()
            dialog.show()
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                inherit.isChecked = false
                input.setText("")
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val text = input.text.toString().trim()
                if (!inherit.isChecked && runCatching { GroupHosts.parseHosts(text) }.isFailure) {
                    input.error = activity.getString(R.string.group_hosts_invalid)
                    return@setOnClickListener
                }
                val override = if (inherit.isChecked) null else text
                val mapped = apply.isChecked
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
                activity.lifecycleScope.launch saveHosts@ {
                    val saved = runCatching {
                        withContext(Dispatchers.IO) {
                            val latest = SagerDatabase.groupDao.getById(groupId) ?: error("Group removed")
                            latest.hostsOverride = override
                            latest.applyHosts = mapped
                            GroupManager.updateGroup(latest)
                        }
                    }.isSuccess
                    if (activity.isFinishing || activity.isDestroyed) return@saveHosts
                    if (saved) {
                        if (DataStore.serviceState.connected) SagerNet.reloadService()
                        dialog.dismiss()
                        onSaved?.invoke()
                    } else {
                        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true
                        Toast.makeText(activity, R.string.group_hosts_save_failed, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private const val DIALOG_PADDING_DP = 20
    private const val INPUT_MIN_LINES = 3
    private const val INPUT_MAX_LINES = 7

    /**
     * Opens the DoH Manager dialog for [groupId] on [activity].
     *
     * @param activity Host activity providing lifecycle and UI context.
     * @param groupId Target [ProxyGroup] ID whose DoH/DNS settings are managed.
     * @param autoInspectDns When `true` on a subscription group without active manual/adopted DoH,
     * immediately opens the subscription DNS candidate detection flow on top of the manager.
     * @param onSaved Optional callback invoked on the main thread after changes are persisted.
     */
    fun showManagerForGroup(
        activity: AppCompatActivity,
        groupId: Long,
        autoInspectDns: Boolean = false,
        onSaved: (() -> Unit)? = null,
    ) {
        activity.lifecycleScope.launch {
            val group = withContext(Dispatchers.IO) {
                SagerDatabase.groupDao.getById(groupId)
            }
            if (group == null || activity.isFinishing || activity.isDestroyed) return@launch
            presentManagerDialog(activity, group, autoInspectDns, onSaved)
        }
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
        onSelected: (String) -> Unit,
    ): AlertDialog {
        val pad = dp2px(DIALOG_PADDING_DP)
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
        }

        fun addParagraph(text: CharSequence, isBold: Boolean = false): TextView =
            TextView(context).apply {
                this.text = text
                setTextColor(context.getColour(if (isBold) R.color.surge_text_primary else R.color.surge_text_secondary))
                textSize = if (isBold) 13.5f else 12.5f
                if (isBold) setTypeface(typeface, Typeface.BOLD)
                setPadding(0, pad / 4, 0, pad / 4)
            }.also(container::addView)

        addParagraph(context.getText(R.string.group_dns_candidates_help))
        if (profile.truncated) {
            addParagraph(context.getString(R.string.group_dns_candidates_truncated, ClashDnsCandidates.MAX_ROWS))
        }

        val selectableSet = profile.rows.mapNotNull { it.selectable }.toSet()
        val chosen = initialEndpoints.lineSequence()
            .map { it.trim() }
            .filter { it in selectableSet }
            .toCollection(linkedSetOf())
        val checkBoxes = ArrayList<Pair<String, CheckBox>>()

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.group_dns_candidates_title)
            .setView(ScrollView(context).apply { addView(container) })
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.group_dns_candidates_use, null)
            .create()

        fun refreshOrderLabels() {
            val orderByEndpoint = chosen.withIndex().associate { it.value to (it.index + 1) }
            for ((endpoint, checkBox) in checkBoxes) {
                val orderIndex = orderByEndpoint[endpoint]
                checkBox.isChecked = orderIndex != null
                checkBox.text = if (orderIndex == null) {
                    endpoint
                } else {
                    context.getString(R.string.group_dns_candidates_order, orderIndex, endpoint)
                }
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = chosen.isNotEmpty()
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
                    setTextColor(context.getColour(R.color.surge_text_primary))
                    setOnClickListener {
                        if (isChecked) chosen.add(endpoint) else chosen.remove(endpoint)
                        refreshOrderLabels()
                    }
                }
                container.addView(box)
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
            if (chosen.isNotEmpty()) {
                onSelected(chosen.joinToString("\n"))
            }
            dialog.dismiss()
        }
        refreshOrderLabels()
        return dialog
    }

    private fun presentManagerDialog(
        activity: AppCompatActivity,
        group: ProxyGroup,
        autoInspectDns: Boolean,
        onSaved: (() -> Unit)?,
    ) {
        val pad = dp2px(DIALOG_PADDING_DP)
        val isSubscription = group.type == GroupType.SUBSCRIPTION
        val subscription = group.subscription
        val initialManualDns = group.manualNodeDns().orEmpty()
        val adoptedList = subscription?.adoptedNodeDns
            ?.lineSequence()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toList()
            .orEmpty()

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 4)
        }

        val statusSummary = TextView(activity).apply {
            textSize = 12.5f
            setTextColor(activity.getColour(R.color.surge_text_secondary))
            setPadding(0, 0, 0, dp2px(6))
        }
        root.addView(statusSummary)
        root.addView(MaterialButton(activity, null, R.attr.materialButtonOutlinedStyle).apply {
            setText(R.string.group_hosts_entry)
            isAllCaps = false
            setOnClickListener { showHostsManagerForGroup(activity, group.id, onSaved) }
        })

        val cachedScanBanner = TextView(activity).apply {
            textSize = 12f
            setTextColor(activity.getColour(R.color.surge_text_secondary))
            setPadding(0, 0, 0, dp2px(8))
        }
        if (isSubscription) {
            root.addView(cachedScanBanner)
        }

        val autoAdoptSwitch = if (isSubscription) {
            root.addSwitch(R.string.subscription_auto_adopt_node_dns, subscription?.autoAdoptNodeDns == true)
        } else ReferenceSwitch(activity)

        val manualLabel = TextView(activity).apply {
            text = activity.getString(R.string.private_dns_manual_input_label)
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(activity.getColour(R.color.surge_text_primary))
            setPadding(0, dp2px(4), 0, dp2px(4))
        }
        root.addView(manualLabel)

        val manualInput = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(false)
            minLines = INPUT_MIN_LINES
            maxLines = INPUT_MAX_LINES
            gravity = Gravity.TOP or Gravity.START
            hint = activity.getString(R.string.private_dns_manual_input_hint)
            setText(initialManualDns)
            textSize = 13f
        }
        root.addView(manualInput)

        fun refreshStatusLabel() {
            val manualCount = manualInput.text.toString()
                .lineSequence()
                .count { it.trim().isNotEmpty() }
            statusSummary.text = when {
                manualCount > 0 -> activity.getString(R.string.private_dns_status_manual, manualCount)
                isSubscription && autoAdoptSwitch.isChecked && adoptedList.isNotEmpty() -> {
                    val detailText = if (DataStore.hideNodeAddress) {
                        adoptedList.joinToString(" , ") { io.nekohasekai.sagernet.ipinfo.AddressRedactor.scrub(it) }
                    } else {
                        adoptedList.joinToString(" , ")
                    }
                    activity.getString(
                        R.string.private_dns_status_adopted_detail,
                        adoptedList.size,
                        detailText,
                    )
                }
                isSubscription && autoAdoptSwitch.isChecked ->
                    activity.getString(R.string.group_node_dns_waiting)
                else -> activity.getString(R.string.group_node_dns_default)
            }
        }
        autoAdoptSwitch.setOnCheckedChangeListener { _, _ -> refreshStatusLabel() }
        refreshStatusLabel()

        val triggerDetectSubscriptionDns: () -> Unit = {
            loadAndPickSubscriptionDns(activity, group, manualInput.text.toString()) { chosen ->
                manualInput.setText(chosen)
                refreshStatusLabel()
            }
        }

        if (isSubscription) {
            val actionsRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setPadding(0, dp2px(8), 0, 0)
            }
            val extractBtn = MaterialButton(
                activity,
                null,
                R.attr.materialButtonOutlinedStyle,
            ).apply {
                text = activity.getString(R.string.doh_manager_detect_now)
                isAllCaps = false
                textSize = 12f
            }
            val viewConfigBtn = MaterialButton(
                activity,
                null,
                R.attr.materialButtonOutlinedStyle,
            ).apply {
                text = activity.getString(R.string.subscription_config_view_edit_short)
                isAllCaps = false
                textSize = 12f
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = dp2px(8) }
                layoutParams = lp
            }
            actionsRow.addView(extractBtn)
            actionsRow.addView(viewConfigBtn)
            root.addView(actionsRow)

            extractBtn.setOnClickListener { triggerDetectSubscriptionDns() }
            viewConfigBtn.setOnClickListener {
                activity.startActivity(
                    Intent(activity, SubscriptionConfigActivity::class.java).apply {
                        putExtra(SubscriptionConfigActivity.EXTRA_GROUP_ID, group.id)
                        putExtra(SubscriptionConfigActivity.EXTRA_FOCUS_DNS, true)
                    }
                )
            }

            // Immediately scan cached subscription config in the background to surface detected DoH count.
            activity.lifecycleScope.launch {
                val detectedCount = withContext(Dispatchers.IO) {
                    val cached = SubscriptionConfigStore.read(group.id)?.content.orEmpty()
                    if (cached.isBlank()) {
                        0
                    } else {
                        ClashDnsCandidates.parseOrScanInteractive(cached).rows.count { it.selectable != null }
                    }
                }
                if (activity.isFinishing || activity.isDestroyed) return@launch
                cachedScanBanner.text = if (detectedCount > 0) {
                    activity.getString(R.string.doh_manager_detect_summary_found, detectedCount)
                } else {
                    activity.getString(R.string.doh_manager_detect_summary_empty)
                }
            }
        }

        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.group_dns_hosts_manager_title, group.displayName()))
            .setView(ScrollView(activity).apply { addView(root) })
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.private_dns_clear_manual, null)
            .setPositiveButton(R.string.save, null)
            .create()

        dialog.show()

        // When invoked from the main toolbar "DoH Manager" shortcut on a subscription group,
        // automatically launch the subscription DNS candidate detector if no DoH is active yet.
        if (isSubscription && autoInspectDns && initialManualDns.isBlank() && adoptedList.isEmpty()) {
            triggerDetectSubscriptionDns()
        }

        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
            manualInput.setText("")
            refreshStatusLabel()
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
            val rawManual = manualInput.text.toString()
            if (!validateManualDnsLines(activity, rawManual)) return@setOnClickListener
            val autoAdoptChecked = isSubscription && autoAdoptSwitch.isChecked
            savePrivateDnsSettings(activity, group.id, rawManual, autoAdoptChecked) {
                dialog.dismiss()
                onSaved?.invoke()
            }
        }
    }

    internal fun validateManualDnsLines(context: Context, rawText: String): Boolean {
        val lines = rawText.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
        if (lines.isEmpty()) return true
        return runCatching {
            lines.forEach { endpoint ->
                SingBoxDnsServerParser.parseGroupNodeDns(endpoint, "dns-group-validate")
            }
        }.onFailure {
            Toast.makeText(context, R.string.group_node_dns_invalid, Toast.LENGTH_SHORT).show()
        }.isSuccess
    }

    private fun savePrivateDnsSettings(
        activity: AppCompatActivity,
        groupId: Long,
        rawManualDns: String,
        autoAdoptEnabled: Boolean,
        onComplete: () -> Unit,
    ) {
        runOnDefaultDispatcher {
            val latestGroup = SagerDatabase.groupDao.getById(groupId) ?: return@runOnDefaultDispatcher
            latestGroup.saveManualNodeDns(rawManualDns)
            if (latestGroup.type == GroupType.SUBSCRIPTION) {
                latestGroup.subscription?.let { sub ->
                    sub.autoAdoptNodeDns = autoAdoptEnabled
                    if (autoAdoptEnabled && sub.adoptedNodeDns.isNullOrBlank()) {
                        SubscriptionConfigStore.read(groupId)?.let { cached ->
                            val autoCandidates = RawUpdater.extractClashProxyServerNameservers(cached.content)
                            if (autoCandidates.isNotEmpty()) {
                                sub.adoptedNodeDns = autoCandidates.joinToString("\n")
                            }
                        }
                    }
                }
            }
            GroupManager.updateGroup(latestGroup)
            onMainDispatcher {
                if (DataStore.serviceState.connected) {
                    SagerNet.reloadService()
                }
                if (!activity.isFinishing && !activity.isDestroyed) {
                    Toast.makeText(activity, R.string.private_dns_saved_toast, Toast.LENGTH_SHORT).show()
                    onComplete()
                }
            }
        }
    }

    private fun loadAndPickSubscriptionDns(
        activity: AppCompatActivity,
        group: ProxyGroup,
        currentManual: String,
        onPicked: (String) -> Unit,
    ) {
        val link = group.subscription?.link.orEmpty()
        if (link.isBlank() && !SubscriptionConfigStore.exists(group.id)) {
            Toast.makeText(activity, R.string.group_dns_candidates_failed, Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(activity, R.string.group_dns_candidates_loading, Toast.LENGTH_SHORT).show()
        val customUa = group.subscription?.customUserAgent?.trim()?.takeIf { it.isNotEmpty() }
        val forceProxy = DataStore.serviceState.connected
        activity.lifecycleScope.launch {
            val profile = try {
                withContext(Dispatchers.IO) {
                    if (link.isNotBlank()) {
                        RawUpdater.inspectSubscriptionDns(
                            link = link,
                            userAgents = RawUpdater.DNS_CANDIDATE_USER_AGENTS,
                            forceProxy = forceProxy,
                            customUserAgent = customUa,
                            groupId = group.id,
                            preferCached = true,
                        )
                    } else {
                        val cached = SubscriptionConfigStore.read(group.id)?.content.orEmpty()
                        ClashDnsCandidates.parseOrScanInteractive(cached)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (activity.isFinishing || activity.isDestroyed) return@launch
            when {
                profile == null -> Toast.makeText(activity, R.string.group_dns_candidates_failed, Toast.LENGTH_SHORT).show()
                !profile.hasDns || profile.rows.isEmpty() ->
                    Toast.makeText(activity, R.string.group_dns_candidates_no_dns_meta, Toast.LENGTH_LONG).show()
                else -> showCandidatePickerDialog(activity, profile, currentManual, onPicked)
            }
        }
    }
}
