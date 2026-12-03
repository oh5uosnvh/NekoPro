package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.widget.showWithDialogBackdrop
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.content.DialogInterface
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.format.Formatter
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup.MarginLayoutParams
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ImageButton
import android.widget.PopupWindow
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.TooltipCompat
import androidx.appcompat.widget.Toolbar
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.ViewCompat
import androidx.core.view.MenuItemCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.lifecycleScope
import com.github.shadowsocks.plugin.Empty
import com.github.shadowsocks.plugin.fragment.AlertDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.button.MaterialButton
import io.nekohasekai.sagernet.ktx.readableMessage
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.databinding.LayoutSubscriptionConfigBinding
import io.nekohasekai.sagernet.group.RawUpdater
import io.nekohasekai.sagernet.group.StoredSubscriptionConfig
import io.nekohasekai.sagernet.group.SubscriptionConfigStore
import io.nekohasekai.sagernet.group.SubscriptionConfigFileStore
import io.nekohasekai.sagernet.ktx.getColour
import io.nekohasekai.sagernet.widget.ListListener
import io.nekohasekai.sagernet.widget.FlMenu
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.event.SelectionChangeEvent
import io.github.rosemoe.sora.text.Content
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.component.EditorTextActionWindow
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme
import io.github.rosemoe.sora.widget.schemes.SchemeDarcula
import io.github.rosemoe.sora.widget.style.SelectionHandleStyle
import io.github.rosemoe.sora.R as SoraR
import moe.matsuri.nb4a.ui.ExtendedKeyboard
import moe.matsuri.nb4a.utils.Util
import java.util.regex.PatternSyntaxException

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
    private var jsonProfileId: Long? = null
    private var groupId: Long = 0L
    private var focusDnsOnLoad: Boolean = false
    private var snapshotAtMs = 0L
    private var hasUnsavedEdits = false
    private var documentVersion = 0L
    private var searchJob: Job? = null
    private var searchRequest = 0L
    private var cachedSearchText: Pair<Long, String>? = null
    private var searchResults: SearchResults? = null
    private var presentedMatch: Int? = null
    private var pendingReplacement = false
    private var isBusy: Boolean = false
    private var canFetch = false
    private var ready = false
    private var basicGroup = false
    private var wordWrap = false
    private var editorOverflow: PopupWindow? = null
    private val previousDocuments = ArrayDeque<Content>()
    private val nextDocuments = ArrayDeque<Content>()
    private var originalDocument: Content? = null
    private val findInput get() = binding.configFindInput
    private val replacementInput get() = binding.configReplacementInput

    private enum class SearchAction { COUNT, NEXT, PREVIOUS, REPLACE, REPLACE_ALL }

    private data class SearchResults(
        val engine: ConfigEditorSearch,
        val text: String,
        val matches: ConfigEditorSearch.Matches,
    )

    private sealed interface SearchEdit {
        data class Single(val match: ConfigEditorSearch.Match, val replacement: String) : SearchEdit
        data class Snapshot(val document: Content) : SearchEdit
    }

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
        jsonProfileId = intent.takeIf { it.hasExtra(EXTRA_JSON_PROFILE_ID) }
            ?.getLongExtra(EXTRA_JSON_PROFILE_ID, -1L)
        if (jsonProfileId?.let { it < 0L || it != DataStore.editingId } ?: (groupId <= 0L)) {
            finish()
            return
        }

        binding = LayoutSubscriptionConfigBinding.inflate(layoutInflater)
        setContentView(binding.root)
        wordWrap = savedInstanceState?.getBoolean("word_wrap") ?: false

        setSupportActionBar(findViewById(R.id.toolbar))
        supportActionBar?.apply {
            setTitle(if (jsonProfileId != null) R.string.custom_config else R.string.subscription_config_card_btn)
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.ic_navigation_close)
        }

        setupEditorAndKeyboard()
        setupSearchPanel()
        val profileId = jsonProfileId
        binding.subscriptionConfigHeader.isVisible = profileId == null
        if (profileId == null) setupQuickActions()
        updateActions()
        if (profileId == null) loadInitialSubscriptionConfig() else loadJsonProfileDraft()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("word_wrap", wordWrap)
        super.onSaveInstanceState(outState)
    }

    private fun setupEditorAndKeyboard() {
        binding.editor.apply {
            isVerticalScrollBarEnabled = false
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
            scheme.setColor(EditorColorScheme.SELECTION_INSERT, getColour(R.color.surge_text_primary))
            scheme.setColor(EditorColorScheme.SELECTION_HANDLE, getColour(R.color.config_editor_handle))
            setColorScheme(scheme)
            setCursorWidth(1.5f * dpUnit)
            setCursorAnimationEnabled(false)
            setCursorBlinkPeriod(0)
            setSelectionHandleStyle(ConfigEditorHandle(dpUnit))
            styleTextActions(this)
            subscribeAlways(ContentChangeEvent::class.java) { change ->
                documentVersion++
                cachedSearchText = null
                invalidateSearch()
                if (change.action != ContentChangeEvent.ACTION_SET_NEW_TEXT && !change.isCausedByUndoManager) {
                    nextDocuments.clear()
                }
                if (change.action != ContentChangeEvent.ACTION_SET_NEW_TEXT) hasUnsavedEdits = true
                invalidateOptionsMenu()
            }
            subscribeAlways(SelectionChangeEvent::class.java) { event ->
                if (event.cause != SelectionChangeEvent.CAUSE_SEARCH) {
                    presentedMatch = null
                    searchResults?.matches?.let(::updateMatchStatus)
                }
            }
        }

        binding.actionTab.setOnClickListener { insert("  ") }

        val extendedKeyboard = findViewById<ExtendedKeyboard>(R.id.extended_keyboard)
        extendedKeyboard.setKeyListener { symbol -> insert(symbol) }
        extendedKeyboard.setHasFixedSize(true)
        extendedKeyboard.submitList(if (jsonProfileId != null) {
            listOf("{", "}", "[", "]", ",", ":", "_", "\"")
        } else {
            listOf(":", "-", "#", "/", ".", "_", "\"", "[", "]", "{", "}")
        })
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

    private fun styleTextActions(editor: CodeEditor) {
        // Keep Sora's popup positioning, gestures, and clipboard actions.
        val panel = editor.getComponent(EditorTextActionWindow::class.java).view
        panel.background = GradientDrawable().apply {
            cornerRadius = 24f * editor.dpUnit
            setColor(getColour(R.color.pre26_card_surface))
        }
        panel.clipToOutline = true
        val tint = ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(
                androidx.core.graphics.ColorUtils.setAlphaComponent(getColour(R.color.surge_text_secondary), 128),
                getColour(R.color.surge_text_primary),
            ),
        )
        fun action(id: Int, label: Int) {
            panel.findViewById<ImageButton>(id).apply {
                imageTintList = tint
                if (label != 0) contentDescription = getString(label)
            }
        }
        action(SoraR.id.panel_btn_select_all, android.R.string.selectAll)
        action(SoraR.id.panel_btn_copy, android.R.string.copy)
        action(SoraR.id.panel_btn_paste, android.R.string.paste)
        action(SoraR.id.panel_btn_cut, android.R.string.cut)
        action(SoraR.id.panel_btn_long_select, 0)
    }

    private fun setupQuickActions() {
        binding.btnExtractDns.setOnClickListener {
            openDnsManager()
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

    private fun selectOffsets(start: Int, end: Int = start, search: Boolean = false) {
        val editor = binding.editor
        val indexer = editor.text.indexer
        val left = indexer.getCharPosition(start)
        val leftColumn = left.column.coerceAtMost(editor.text.getColumnCount(left.line))
        val cause = if (search) SelectionChangeEvent.CAUSE_SEARCH else SelectionChangeEvent.CAUSE_KEYBOARD_OR_CODE
        if (start == end) editor.setSelection(left.line, leftColumn, false, cause)
        else {
            val right = indexer.getCharPosition(end)
            val rightColumn = right.column.coerceAtMost(editor.text.getColumnCount(right.line))
            editor.setSelectionRegion(left.line, leftColumn, right.line, rightColumn, false, cause)
        }
        editor.ensurePositionVisible(left.line, leftColumn, true)
    }

    private fun setupSearchPanel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            findInput.importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO
            replacementInput.importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO
        }
        fun bindOption(control: MaterialButton, label: Int) = control.apply {
            isCheckable = true
            // MaterialButton toggles in performClick; the listener makes the view clickable.
            setOnClickListener { }
            setTextColor(ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(getColour(R.color.surge_text_primary), getColour(R.color.surge_text_secondary)),
            ))
            TooltipCompat.setTooltipText(this, getString(label))
            addOnCheckedChangeListener { button, checked ->
                button.paint.isFakeBoldText = checked
                invalidateSearch()
            }
        }
        bindOption(binding.searchMatchCase, R.string.config_editor_match_case)
        bindOption(binding.searchWholeWord, R.string.config_editor_whole_word)
        bindOption(binding.searchRegex, R.string.config_editor_regex)
        binding.searchPrevious.setOnClickListener { runSearch(SearchAction.PREVIOUS) }
        binding.searchNext.setOnClickListener { runSearch(SearchAction.NEXT) }
        binding.searchClose.setOnClickListener { showSearchPanel(false) }
        binding.searchReplace.setOnClickListener { runSearch(SearchAction.REPLACE) }
        binding.searchReplaceAll.setOnClickListener { runSearch(SearchAction.REPLACE_ALL) }
        findInput.addTextChangedListener { invalidateSearch() }
        replacementInput.addTextChangedListener {
            replacementInput.error = null
            if (pendingReplacement) {
                cancelSearch()
                if (searchResults == null) runSearch(SearchAction.COUNT)
            }
        }
        findInput.setOnEditorActionListener { _, action, _ ->
            if (action != EditorInfo.IME_ACTION_SEARCH) return@setOnEditorActionListener false
            runSearch(SearchAction.NEXT)
            true
        }
    }

    private fun showSearchPanel(show: Boolean) {
        if (show && (!ready || isBusy)) return
        binding.searchPanel.isVisible = show
        invalidateSearch()
        if (!show) cachedSearchText = null
        val keyboard = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        if (show) {
            findInput.requestFocus()
            keyboard.showSoftInput(findInput, InputMethodManager.SHOW_IMPLICIT)
        } else {
            keyboard.hideSoftInputFromWindow(binding.searchPanel.windowToken, 0)
            binding.editor.requestFocus()
        }
    }

    private fun cancelSearch() {
        searchRequest++
        searchJob?.cancel()
        searchJob = null
        pendingReplacement = false
    }

    private fun invalidateSearch() {
        cancelSearch()
        searchResults = null
        presentedMatch = null
        findInput.error = null
        replacementInput.error = null
        runSearch(SearchAction.COUNT)
    }

    private fun updateMatchStatus(matches: ConfigEditorSearch.Matches) {
        val cursor = binding.editor.cursor
        val current = presentedMatch ?: matches.selected(cursor.left, cursor.right)
        val label = if (current == null) getString(R.string.config_editor_match_total, matches.size)
        else getString(R.string.config_editor_match_position, current + 1, matches.size)
        if (binding.searchMatchCount.text != label) binding.searchMatchCount.text = label
    }

    private fun showMatch(matches: ConfigEditorSearch.Matches, index: Int) {
        val match = matches[index]
        binding.editor.requestFocus()
        selectOffsets(match.start, match.end, search = true)
        presentedMatch = index
        updateMatchStatus(matches)
    }

    private fun runSearch(action: SearchAction, from: Int? = null) {
        if (!ready || isBusy || !binding.searchPanel.isVisible) return
        val query = ConfigEditorSearch.Query(findInput.text.toString(), binding.searchMatchCase.isChecked,
            binding.searchWholeWord.isChecked, binding.searchRegex.isChecked)
        if (query.text.isEmpty()) {
            binding.searchMatchCount.text = getString(R.string.config_editor_match_total, 0)
            return
        }
        val editor = binding.editor
        val document = editor.text
        val start = editor.cursor.left
        val end = editor.cursor.right
        val version = documentVersion
        val selected = presentedMatch
        val cachedText = cachedSearchText?.takeIf { it.first == version }?.second
        val cachedResults = searchResults
        val isReplacement = action == SearchAction.REPLACE || action == SearchAction.REPLACE_ALL
        val replacement = if (isReplacement) replacementInput.text.toString() else ""
        cancelSearch()
        val request = searchRequest
        pendingReplacement = isReplacement
        if (cachedResults == null) binding.searchMatchCount.setText(R.string.config_editor_search_pending)
        if (isReplacement) replacementInput.error = null

        fun isCurrent() = request == searchRequest && version == documentVersion &&
            !isBusy && !isFinishing && !isDestroyed && binding.searchPanel.isVisible

        searchJob = lifecycleScope.launch {
            try {
                if (action == SearchAction.COUNT) delay(90)
                val results = cachedResults ?: withContext(Dispatchers.Default) {
                    val engine = ConfigEditorSearch(query)
                    val text = cachedText ?: document.toString()
                    SearchResults(engine, text, engine.findAll(text) { ensureActive() })
                }
                if (!isCurrent()) return@launch
                searchResults = results
                cachedSearchText = version to results.text
                findInput.error = null
                val matches = results.matches
                if (action == SearchAction.COUNT || matches.size == 0) {
                    updateMatchStatus(matches)
                    return@launch
                }
                val backwards = action == SearchAction.PREVIOUS
                val activeMatch = selected ?: matches.selected(start, end)
                val sameSelection = { editor.cursor.left == start && editor.cursor.right == end }
                val index = if (action == SearchAction.REPLACE && activeMatch != null) activeMatch
                else matches.navigate(from ?: if (backwards) start else end, backwards, activeMatch.takeIf { from == null }) ?: return@launch
                if (!isReplacement) {
                    if (from != null || sameSelection()) showMatch(matches, index)
                    else updateMatchStatus(matches)
                    return@launch
                }
                val match = matches[index]
                val edit = withContext(Dispatchers.Default) {
                    prepareReplacement(results, match, replacement, action == SearchAction.REPLACE_ALL) { ensureActive() }
                }
                if (!isCurrent() || (action == SearchAction.REPLACE && !sameSelection())) return@launch
                when (edit) {
                    is SearchEdit.Single -> document.replace(edit.match.start, edit.match.end, edit.replacement)
                    is SearchEdit.Snapshot -> {
                        val caret = editor.cursor.left
                        replaceDocument(edit.document)
                        if (action == SearchAction.REPLACE_ALL) selectOffsets(caret.coerceAtMost(edit.document.length))
                    }
                    null -> Unit // Identical replacement. Keep the undo history untouched.
                }
                if (action == SearchAction.REPLACE) {
                    val originalWidth = match.end - match.start
                    val replacementWidth = when (edit) {
                        is SearchEdit.Single -> edit.replacement.length
                        is SearchEdit.Snapshot -> originalWidth + edit.document.length - results.text.length
                        null -> originalWidth
                    }
                    val nextOffset = match.start + replacementWidth + if (originalWidth == 0) 1 else 0
                    runSearch(SearchAction.NEXT, from = nextOffset)
                }
            } catch (_: PatternSyntaxException) {
                if (isCurrent()) {
                    binding.searchMatchCount.setText(R.string.config_editor_search_unavailable)
                    findInput.error = getString(R.string.config_editor_invalid_regex)
                }
            } catch (_: StackOverflowError) {
                if (isCurrent()) {
                    binding.searchMatchCount.setText(R.string.config_editor_search_unavailable)
                    findInput.error = getString(R.string.config_editor_complex_regex)
                }
            } catch (_: ConfigEditorSearch.InvalidReplacement) {
                if (isCurrent()) replacementInput.error = getString(R.string.config_editor_invalid_replacement)
            } catch (_: ConfigEditorSearch.OutputTooLarge) {
                if (isCurrent()) replacementInput.error = getString(R.string.subscription_config_too_large)
            } finally {
                if (request == searchRequest) pendingReplacement = false
            }
        }
    }

    private fun prepareReplacement(
        results: SearchResults, match: ConfigEditorSearch.Match, replacement: String, all: Boolean,
        checkActive: () -> Unit,
    ): SearchEdit? {
        val text = results.text
        val limit = SubscriptionConfigFileStore.MAX_CONFIG_BYTES
        if (all) {
            val output = results.engine.replaceAll(text, replacement, limit, results.matches, checkActive) ?: return null
            if (output == text) return null
            if (output.encodeToByteArray().size > limit) throw ConfigEditorSearch.OutputTooLarge()
            checkActive()
            return SearchEdit.Snapshot(Content(output, true))
        }
        val value = results.engine.replacementAt(text, match, replacement, limit, checkActive)
        if (match.end - match.start == value.length && text.regionMatches(match.start, value, 0, value.length)) return null
        val bytes = text.encodeToByteArray(0, match.start).size + value.encodeToByteArray().size +
            text.encodeToByteArray(match.end, text.length).size
        if (bytes > limit) throw ConfigEditorSearch.OutputTooLarge()
        checkActive()
        // Sora's per-range editing consumes a complete CRLF if either endpoint falls inside it.
        fun splitsCrLf(offset: Int) = offset in 1 until text.length && text[offset - 1] == '\r' && text[offset] == '\n'
        return if (splitsCrLf(match.start) || splitsCrLf(match.end)) {
            SearchEdit.Snapshot(Content(text.replaceRange(match.start, match.end, value), true))
        } else SearchEdit.Single(match, value)
    }

    private fun updateActions() {
        binding.editor.setEditable(ready && !isBusy)
        binding.configLoadingProgress.isVisible = isBusy
        val editable = ready && !isBusy
        binding.actionTab.isEnabled = editable
        binding.btnExtractDns.isEnabled = editable
        if (!editable) {
            cancelSearch()
            binding.searchMatchCount.setText(R.string.config_editor_search_unavailable)
        } else if (binding.searchPanel.isVisible) invalidateSearch()
        invalidateOptionsMenu()
    }

    private suspend fun setOriginalText(content: String) {
        val document = withContext(Dispatchers.Default) { Content(content, true) }
        previousDocuments.clear()
        nextDocuments.clear()
        originalDocument = document
        installDocument(document)
        cachedSearchText = documentVersion to content
        hasUnsavedEdits = false
    }

    private fun loadJsonProfileDraft() {
        lifecycleScope.launch {
            setOriginalText(DataStore.serverConfig)
            ready = true
            updateActions()
        }
    }

    private fun returnJsonProfileDraft(profileId: Long) {
        val document = binding.editor.text
        isBusy = true
        updateActions()
        lifecycleScope.launch {
            try {
                val editedText = withContext(Dispatchers.Default) {
                    document.toString().also(::validateJsonProfileConfig)
                }
                if (isFinishing || isDestroyed) return@launch
                if (profileId != DataStore.editingId) {
                    finish()
                    return@launch
                }
                // Only the server form's existing Apply action persists the profile.
                DataStore.serverConfig = editedText
                hasUnsavedEdits = false
                finish()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isFinishing && !isDestroyed) {
                    MaterialAlertDialogBuilder(this@SubscriptionConfigActivity)
                        .setTitle(R.string.error_title)
                        .setMessage(e.readableMessage)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            } finally {
                isBusy = false
                if (!isFinishing && !isDestroyed) updateActions()
            }
        }
    }

    private fun updateMetaBanner(stored: StoredSubscriptionConfig?) {
        binding.subscriptionConfigDate.isVisible = stored != null
        binding.subscriptionConfigMeta.text = if (stored != null) {
            val formattedSize = Formatter.formatFileSize(this, stored.sizeBytes.toLong())
            binding.subscriptionConfigDate.text = Util.timeStamp2Text(stored.updatedAtMs)
            val uaLabel = stored.userAgent.ifBlank { "auto" }
            getString(R.string.subscription_config_cache_line, formattedSize, uaLabel)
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
            canFetch = !group.subscription?.link.isNullOrBlank()
            snapshotAtMs = cached?.updatedAtMs ?: 0L
            updateMetaBanner(cached?.takeIf { it.updatedAtMs >= 0L })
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

    private fun openDnsManager() {
        if (!ready || isBusy) return
        val document = binding.editor.text
        val version = documentVersion
        lifecycleScope.launch {
            val source = if (hasUnsavedEdits) withContext(Dispatchers.Default) { document.toString() } else null
            if (version == documentVersion && !isFinishing && !isDestroyed) {
                PrivateDnsDialogHelper.showManagerForGroup(this@SubscriptionConfigActivity, groupId,
                    autoInspectDns = source != null, draftSource = source)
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
                    binding.subscriptionConfigDate.isVisible = false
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
            .showWithDialogBackdrop()
    }

    fun saveAndApplyEditedConfig() {
        if (isBusy || !ready || !hasUnsavedEdits) return
        jsonProfileId?.let {
            returnJsonProfileDraft(it)
            return
        }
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
        val foreground = getColour(R.color.surge_text_primary)
        fun tintHistoryIcon(item: MenuItem) {
            val color = if (item.isEnabled) foreground else androidx.core.graphics.ColorUtils.setAlphaComponent(foreground, 130)
            MenuItemCompat.setIconTintList(item, ColorStateList.valueOf(color))
        }
        menu.findItem(R.id.action_editor_undo)?.apply {
            isEnabled = ready && !isBusy && (binding.editor.canUndo() || previousDocuments.isNotEmpty())
            tintHistoryIcon(this)
        }
        menu.findItem(R.id.action_editor_redo)?.apply {
            isEnabled = ready && !isBusy && (binding.editor.canRedo() || nextDocuments.isNotEmpty())
            tintHistoryIcon(this)
        }
        menu.findItem(R.id.action_apply)?.apply {
            isEnabled = ready && !isBusy && hasUnsavedEdits
            if (jsonProfileId != null) setTitle(R.string.apply)
            else if (basicGroup) setTitle(R.string.save)
        }
        return super.onPrepareOptionsMenu(menu)
    }

    internal fun buildEditorOverflow(anchor: View): Menu = PopupMenu(this, anchor).apply {
        inflate(R.menu.subscription_config_overflow)
        menu.findItem(R.id.action_config_search).isEnabled = ready && !isBusy
        menu.findItem(R.id.action_config_wrap).apply {
            isEnabled = ready && !isBusy
            isChecked = wordWrap
        }
    }.menu

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_editor_overflow -> {
                val toolbar = findViewById<Toolbar>(R.id.toolbar)
                val anchor = toolbar.findViewById<View>(R.id.action_editor_overflow) ?: return false
                if (editorOverflow?.isShowing != true) {
                    editorOverflow = FlMenu.showCompact(anchor, buildEditorOverflow(anchor), ::onOptionsItemSelected)
                }
                return true
            }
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
        if (!::binding.isInitialized) return super.onBackPressed()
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
        editorOverflow?.dismiss()
        cancelSearch()
        if (::binding.isInitialized) binding.editor.release()
        previousDocuments.clear()
        nextDocuments.clear()
        originalDocument = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_GROUP_ID = "group_id"
        const val EXTRA_FOCUS_DNS = "focus_dns"
        private const val EXTRA_JSON_PROFILE_ID = "json_profile_id"

        fun intent(context: Context, groupId: Long, focusDns: Boolean = false): Intent =
            Intent(context, SubscriptionConfigActivity::class.java)
                .putExtra(EXTRA_GROUP_ID, groupId)
                .putExtra(EXTRA_FOCUS_DNS, focusDns)

        internal fun jsonProfileIntent(context: Context, profileId: Long): Intent =
            Intent(context, SubscriptionConfigActivity::class.java)
                .putExtra(EXTRA_JSON_PROFILE_ID, profileId)
    }
}

private class ConfigEditorHandle(private val dpUnit: Float) : SelectionHandleStyle {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val drop = Path().apply {
        moveTo(0f, 0f)
        cubicTo(4f, 5f, 9f, 8f, 9f, 13f)
        cubicTo(9f, 18f, 5f, 22f, 0f, 22f)
        cubicTo(-5f, 22f, -9f, 18f, -9f, 13f)
        cubicTo(-9f, 8f, -4f, 5f, 0f, 0f)
        close()
    }
    private var alpha = 255
    private var scale = 1f

    override fun draw(
        canvas: Canvas, handleType: Int, x: Float, y: Float, rowHeight: Int, color: Int,
        descriptor: SelectionHandleStyle.HandleDescriptor,
    ) {
        val size = dpUnit * scale
        val save = canvas.save()
        canvas.translate(x, y)
        canvas.scale(size, size)
        paint.color = color
        paint.alpha = alpha
        canvas.drawPath(drop, paint)
        canvas.restoreToCount(save)
        descriptor.set(x - 9f * size, y, x + 9f * size, y + 22f * size, SelectionHandleStyle.ALIGN_CENTER)
    }

    override fun setAlpha(alpha: Int) { this.alpha = alpha }
    override fun setScale(factor: Float) { scale = factor }
}
