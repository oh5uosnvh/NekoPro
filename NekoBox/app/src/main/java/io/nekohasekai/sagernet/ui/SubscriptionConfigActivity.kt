package io.nekohasekai.sagernet.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.Layout
import android.text.TextWatcher
import android.text.format.Formatter
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup.MarginLayoutParams
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.lifecycleScope
import com.github.shadowsocks.plugin.Empty
import com.github.shadowsocks.plugin.fragment.AlertDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.button.MaterialButton
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.databinding.LayoutSubscriptionConfigBinding
import io.nekohasekai.sagernet.group.ClashDnsCandidates
import io.nekohasekai.sagernet.group.GroupDnsManagement
import io.nekohasekai.sagernet.group.RawUpdater
import io.nekohasekai.sagernet.group.StoredSubscriptionConfig
import io.nekohasekai.sagernet.group.SubscriptionConfigStore
import io.nekohasekai.sagernet.group.SubscriptionConfigFileStore
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColour
import io.nekohasekai.sagernet.widget.ListListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.matsuri.nb4a.ui.ExtendedKeyboard
import moe.matsuri.nb4a.utils.Util

/**
 * FlClash-inspired viewer and editor for a subscription group's locally persisted raw
 * configuration file (`YAML` / `JSON` / `Surge .conf` / `URI list`).
 *
 * Allows users to:
 * 1. View or edit the downloaded subscription configuration file directly on device.
 * 2. Jump straight to the `dns:` section or preview only the `dns:` snippet.
 * 3. Extract and adopt Private DoH / DNS endpoints into the group's Private DNS setting.
 * 4. Re-fetch the raw configuration with selectable Clash/FlClash User-Agents, or save
 *    edits and re-parse the group's proxy nodes atomically.
 */
class SubscriptionConfigActivity : ThemedActivity() {

    private lateinit var binding: LayoutSubscriptionConfigBinding
    private var groupId: Long = 0L
    private var focusDnsOnLoad: Boolean = false
    private var savedText = ""
    private var snapshotAtMs = 0L
    private val hasUnsavedEdits: Boolean get() = !savedText.contentEquals(binding.editor.text ?: "")
    private var isSuppressingDirtyTracking: Boolean = false
    private var isBusy: Boolean = false
    private var canFetch = false
    private var ready = false
    private var basicGroup = false
    private var wordWrap = false
    private val history = ConfigEditHistory()
    private lateinit var findInput: EditText
    private lateinit var replacementInput: EditText

    class UnsavedChangesDialogFragment : AlertDialogFragment<Empty, Empty>() {
        override fun AlertDialog.Builder.prepare(listener: DialogInterface.OnClickListener) {
            setTitle(R.string.unsaved_changes_prompt)
            setPositiveButton(R.string.yes) { _, _ ->
                (requireActivity() as? SubscriptionConfigActivity)?.saveAndApplyEditedConfig()
            }
            setNegativeButton(R.string.no) { _, _ ->
                requireActivity().finish()
            }
            setNeutralButton(android.R.string.cancel, null)
        }
    }

    @SuppressLint("InlinedApi")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        groupId = intent.getLongExtra(EXTRA_GROUP_ID, 0L)
        focusDnsOnLoad = intent.getBooleanExtra(EXTRA_FOCUS_DNS, false)
        if (groupId <= 0L) {
            finish()
            return
        }

        binding = LayoutSubscriptionConfigBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        wordWrap = savedInstanceState?.getBoolean("word_wrap") ?: false

