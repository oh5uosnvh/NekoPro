package io.nekohasekai.sagernet.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.os.Build
import android.text.InputType
import android.text.format.Formatter
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup.MarginLayoutParams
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.text.Content
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme
import io.github.rosemoe.sora.widget.schemes.SchemeDarcula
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
    private var snapshotAtMs = 0L
    private var hasUnsavedEdits = false
    private var documentVersion = 0L
    private var searchJob: Job? = null
    private var cachedSearchText: Pair<Long, String>? = null
    private var isBusy: Boolean = false
    private var canFetch = false
    private var ready = false
    private var basicGroup = false
    private var wordWrap = false
    private val previousDocuments = ArrayDeque<Content>()
    private val nextDocuments = ArrayDeque<Content>()
    private var originalDocument: Content? = null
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
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setTextSize(14f)
            setTypefaceText(android.graphics.Typeface.MONOSPACE)
            setWordwrap(wordWrap)
            setUndoEnabled(true)
            val isNight = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
            val scheme = if (isNight) SchemeDarcula() else EditorColorScheme()
            scheme.setColor(EditorColorScheme.WHOLE_BACKGROUND, getColour(R.color.pre26_card_canvas))
            scheme.setColor(EditorColorScheme.TEXT_NORMAL, getColour(R.color.surge_text_primary))
            setColorScheme(scheme)
            subscribeAlways(ContentChangeEvent::class.java) { change ->
                documentVersion++
                cachedSearchText = null
                if (change.action != ContentChangeEvent.ACTION_SET_NEW_TEXT && !change.isCausedByUndoManager) {
                    nextDocuments.clear()
                }
                if (change.action != ContentChangeEvent.ACTION_SET_NEW_TEXT) hasUnsavedEdits = true
                invalidateOptionsMenu()
            }
        }

        binding.actionTab.setOnClickListener { insert("  ") }

        val extendedKeyboard = findViewById<ExtendedKeyboard>(R.id.extended_keyboard)
        extendedKeyboard.setKeyListener { symbol -> insert(symbol) }
        extendedKeyboard.setHasFixedSize(true)
        extendedKeyboard.submitList(listOf(":", "-", "#", "/", ".", "_", "\"", "[", "]", "{", "}"))
        extendedKeyboard.setBackgroundColor(getColour(R.color.surge_canvas))

        ViewCompat.setOnApplyWindowInsetsListener(binding.editorFooter) { v, windowInsets ->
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
        binding.editor.commitText(value)
    }

    private fun replay(undo: Boolean) {
        if (isBusy || !ready) return
        val editor = binding.editor
        if (undo && editor.canUndo()) editor.undo()
        else if (!undo && editor.canRedo()) editor.redo()
        else {
            val source = if (undo) previousDocuments else nextDocuments
            val destination = if (undo) nextDocuments else previousDocuments
            val document = source.removeLastOrNull() ?: return
            destination.addLast(editor.text)
            installDocument(document)
            hasUnsavedEdits = document !== originalDocument || editor.canUndo()
        }
        invalidateOptionsMenu()
    }

    private fun installDocument(document: Content) {
        document.setMaxUndoStackSize(80)
        binding.editor.setText(document, true, null)
    }

    private fun replaceDocument(document: Content) {
        if (previousDocuments.size == 2) previousDocuments.removeFirst()
        previousDocuments.addLast(binding.editor.text)
        nextDocuments.clear()
        installDocument(document)
        hasUnsavedEdits = true
        invalidateOptionsMenu()
    }

    private fun selectOffsets(start: Int, end: Int = start) {
        val editor = binding.editor
        val indexer = editor.text.indexer
        val left = indexer.getCharPosition(start)
        if (start == end) editor.setSelection(left.line, left.column, false)
        else {
            val right = indexer.getCharPosition(end)
            editor.setSelectionRegion(left.line, left.column, right.line, right.column, false)
        }
        editor.ensurePositionVisible(left.line, left.column, true)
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
        findInput.id = R.id.config_find_input
        replacementInput = field(R.string.subscription_config_replacement)
        replacementInput.id = R.id.config_replacement_input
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
        findInput.addTextChangedListener { searchJob?.cancel(); findInput.error = null }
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
        val document = editor.text
        val query = findInput.text.toString()
        if (query.isEmpty()) return
        val start = from ?: if (backwards) editor.cursor.left - 1 else editor.cursor.right
        val version = documentVersion
        val cached = cachedSearchText?.takeIf { it.first == version }?.second
        searchJob?.cancel()
        searchJob = lifecycleScope.launch {
            val (text, match) = withContext(Dispatchers.Default) {
                val snapshot = cached ?: document.toString()
                snapshot to ConfigEditorSearch.match(snapshot, query, start, backwards)
            }
            if (documentVersion != version || isBusy || !binding.searchPanel.isVisible) return@launch
            cachedSearchText = version to text
            if (match < 0) findInput.error = getString(R.string.subscription_config_no_matches)
            else {
                findInput.error = null
                selectOffsets(match, match + query.length)
            }
        }
    }

    private fun replace(all: Boolean) {
        if (!ready || isBusy) return
        val editor = binding.editor
        val document = editor.text
        val query = findInput.text.toString()
        if (query.isEmpty()) return
        val replacement = replacementInput.text.toString()
        val limit = SubscriptionConfigFileStore.MAX_CONFIG_BYTES
        val start = editor.cursor.left
        val end = editor.cursor.right
        val version = documentVersion
        val cached = cachedSearchText?.takeIf { it.first == version }?.second
        searchJob?.cancel()
        searchJob = lifecycleScope.launch {
            try {
                if (all) {
                    val result = withContext(Dispatchers.Default) {
                        val source = cached ?: document.toString()
                        val output = ConfigEditorSearch.replaceAll(source, query, replacement, limit)
                        require(output == null || output.encodeToByteArray().size <= limit)
                        when {
                            output == null -> false to null
                            output == source -> true to null
                            else -> true to Content(output, true)
                        }
                    }
                    if (documentVersion != version || isBusy || !binding.searchPanel.isVisible) return@launch
                    if (!result.first) findInput.error = getString(R.string.subscription_config_no_matches)
                    result.second?.let { updated ->
                        replaceDocument(updated)
                        selectOffsets(start.coerceAtMost(updated.length))
                    }
                } else {
                    val match = withContext(Dispatchers.Default) {
                        val source = cached ?: document.toString()
                        if (end - start == query.length && ConfigEditorSearch.matchesAt(source, query, start)) start
                        else ConfigEditorSearch.match(source, query, end, backwards = false)
                    }
                    if (documentVersion != version || isBusy || !binding.searchPanel.isVisible) return@launch
                    if (match < 0) findInput.error = getString(R.string.subscription_config_no_matches)
                    else {
                        require(document.length.toLong() - query.length + replacement.length <= limit)
                        document.replace(match, match + query.length, replacement)
                        find(from = match + replacement.length)
                    }
                }
            } catch (_: IllegalArgumentException) {
                replacementInput.error = getString(R.string.subscription_config_too_large)
            }
        }
    }

    private fun updateActions() {
        binding.editor.setEditable(ready && !isBusy)
        binding.configLoadingProgress.isVisible = isBusy
        val editable = ready && !isBusy
        binding.actionTab.isEnabled = editable
        binding.btnJumpDns.isEnabled = editable
        binding.btnExtractDns.isEnabled = editable
        binding.btnPreviewDnsSnippet.isEnabled = editable
        invalidateOptionsMenu()
    }

    private suspend fun setOriginalText(content: String) {
        val document = withContext(Dispatchers.Default) { Content(content, true) }
        previousDocuments.clear()
        nextDocuments.clear()
        originalDocument = document
        installDocument(document)
        hasUnsavedEdits = false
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
            val (group, cached) = withContext(Dispatchers.IO) { RawUpdater.loadEditableGroupConfig(groupId) }
            if (group == null || group.type !in setOf(GroupType.BASIC, GroupType.SUBSCRIPTION)) {
                finish()
                return@launch
            }
            basicGroup = group.type == GroupType.BASIC
            if (basicGroup) supportActionBar?.setTitle(R.string.group_config_title)
            canFetch = !group.subscription?.link.isNullOrBlank()
            snapshotAtMs = cached?.updatedAtMs ?: 0L
            updateMetaBanner(group, cached?.takeIf { it.updatedAtMs >= 0L })
            if (snapshotAtMs < 0L) binding.subscriptionConfigMeta.setText(R.string.group_config_recovered)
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
        val document = binding.editor.text
        val version = documentVersion
        lifecycleScope.launch {
            val offset = withContext(Dispatchers.Default) { SubscriptionConfigStore.findDnsSectionOffset(document.toString()) }
            if (documentVersion != version) return@launch
            if (offset >= 0) selectOffsets(offset.coerceAtMost(document.length))
            else if (showToastWhenMissing) Toast.makeText(this@SubscriptionConfigActivity,
                R.string.subscription_config_dns_not_found, Toast.LENGTH_SHORT).show()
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
                val document = withContext(Dispatchers.IO) {
                    val subscription = checkNotNull(SagerDatabase.groupDao.getById(groupId)?.subscription)
                    val body = RawUpdater.fetchSubscriptionConfigText(
                        link = subscription.link.orEmpty(),
                        userAgents = preferredUserAgents ?: RawUpdater.DNS_CANDIDATE_USER_AGENTS,
                        forceProxy = forceProxy,
                        customUserAgent = subscription.customUserAgent.takeIf { preferredUserAgents == null },
                    ).first
                    Content(body, true)
                }
                if (!isFinishing && !isDestroyed) {
                    ready = true
                    binding.subscriptionConfigMeta.setText(R.string.subscription_config_remote_draft)
                    replaceDocument(document)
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
        val document = binding.editor.text
        isBusy = true
        updateActions()
        lifecycleScope.launch {
            try {
                val editedText = withContext(Dispatchers.Default) { document.toString() }
                if (editedText.isBlank()) {
                    Toast.makeText(this@SubscriptionConfigActivity, R.string.no_proxies_found_in_subscription, Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val committedCount = withContext(Dispatchers.IO) {
                    val group = SagerDatabase.groupDao.getById(groupId)
                        ?: error("Subscription group no longer exists")
                    RawUpdater.applyEditedSubscriptionConfig(group, editedText, expectedSnapshotAtMs = snapshotAtMs)
                }
                hasUnsavedEdits = false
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
        menu.findItem(R.id.action_editor_undo)?.apply {
            isEnabled = ready && !isBusy && (binding.editor.canUndo() || previousDocuments.isNotEmpty())
            icon?.mutate()?.alpha = if (isEnabled) 255 else 96
        }
        menu.findItem(R.id.action_editor_redo)?.apply {
            isEnabled = ready && !isBusy && (binding.editor.canRedo() || nextDocuments.isNotEmpty())
            icon?.mutate()?.alpha = if (isEnabled) 255 else 96
        }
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
                binding.editor.setWordwrap(wordWrap)
                return true
            }
            R.id.action_fetch_remote_config -> {
                showUserAgentPickerForFetch()
                return true
            }
            R.id.action_editor_undo -> {
                replay(undo = true)
                return true
            }
            R.id.action_editor_redo -> {
                replay(undo = false)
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

    override fun onDestroy() {
        searchJob?.cancel()
        if (::binding.isInitialized) binding.editor.release()
        previousDocuments.clear()
        nextDocuments.clear()
        originalDocument = null
        super.onDestroy()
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