        setSupportActionBar(findViewById(R.id.toolbar))
        supportActionBar?.apply {
            setTitle(R.string.subscription_config_title)
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.ic_navigation_close)
        }

        setupEditorAndKeyboard()
        setupQuickActions()
        setupSearchPanel()
        updateActions()
        loadInitialSubscriptionConfig()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("word_wrap", wordWrap)
        super.onSaveInstanceState(outState)
    }

    private fun setupEditorAndKeyboard() {
        binding.editor.apply {
            if (Build.VERSION.SDK_INT >= 23) breakStrategy = Layout.BREAK_STRATEGY_SIMPLE
            setHorizontallyScrolling(!wordWrap)
            addTextChangedListener(object : TextWatcher {
                private var removed = ""
                override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {
                    if (!isSuppressingDirtyTracking) removed = s.subSequence(start, start + count).toString()
                }
                override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
                    if (!isSuppressingDirtyTracking) {
                        history.record(ConfigEditHistory.Change(start, removed, s.subSequence(start, start + count).toString()))
                        invalidateOptionsMenu()
                    }
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }

        binding.actionTab.setOnClickListener { insert("  ") }
        binding.actionUndo.setOnClickListener { replay(undo = true) }
        binding.actionRedo.setOnClickListener { replay(undo = false) }

        val extendedKeyboard = findViewById<ExtendedKeyboard>(R.id.extended_keyboard)
        extendedKeyboard.setKeyListener { symbol -> insert(symbol) }
        extendedKeyboard.setHasFixedSize(true)
        extendedKeyboard.submitList(listOf(":", "-", "#", "/", ".", "_", "\"", "[", "]", "{", "}"))
        extendedKeyboard.setBackgroundColor(getColour(R.color.surge_canvas))

        val keyboardContainer = findViewById<LinearLayout>(R.id.keyboard_container)
        ViewCompat.setOnApplyWindowInsetsListener(keyboardContainer) { v, windowInsets ->
            val imeInsets = windowInsets.getInsets(WindowInsetsCompat.Type.ime())
            val systemBarInsets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            val isImeVisible = windowInsets.isVisible(WindowInsetsCompat.Type.ime())
            v.updateLayoutParams<MarginLayoutParams> {
                bottomMargin = if (isImeVisible) {
                    (imeInsets.bottom - systemBarInsets.bottom).coerceAtLeast(0)
                } else {
                    0
                }
            }
            WindowInsetsCompat.CONSUMED
        }
        ViewCompat.setOnApplyWindowInsetsListener(binding.root, ListListener)
    }

    private fun setupQuickActions() {
        binding.btnJumpDns.setOnClickListener {
            jumpToDnsSection(showToastWhenMissing = true)
        }
        binding.btnExtractDns.setOnClickListener {
            extractPrivateDnsFromEditor()
        }
        binding.btnPreviewDnsSnippet.setOnClickListener {
            showDnsSnippetDialog()
        }
    }

    private fun insert(value: String) {
        if (isBusy || !ready) return
        val editor = binding.editor
        val start = minOf(editor.selectionStart, editor.selectionEnd).coerceAtLeast(0)
        val end = maxOf(editor.selectionStart, editor.selectionEnd).coerceAtLeast(start)
        editor.text?.replace(start, end, value)
        editor.setSelection(start + value.length)
    }

    private fun replay(undo: Boolean) {
        if (isBusy || !ready) return
        val change = (if (undo) history.undo() else history.redo()) ?: return
        isSuppressingDirtyTracking = true
        try {
            binding.editor.text?.replace(change.start, change.start + change.before.length, change.after)
            binding.editor.setSelection(change.start + change.after.length)
        } finally {
            isSuppressingDirtyTracking = false
        }
        invalidateOptionsMenu()
    }

    private fun setupSearchPanel() {
        fun field(label: Int) = EditText(this).apply {
            setHint(label)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_ACTION_SEARCH
            if (Build.VERSION.SDK_INT >= 26) importantForAutofill = EditText.IMPORTANT_FOR_AUTOFILL_NO
            setSingleLine()
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        fun button(label: Int, glyph: String? = null, action: () -> Unit) =
            MaterialButton(this, null, R.attr.borderlessButtonStyle).apply {
                text = glyph ?: getString(label)
                contentDescription = getString(label)
                minimumWidth = dp2px(40)
                minWidth = dp2px(40)
                setPadding(dp2px(4), 0, dp2px(4), 0)
                isAllCaps = false
                setOnClickListener { action() }
            }
        findInput = field(R.string.subscription_config_find)
        replacementInput = field(R.string.subscription_config_replacement)
        val panel = binding.searchPanel
        panel.addView(LinearLayout(this).apply {
            addView(findInput)
            addView(button(R.string.subscription_config_previous_match, "↑") { find(backwards = true) })
            addView(button(R.string.subscription_config_next_match, "↓") { find() })
            addView(button(R.string.subscription_config_close_search, "×") { showSearchPanel(false) })
        })
        panel.addView(LinearLayout(this).apply {
            addView(replacementInput)
            addView(button(R.string.subscription_config_replace) { replace(all = false) })
            addView(button(R.string.subscription_config_replace_all) { replace(all = true) })
        })
        findInput.addTextChangedListener { findInput.error = null }
        findInput.setOnEditorActionListener { _, action, _ ->
            if (action != EditorInfo.IME_ACTION_SEARCH) return@setOnEditorActionListener false
            find()
            true
        }
    }

    private fun showSearchPanel(show: Boolean) {
        if (show && (!ready || isBusy)) return
        binding.searchPanel.isVisible = show
        val keyboard = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        if (show) {
            findInput.requestFocus()
            keyboard.showSoftInput(findInput, InputMethodManager.SHOW_IMPLICIT)
        } else {
            keyboard.hideSoftInputFromWindow(binding.searchPanel.windowToken, 0)
            binding.editor.requestFocus()
        }
    }

    private fun find(backwards: Boolean = false, from: Int? = null) {
        if (!ready || isBusy) return
        val editor = binding.editor
        val text = editor.text ?: return
        val query = findInput.text.toString()
        if (query.isEmpty()) return
        val start = from ?: if (backwards) minOf(editor.selectionStart, editor.selectionEnd) - 1
            else maxOf(editor.selectionStart, editor.selectionEnd)
        val match = ConfigEditorSearch.match(text, query, start, backwards)
        if (match < 0) {
            findInput.error = getString(R.string.subscription_config_no_matches)
        } else {
            findInput.error = null
            editor.requestFocus()
            editor.setSelection(match, match + query.length)
            editor.bringPointIntoView(match)
        }
    }

    private fun replace(all: Boolean) {
        if (!ready || isBusy) return
        val editor = binding.editor
        val text = editor.text ?: return
        val query = findInput.text.toString()
        if (query.isEmpty()) return
        val replacement = replacementInput.text.toString()
        val limit = SubscriptionConfigFileStore.MAX_CONFIG_BYTES
        if (all) {
            val updated = try {
                ConfigEditorSearch.replaceAll(text.toString(), query, replacement, limit)
            } catch (_: IllegalArgumentException) {
                replacementInput.error = getString(R.string.subscription_config_too_large)
                return
            }
            if (updated == null) {
                findInput.error = getString(R.string.subscription_config_no_matches)
            } else if (!updated.contentEquals(text)) {
                text.replace(0, text.length, updated)
            }
            return
        }
        val start = minOf(editor.selectionStart, editor.selectionEnd)
        val end = maxOf(editor.selectionStart, editor.selectionEnd)
        val match = if (end - start == query.length && ConfigEditorSearch.matchesAt(text, query, start)) start
            else ConfigEditorSearch.match(text, query, end, backwards = false)
        if (match < 0) {
            findInput.error = getString(R.string.subscription_config_no_matches)
        } else if (text.length.toLong() - query.length + replacement.length > limit) {
            replacementInput.error = getString(R.string.subscription_config_too_large)
        } else {
            text.replace(match, match + query.length, replacement)
            find(from = match + replacement.length)
        }
    }

    private fun updateActions() {
        binding.editor.isEnabled = ready && !isBusy
        binding.configLoadingProgress.isVisible = isBusy
        val editable = ready && !isBusy
        binding.actionTab.isEnabled = editable
        binding.actionUndo.isEnabled = editable
        binding.actionRedo.isEnabled = editable
        binding.btnJumpDns.isEnabled = editable
        binding.btnExtractDns.isEnabled = editable
        binding.btnPreviewDnsSnippet.isEnabled = editable
        invalidateOptionsMenu()
    }

    private fun setOriginalText(content: String) {
        isSuppressingDirtyTracking = true
        try {
            binding.editor.setText(content)
            savedText = content
            history.clear()
        } finally {
            isSuppressingDirtyTracking = false
        }
    }

    private fun updateMetaBanner(group: ProxyGroup, stored: StoredSubscriptionConfig?) {
        supportActionBar?.subtitle = group.displayName()
        binding.subscriptionConfigMeta.text = if (stored != null) {
            val formattedSize = Formatter.formatFileSize(this, stored.sizeBytes.toLong())
            val formattedTime = Util.timeStamp2Text(stored.updatedAtMs)
            val uaLabel = stored.userAgent.ifBlank { "auto" }
            getString(R.string.subscription_config_meta_cached, formattedSize, uaLabel, formattedTime)
        } else if (canFetch) {
            getString(R.string.subscription_config_meta_uncached)
        } else getString(R.string.subscription_config_source_missing)
    }

    private fun loadInitialSubscriptionConfig() {
        lifecycleScope.launch {
            val (group, cached) = withContext(Dispatchers.IO) {
                val grp = SagerDatabase.groupDao.getById(groupId)
                val file = SubscriptionConfigStore.read(groupId)
                grp to file
            }
            if (group == null || group.type !in setOf(GroupType.BASIC, GroupType.SUBSCRIPTION)) {
                finish()
                return@launch
            }
            basicGroup = group.type == GroupType.BASIC
            if (basicGroup) supportActionBar?.setTitle(R.string.group_config_title)
            canFetch = !group.subscription?.link.isNullOrBlank()
            snapshotAtMs = cached?.updatedAtMs ?: 0L
            updateMetaBanner(group, cached)
            if (cached != null) {
                ready = true
                setOriginalText(cached.content)
                if (focusDnsOnLoad) {
                    binding.editor.post { jumpToDnsSection(showToastWhenMissing = false) }
                }
            } else if (canFetch) {
                // Automatically download the raw configuration on first open if not yet cached on disk.
                fetchRemoteSubscriptionConfig(preferredUserAgents = null)
            }
            updateActions()
        }
    }

    private fun jumpToDnsSection(showToastWhenMissing: Boolean) {
        val currentText = binding.editor.text?.toString().orEmpty()
        val offset = SubscriptionConfigStore.findDnsSectionOffset(currentText)
        if (offset < 0) {
            if (showToastWhenMissing) {
                Toast.makeText(this, R.string.subscription_config_dns_not_found, Toast.LENGTH_SHORT).show()
            }
            return
        }
        val safeOffset = offset.coerceIn(0, currentText.length)
        binding.editor.requestFocus()
        binding.editor.setSelection(safeOffset)
        binding.editor.post {
            val layout = binding.editor.layout ?: return@post
            val line = layout.getLineForOffset(safeOffset)
            val targetY = (layout.getLineTop(line) - binding.editor.height / 5).coerceAtLeast(0)
            binding.editor.scrollTo(0, targetY)
        }
    }

    private fun showDnsSnippetDialog() {
        val currentText = binding.editor.text?.toString().orEmpty()
        val snippet = SubscriptionConfigStore.extractDnsSectionSnippet(currentText)
        if (snippet.isNullOrBlank()) {
            Toast.makeText(this, R.string.subscription_config_dns_not_found, Toast.LENGTH_SHORT).show()
            return
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.subscription_config_view_dns_only)
            .setMessage(snippet)
            .setPositiveButton(R.string.subscription_config_extract_dns) { _, _ ->
                extractPrivateDnsFromEditor()
            }
            .setNeutralButton(R.string.action_copy) { _, _ ->
                val copied = SagerNet.trySetPrimaryClip(snippet)
                Toast.makeText(
                    this,
                    if (copied) R.string.action_export_msg else R.string.action_export_err,
                    Toast.LENGTH_SHORT,
                ).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.show()
    }

    private fun extractPrivateDnsFromEditor() {
        val currentText = binding.editor.text?.toString().orEmpty()
        if (currentText.isBlank()) {
            Toast.makeText(this, R.string.subscription_config_dns_not_found, Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            val (group, profile) = withContext(Dispatchers.IO) {
                val grp = SagerDatabase.groupDao.getById(groupId)
                val parsed = ClashDnsCandidates.parseOrScanInteractive(currentText)
                grp to parsed
            }
            if (group == null || isFinishing || isDestroyed) return@launch
            if (!profile.hasDns || profile.rows.isEmpty()) {
                Toast.makeText(this@SubscriptionConfigActivity, R.string.group_dns_candidates_no_dns_meta, Toast.LENGTH_LONG).show()
                return@launch
            }
            PrivateDnsDialogHelper.showCandidatePickerDialog(
                context = this@SubscriptionConfigActivity,
                profile = profile,
                initialEndpoints = group.dohOverride ?: group.subscription?.adoptedNodeDns.orEmpty(),
                selectPolicies = group.dohOverride == null,
            ) { selectedEndpoints ->
                lifecycleScope.launch {
                    try {
                        GroupDnsManagement.saveDetectedDoh(groupId, selectedEndpoints)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        Toast.makeText(this@SubscriptionConfigActivity, R.string.group_dns_manager_save_failed, Toast.LENGTH_SHORT).show()
                        return@launch
                    }
                    Toast.makeText(
                        this@SubscriptionConfigActivity,
                        R.string.private_dns_saved_toast,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    private fun fetchRemoteSubscriptionConfig(preferredUserAgents: List<String>?) {
        if (isBusy || !canFetch) return
        isBusy = true
        updateActions()
        lifecycleScope.launch {
            val forceProxy = DataStore.serviceState.connected
            try {
                val body = withContext(Dispatchers.IO) {
                    val subscription = checkNotNull(SagerDatabase.groupDao.getById(groupId)?.subscription)
                    RawUpdater.fetchSubscriptionConfigText(
                        link = subscription.link.orEmpty(),
                        userAgents = preferredUserAgents ?: RawUpdater.DNS_CANDIDATE_USER_AGENTS,
                        forceProxy = forceProxy,
                        customUserAgent = subscription.customUserAgent.takeIf { preferredUserAgents == null },
                    ).first
                }
                if (!isFinishing && !isDestroyed) {
                    ready = true
                    binding.subscriptionConfigMeta.setText(R.string.subscription_config_remote_draft)
                    binding.editor.text?.let { it.replace(0, it.length, body) }
                    if (focusDnsOnLoad) {
                        binding.editor.post { jumpToDnsSection(showToastWhenMissing = false) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (!isFinishing && !isDestroyed) {
                    Toast.makeText(this@SubscriptionConfigActivity, R.string.group_dns_candidates_failed, Toast.LENGTH_LONG).show()
                }
            } finally {
                isBusy = false
                if (!isFinishing && !isDestroyed) {
                    updateActions()
                }
            }
        }
    }

    private fun confirmFetchRemoteSubscriptionConfig(preferredUserAgents: List<String>?) {
        if (isBusy) return
        lifecycleScope.launch {
            val hasLocalEdit = hasUnsavedEdits || withContext(Dispatchers.IO) {
                SubscriptionConfigStore.isLocalEdit(groupId)
            }
            if (!hasLocalEdit) {
                fetchRemoteSubscriptionConfig(preferredUserAgents)
                return@launch
            }
            if (isFinishing || isDestroyed) return@launch
            MaterialAlertDialogBuilder(this@SubscriptionConfigActivity)
                .setTitle(R.string.subscription_config_overwrite_title)
                .setMessage(R.string.subscription_config_overwrite_message)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    fetchRemoteSubscriptionConfig(preferredUserAgents)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun showUserAgentPickerForFetch() {
        val labels = arrayOf(
            getString(R.string.group_dns_client_flclash),
            getString(R.string.group_dns_client_verge),
            getString(R.string.group_dns_client_meta),
            getString(R.string.group_dns_client_nekopro),
        )
        val agents = RawUpdater.DNS_CANDIDATE_USER_AGENTS
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.group_dns_candidates_pick_client)
            .setItems(labels) { _, which ->
                val chosen = listOfNotNull(agents.getOrNull(which))
                confirmFetchRemoteSubscriptionConfig(preferredUserAgents = chosen)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    fun saveAndApplyEditedConfig() {
        if (isBusy || !ready || !hasUnsavedEdits) return
        val editedText = binding.editor.text?.toString().orEmpty()
        if (editedText.isBlank()) {
            Toast.makeText(this, R.string.no_proxies_found_in_subscription, Toast.LENGTH_SHORT).show()
            return
        }
        isBusy = true
        updateActions()
        lifecycleScope.launch {
            try {
                val committedCount = withContext(Dispatchers.IO) {
                    val group = SagerDatabase.groupDao.getById(groupId)
                        ?: error("Subscription group no longer exists")
                    RawUpdater.applyEditedSubscriptionConfig(group, editedText, expectedSnapshotAtMs = snapshotAtMs)
                }
                savedText = editedText
                if (committedCount > 0 && DataStore.serviceState.connected) {
                    SagerNet.reloadService()
                }
                Toast.makeText(
                    this@SubscriptionConfigActivity,
                    if (committedCount == 0) getString(R.string.subscription_config_source_saved)
                    else getString(R.string.subscription_config_applied_toast, committedCount),
                    Toast.LENGTH_SHORT,
                ).show()
                finish()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (!isFinishing && !isDestroyed) {
                    MaterialAlertDialogBuilder(this@SubscriptionConfigActivity)
                        .setTitle(R.string.error_title)
                        .setMessage(R.string.subscription_config_save_failed)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            } finally {
                isBusy = false
                if (!isFinishing && !isDestroyed) {
                    updateActions()
                }
            }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.subscription_config_menu, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.action_fetch_remote_config)?.apply { isVisible = canFetch; isEnabled = !isBusy }
        menu.findItem(R.id.action_switch_fetch_ua)?.apply { isVisible = canFetch; isEnabled = !isBusy }
        menu.findItem(R.id.action_apply)?.apply {
            isEnabled = ready && !isBusy && hasUnsavedEdits
            if (basicGroup) setTitle(R.string.save)
        }
        menu.findItem(R.id.action_config_search)?.isEnabled = ready && !isBusy
        menu.findItem(R.id.action_config_wrap)?.isChecked = wordWrap
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_config_search -> {
                showSearchPanel(!binding.searchPanel.isVisible)
                return true
            }
            R.id.action_config_wrap -> {
                wordWrap = !wordWrap
                item.isChecked = wordWrap
                binding.editor.setHorizontallyScrolling(!wordWrap)
                if (wordWrap) binding.editor.scrollTo(0, binding.editor.scrollY)
                return true
            }
            R.id.action_fetch_remote_config -> {
                confirmFetchRemoteSubscriptionConfig(preferredUserAgents = null)
                return true
            }
            R.id.action_switch_fetch_ua -> {
                showUserAgentPickerForFetch()
                return true
            }
            R.id.action_apply -> {
                saveAndApplyEditedConfig()
                return true
            }
        }
        return super.onOptionsItemSelected(item)
    }

    override fun onKeyShortcut(keyCode: Int, event: KeyEvent): Boolean {
        if (event.isCtrlPressed) when (keyCode) {
            KeyEvent.KEYCODE_F -> { showSearchPanel(true); return true }
            KeyEvent.KEYCODE_Z -> { replay(undo = !event.isShiftPressed); return true }
            KeyEvent.KEYCODE_Y -> { replay(undo = false); return true }
        }
        return super.onKeyShortcut(keyCode, event)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (isBusy) return
        if (binding.searchPanel.isVisible) {
            showSearchPanel(false)
        } else if (hasUnsavedEdits) {
            UnsavedChangesDialogFragment().apply { key() }.show(supportFragmentManager, null)
        } else {
            super.onBackPressed()
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressed()
        return true
    }

    companion object {
        const val EXTRA_GROUP_ID = "group_id"
        const val EXTRA_FOCUS_DNS = "focus_dns"

        fun intent(context: Context, groupId: Long, focusDns: Boolean = false): Intent =
            Intent(context, SubscriptionConfigActivity::class.java)
                .putExtra(EXTRA_GROUP_ID, groupId)
                .putExtra(EXTRA_FOCUS_DNS, focusDns)
    }
}
