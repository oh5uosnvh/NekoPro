package io.nekohasekai.sagernet.ui

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.SearchView
import androidx.appcompat.widget.Toolbar
import androidx.core.content.ContextCompat
import androidx.core.view.*
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.*
import io.nekohasekai.sagernet.databinding.LayoutGroupItemBinding
import io.nekohasekai.sagernet.fmt.toUniversalLink
import io.nekohasekai.sagernet.group.GroupUpdater
import io.nekohasekai.sagernet.ipinfo.NodeShareExport
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.widget.DurableUndoSnackbar
import io.nekohasekai.sagernet.widget.FlMenu
import io.nekohasekai.sagernet.widget.QRCodeDialog
import io.nekohasekai.sagernet.widget.applyManagementListInsets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class GroupFragment : ToolbarFragment(R.layout.layout_group),
    Toolbar.OnMenuItemClickListener {

    lateinit var activity: MainActivity
    lateinit var groupListView: RecyclerView
    lateinit var layoutManager: LinearLayoutManager
    lateinit var groupAdapter: GroupAdapter
    private lateinit var undoManager: DurableUndoSnackbar

    private var preparedGroupId = 0L
    private var preparedGroups: GroupSnapshot? = null
    private var jump: GroupJumpController? = null
    private var highlightCard: com.google.android.material.card.MaterialCardView? = null
    private var highlightColor: android.content.res.ColorStateList? = null
    private val clearHighlightTask = Runnable { clearJumpHighlight() }
    private var searchState: GroupNameOrder.Search = GroupNameOrder.Search.Closed
    private var searchRow: View? = null
    private var searchInput: SearchView? = null
    private var classifyButton: View? = null
    private var searchEmpty: TextView? = null
    private var normalListAnchor: ListAnchor? = null
    private var touchHelper: ItemTouchHelper? = null

    private data class GroupSnapshot(val all: List<ProxyGroup>, val visibleIds: Set<Long>)
    private data class ListAnchor(val id: Long, val position: Int, val offset: Int)

    internal suspend fun prepareGroupJump(id: Long): Boolean {
        val groups = withContext(Dispatchers.IO) { loadGroups(id) }
        if (id !in groups.visibleIds) return false
        preparedGroupId = id
        preparedGroups = groups
        return true
    }

    private fun loadGroups(targetId: Long = 0L): GroupSnapshot {
        val groups = SagerDatabase.groupDao.allGroups().sortedWith(compareBy({ it.userOrder }, { it.id }))
        val visibleIds = groups.mapNotNullTo(mutableSetOf()) { group ->
            group.id.takeIf {
                groups.size <= 1 || !group.ungrouped || it == targetId || SagerDatabase.proxyDao.countByGroup(it) != 0L
            }
        }
        return GroupSnapshot(groups, visibleIds)
    }

    private fun clearJumpHighlight() {
        if (::groupListView.isInitialized) groupListView.removeCallbacks(clearHighlightTask)
        highlightColor?.let { highlightCard?.setCardBackgroundColor(it) }
        highlightCard = null
        highlightColor = null
    }

    private fun highlightGroup(id: Long) {
        val holder = groupListView.findViewHolderForItemId(id) as? GroupHolder ?: return
        if (holder.itemId != id || holder.proxyGroup.id != id) return
        val card = holder.itemView as? com.google.android.material.card.MaterialCardView ?: return
        clearJumpHighlight()
        highlightCard = card
        highlightColor = card.cardBackgroundColor
        val foreground = com.google.android.material.color.MaterialColors.getColor(
            card, com.google.android.material.R.attr.colorOnSurface,
        )
        card.setCardBackgroundColor(androidx.core.graphics.ColorUtils.blendARGB(
            card.cardBackgroundColor.defaultColor, foreground, .12f,
        ))
        groupListView.postDelayed(clearHighlightTask, 220L)
    }

    override fun onResume() {
        super.onResume()
        jump?.onReady()
    }

    override fun onDestroyView() {
        if (::groupAdapter.isInitialized) groupAdapter.commitMove()
        touchHelper?.attachToRecyclerView(null)
        touchHelper = null
        searchInput?.animate()?.cancel()
        searchInput?.setOnQueryTextListener(null)
        searchInput = null
        searchRow = null
        classifyButton = null
        searchEmpty = null
        jump?.close()
        jump = null
        if (::undoManager.isInitialized) undoManager.dismiss()
        if (::groupAdapter.isInitialized) GroupManager.removeListener(groupAdapter)
        if (::groupListView.isInitialized) groupListView.adapter = null
        super.onDestroyView()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        activity = requireActivity() as MainActivity

        view.applyManagementListInsets(requireActivity().findViewById(R.id.vpn_control_bar))
        toolbar.setTitle(R.string.menu_group)
        toolbar.inflateMenu(R.menu.add_group_menu)
        toolbar.setOnMenuItemClickListener(this)

        groupListView = view.findViewById(R.id.group_list)
        layoutManager = FixedLinearLayoutManager(groupListView)
        groupListView.layoutManager = layoutManager
        groupAdapter = GroupAdapter()
        GroupManager.addListener(groupAdapter)
        groupListView.adapter = groupAdapter
        jump = GroupJumpController(groupListView, layoutManager, { groupAdapter.groupList.map { it.id } },
            { isResumed && !isHidden && view.translationX == 0f }, ::highlightGroup, ::clearJumpHighlight)
        if (preparedGroupId > 0L) {
            jump?.prepare(preparedGroupId)
            jump?.start()
        }
        setupSearch()
        if (preparedGroups == null) {
            val adapter = groupAdapter
            viewLifecycleOwner.lifecycleScope.launch { adapter.reload() }
        }
        preparedGroups = null
        preparedGroupId = 0L

        undoManager = DurableUndoSnackbar(activity, viewLifecycleOwner)

        touchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN, ItemTouchHelper.START
        ) {
            override fun interpolateOutOfBoundsScroll(
                recyclerView: RecyclerView, viewSize: Int, viewSizeOutOfBounds: Int,
                totalSize: Int, msSinceStartScroll: Long,
            ): Int = GroupDragScroll.pixels(recyclerView, viewSizeOutOfBounds)

            override fun getSwipeDirs(
                recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder
            ): Int {
                val proxyGroup = (viewHolder as GroupHolder).proxyGroup
                if (groupAdapter.savingOrder || proxyGroup.ungrouped || proxyGroup.id in GroupUpdater.updating) {
                    return 0
                }
                return super.getSwipeDirs(recyclerView, viewHolder)
            }

            override fun getDragDirs(
                recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder
            ): Int {
                val proxyGroup = (viewHolder as GroupHolder).proxyGroup
                if (searchState.isOpen || groupAdapter.savingOrder ||
                    proxyGroup.ungrouped || proxyGroup.id in GroupUpdater.updating) {
                    return 0
                }
                return super.getDragDirs(recyclerView, viewHolder)
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val group = (viewHolder as GroupHolder).proxyGroup
                removeFromGroup(group.id, deleteGroup = true)
            }

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder,
            ): Boolean {
                return groupAdapter.move(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)
            }

            override fun clearView(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
            ) {
                super.clearView(recyclerView, viewHolder)
                groupAdapter.commitMove()
            }
        }).also { it.attachToRecyclerView(groupListView) }

    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_search_groups -> expandSearch()

            R.id.action_new_group -> {
                (activity as? MainActivity)?.launchNewGroup()
            }

            R.id.action_update_all -> {
                MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.confirm)
                    .setMessage(R.string.update_all_subscription)
                    .setPositiveButton(R.string.yes) { _, _ ->
                        runOnDefaultDispatcher {
                            SagerDatabase.groupDao.allGroups()
                                .filter { it.type == GroupType.SUBSCRIPTION }
                                .forEach {
                                    GroupUpdater.startUpdate(it, true)
                                }
                        }
                    }
                    .setNegativeButton(R.string.no, null)
                    .show()
            }

            else -> return false
        }
        return true
    }

    override fun onBackPressed(): Boolean {
        if (searchRow?.isVisible != true) return false
        collapseSearch()
        return true
    }

    private fun setupSearch() {
        val appBar = toolbar.parent as ViewGroup
        val row = layoutInflater.inflate(R.layout.layout_group_search, appBar, false)
        val input = row.findViewById<SearchView>(R.id.group_search_input)
        val ink = ContextCompat.getColor(requireContext(), R.color.surge_text_primary)
        input.maxWidth = Int.MAX_VALUE
        input.findViewById<TextView>(androidx.appcompat.R.id.search_src_text).apply {
            id = R.id.group_search_query
            isSaveEnabled = false // The Fragment restores the exact query/mode, once.
            setTextColor(ink)
            setHintTextColor(ink)
        }
        val plate = input.findViewById<LinearLayout>(androidx.appcompat.R.id.search_plate)
        plate.setBackgroundColor(Color.TRANSPARENT)
        val clear = input.findViewById<View>(androidx.appcompat.R.id.search_close_btn)
        clear.visibility = View.GONE
        clear.layoutParams = LinearLayout.LayoutParams(0, 0) // SearchView can set it VISIBLE again.
        classifyButton = layoutInflater.inflate(R.layout.layout_group_search_classify, plate, false).apply {
            val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                Configuration.UI_MODE_NIGHT_YES
            background = GradientDrawable().apply {
                cornerRadius = resources.getDimension(R.dimen.ui_unified_input_radius)
                setColor(ContextCompat.getColor(context, R.color.pre26_inset_surface))
                setStroke(resources.getDimensionPixelSize(R.dimen.card_stroke_width),
                    if (night) Color.WHITE else Color.BLACK)
            }
            (this as TextView).setTextColor(ink)
            backgroundTintList = null
            setOnClickListener {
                val next = searchState.classify()
                if (next != searchState) {
                    searchState = next
                    hideSearchKeyboard(input)
                    renderSearchResults()
                }
            }
        }.also { plate.addView(it, plate.indexOfChild(clear)) }
        row.findViewById<ImageView>(R.id.group_search_close).apply {
            setColorFilter(ink)
            setOnClickListener { collapseSearch() }
        }
        appBar.addView(row)
        searchRow = row
        searchInput = input
        searchEmpty = requireView().findViewById(R.id.group_search_empty)
        input.setQuery(searchState.query, false)
        input.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextChange(newText: String): Boolean {
                val next = searchState.type(newText)
                if (next != searchState) {
                    searchState = next
                    renderSearchResults()
                }
                return true
            }

            override fun onQueryTextSubmit(query: String): Boolean {
                hideSearchKeyboard(input)
                return true
            }
        })
        // Restoration is not a user gesture: show the saved mode without reopening the IME.
        if (searchState.isOpen) {
            toolbar.isVisible = false
            row.isVisible = true
        }
        updateSearchAffordances()
    }

    private fun expandSearch() {
        val row = searchRow ?: return
        val input = searchInput ?: return
        if (searchState.isOpen || row.isVisible) return
        rememberListAnchor()
        jump?.cancel()
        groupAdapter.commitMove()
        searchState = GroupNameOrder.Search.ByName()
        toolbar.isVisible = false
        row.isVisible = true
        TopBarSearchMotion.enter(input)
        renderSearchResults()
        input.requestFocus()
        input.post {
            if (searchInput === input && searchState.isOpen && input.hasFocus()) {
                ViewCompat.getWindowInsetsController(input)?.show(WindowInsetsCompat.Type.ime())
            }
        }
    }

    private fun collapseSearch() {
        val row = searchRow ?: return
        val input = searchInput ?: return
        if (!searchState.isOpen) return
        searchState = GroupNameOrder.Search.Closed
        hideSearchKeyboard(input)
        groupListView.stopScroll()
        groupAdapter.updateDisplayedGroups()
        TopBarSearchMotion.exit(input) {
            if (searchInput === input && !searchState.isOpen) {
                row.isVisible = false
                toolbar.isVisible = true
                input.setQuery("", false)
            }
        }
    }

    private fun hideSearchKeyboard(input: SearchView) {
        ViewCompat.getWindowInsetsController(input)?.hide(WindowInsetsCompat.Type.ime())
        input.clearFocus()
    }

    private fun renderSearchResults() {
        groupListView.stopScroll()
        groupAdapter.updateDisplayedGroups()
        if (groupAdapter.itemCount > 0) layoutManager.scrollToPositionWithOffset(0, 0)
    }

    private fun updateSearchAffordances() {
        val classified = searchState == GroupNameOrder.Search.Classified
        classifyButton?.apply {
            isEnabled = searchState.canClassify
            isSelected = classified
            alpha = if (searchState.query.isEmpty()) 1f else .4f
        }
        searchEmpty?.apply {
            isVisible = searchState.isOpen && groupAdapter.hasSnapshot && groupAdapter.itemCount == 0
            if (isVisible) setText(if (classified) R.string.group_search_no_classified_matches
                else R.string.group_search_no_matches)
        }
    }

    private fun rememberListAnchor() {
        val position = layoutManager.findFirstVisibleItemPosition()
        val first = layoutManager.findViewByPosition(position) ?: return
        val id = groupAdapter.groupList.getOrNull(position)?.id ?: return
        normalListAnchor = ListAnchor(id, position, layoutManager.getDecoratedTop(first) - groupListView.paddingTop)
    }

    private fun restoreListAnchor() {
        val anchor = normalListAnchor ?: return
        if (searchState.isOpen || !groupAdapter.hasSnapshot) return
        normalListAnchor = null
        val rows = groupAdapter.groupList
        if (rows.isNotEmpty()) {
            val position = rows.indexOfFirst { it.id == anchor.id }.takeIf { it >= 0 }
                ?: anchor.position.coerceIn(rows.indices)
            layoutManager.scrollToPositionWithOffset(position, anchor.offset)
        }
    }

    private var pendingExportGroupId: Long? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingExportGroupId = savedInstanceState?.getLong(EXPORT_GROUP_STATE)?.takeIf { it > 0L }
        savedInstanceState?.let { state ->
            searchState = GroupNameOrder.Search.restore(
                state.getBoolean(SEARCH_OPEN_STATE), state.getString(SEARCH_QUERY_STATE).orEmpty(),
                state.getBoolean(SEARCH_CLASSIFIED_STATE),
            )
            val id = state.getLong(SEARCH_ANCHOR_ID)
            if (id > 0L) normalListAnchor = ListAnchor(id, state.getInt(SEARCH_ANCHOR_POSITION),
                state.getInt(SEARCH_ANCHOR_OFFSET))
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingExportGroupId?.let { outState.putLong(EXPORT_GROUP_STATE, it) }
        outState.putBoolean(SEARCH_OPEN_STATE, searchState.isOpen)
        if (searchState.isOpen) {
            outState.putString(SEARCH_QUERY_STATE, searchState.query)
            outState.putBoolean(SEARCH_CLASSIFIED_STATE, searchState == GroupNameOrder.Search.Classified)
        }
        normalListAnchor?.let {
            outState.putLong(SEARCH_ANCHOR_ID, it.id)
            outState.putInt(SEARCH_ANCHOR_POSITION, it.position)
            outState.putInt(SEARCH_ANCHOR_OFFSET, it.offset)
        }
    }

    private companion object {
        const val EXPORT_GROUP_STATE = "groupExport.id"
        const val SEARCH_OPEN_STATE = "groupSearch.open"
        const val SEARCH_QUERY_STATE = "groupSearch.query"
        const val SEARCH_CLASSIFIED_STATE = "groupSearch.classified"
        const val SEARCH_ANCHOR_ID = "groupSearch.anchorId"
        const val SEARCH_ANCHOR_POSITION = "groupSearch.anchorPosition"
        const val SEARCH_ANCHOR_OFFSET = "groupSearch.anchorOffset"
    }

    /** Build a single resolver snapshot for a deliberate group export. */
    private suspend fun groupExport(groupId: Long): Pair<String, Int> =
        withContext(Dispatchers.IO) {
            val group = SagerDatabase.groupDao.getById(groupId)
                ?: error("The selected group no longer exists")
            val snapshot = NodeShareExport(group.effectiveNodeDnsList())
            val links = mutableListOf<String>()
            for (node in SagerDatabase.proxyDao.getByGroup(groupId)) {
                currentCoroutineContext().ensureActive()
                links += snapshot.link(node)
            }
            links.joinToString("\n") to snapshot.unresolvedCount
        }

    private val exportProfiles =
        registerForActivityResult(ActivityResultContracts.CreateDocument()) { data ->
            val groupId = pendingExportGroupId
            pendingExportGroupId = null
            if (data == null || groupId == null) return@registerForActivityResult
            val resolver = requireContext().contentResolver
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    val (links, unresolved) = groupExport(groupId)
                    withContext(Dispatchers.IO) {
                        checkNotNull(resolver.openOutputStream(data)).bufferedWriter().use { it.write(links) }
                    }
                    if (isAdded) showGroupExportResult(true, unresolved)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (isAdded) showGroupExportResult(false, 0)
                }
            }
        }

    /** Report partial export separately from a successful file or clipboard operation. */
    private fun showGroupExportResult(success: Boolean, unresolved: Int) {
        val message = when {
            !success -> R.string.action_export_err
            unresolved > 0 -> R.string.share_entry_ip_unavailable
            else -> R.string.action_export_msg
        }
        snackbar(getString(message)).show()
    }

    private fun removeFromGroup(groupId: Long, deleteGroup: Boolean) {
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val batch = if (deleteGroup) GroupManager.deleteGroupUndoable(groupId)
                    else GroupManager.clearGroupUndoable(groupId)
                if (batch != null) undoManager.show(batch)
                else snackbar(getString(R.string.durable_delete_unavailable)).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.w(e)
                snackbar(getString(R.string.durable_delete_unavailable)).show()
            } finally {
                groupAdapter.reload()
            }
        }
    }

    inner class GroupAdapter : RecyclerView.Adapter<GroupHolder>(), GroupManager.Listener {

        private var snapshot = preparedGroups
        val allGroups: List<ProxyGroup> get() = snapshot?.all.orEmpty()
        val hasSnapshot: Boolean get() = snapshot != null
        val groupList = ArrayList<ProxyGroup>()
        var savingOrder = false
            private set
        private var moving = false
        private var reloadRevision = 0L

        init {
            setHasStableIds(true)
            stateRestorationPolicy = StateRestorationPolicy.PREVENT_WHEN_EMPTY
            groupList.addAll(displayedGroups())
        }

        suspend fun reload() {
            onMainDispatcher {
                if (view == null || groupListView.adapter !== this@GroupAdapter || moving || savingOrder) {
                    return@onMainDispatcher
                }
                val revision = ++reloadRevision
                try {
                    val groups = withContext(Dispatchers.IO) { loadGroups() }
                    if (isAttached() && revision == reloadRevision && !moving && !savingOrder) {
                        snapshot = groups
                        updateDisplayedGroups()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logs.w(e)
                    if (isAttached() && revision == reloadRevision && !moving && !savingOrder) {
                        updateDisplayedGroups()
                        snackbar(R.string.group_search_load_error).show()
                    }
                }
            }
        }

        private fun isAttached(): Boolean = view != null && groupListView.adapter === this

        private fun displayedGroups(): List<ProxyGroup> {
            val current = snapshot ?: return emptyList()
            return GroupNameOrder.displayed(current.all, searchState, { it.id in current.visibleIds }, ProxyGroup::displayName)
        }

        fun updateDisplayedGroups() {
            if (moving) return
            val groups = displayedGroups()
            groupList.clear()
            groupList.addAll(groups)
            notifyDataSetChanged()
            updateSearchAffordances()
            restoreListAnchor()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): GroupHolder {
            return GroupHolder(LayoutGroupItemBinding.inflate(layoutInflater, parent, false))
        }

        override fun onBindViewHolder(holder: GroupHolder, position: Int) {
            if (holder.itemView === highlightCard) clearJumpHighlight()
            holder.bind(groupList[position])
        }

        override fun onViewRecycled(holder: GroupHolder) {
            if (holder.itemView === highlightCard) clearJumpHighlight()
            super.onViewRecycled(holder)
        }

        override fun getItemCount(): Int {
            return groupList.size
        }

        override fun getItemId(position: Int): Long {
            return groupList[position].id
        }

        fun move(from: Int, to: Int): Boolean {
            if (searchState.isOpen || savingOrder || from == to || from !in groupList.indices || to !in groupList.indices) {
                return false
            }
            moving = true
            groupList.add(to, groupList.removeAt(from))
            notifyItemMoved(from, to)
            return true
        }

        fun commitMove() {
            if (!moving) return
            moving = false
            val ids = GroupNameOrder.replaceVisibleSlots(allGroups.map { it.id }, groupList.map { it.id })
            saveOrder(ids)
        }

        private fun saveOrder(ids: List<Long>) {
            if (!isAttached() || savingOrder) return
            savingOrder = true
            reloadRevision++
            GroupOrderStore.submit(ids) { result ->
                if (isAttached()) {
                    savingOrder = false
                    val groups = result.groups
                    if (groups != null) {
                        val previouslyVisible = snapshot?.visibleIds.orEmpty()
                        snapshot = GroupSnapshot(groups, groups.mapNotNullTo(mutableSetOf()) { group ->
                            group.id.takeIf { groups.size <= 1 || !group.ungrouped || it in previouslyVisible }
                        })
                    }
                    updateDisplayedGroups()
                    if (result.error != null) snackbar(R.string.group_search_save_error).show()
                    viewLifecycleOwner.lifecycleScope.launch { reload() }
                }
            }
        }

        override suspend fun groupAdd(group: ProxyGroup) {
            reload()
            if (group.type == GroupType.SUBSCRIPTION) {
                GroupUpdater.startUpdate(group, true)
            }
        }

        override suspend fun groupRestored(group: ProxyGroup) = reload()

        override suspend fun groupRemoved(groupId: Long) = reload()

        override suspend fun groupUpdated(group: ProxyGroup) {
            onMainDispatcher {
                if (!isAttached() || moving || savingOrder) return@onMainDispatcher
                val old = allGroups.firstOrNull { it.id == group.id }
                if (old == null || old.userOrder != group.userOrder || old.name != group.name ||
                    old.type != group.type || old.ungrouped != group.ungrouped || group.ungrouped
                ) {
                    reload()
                } else {
                    snapshot = snapshot?.let { current ->
                        current.copy(all = current.all.map { if (it.id == group.id) group else it })
                    }
                    val index = groupList.indexOfFirst { it.id == group.id }
                    if (index >= 0) {
                        groupList[index] = group
                        notifyItemChanged(index)
                    }
                }
            }
        }

        override suspend fun groupUpdated(groupId: Long) {
            onMainDispatcher {
                if (isAttached()) {
                    val index = groupList.indexOfFirst { it.id == groupId }
                    val group = allGroups.firstOrNull { it.id == groupId }
                    if (group == null || group.ungrouped) reload()
                    else if (index >= 0) notifyItemChanged(index)
                }
            }
        }

    }

    inner class GroupHolder(binding: LayoutGroupItemBinding) :
        RecyclerView.ViewHolder(binding.root) {

        lateinit var proxyGroup: ProxyGroup
        val groupName = binding.groupName
        val groupStatus = binding.groupStatus
        val groupTraffic = binding.groupTraffic
        val groupUser = binding.groupUser
        val groupJump = binding.groupJump
        val editButton = binding.edit
        val optionsButton = binding.options
        val updateButton = binding.groupUpdate
        val subscriptionUpdateProgress = binding.subscriptionUpdateProgress

        private fun onGroupMenuItemClick(item: MenuItem, menuGroup: ProxyGroup): Boolean {

            fun export(link: String) {
                val success = SagerNet.trySetPrimaryClip(link)
                activity.snackbar(if (success) R.string.action_export_msg else R.string.action_export_err)
                    .show()
            }

            when (item.itemId) {
                R.id.action_universal_qr -> {
                    QRCodeDialog(
                        menuGroup.toUniversalLink(), menuGroup.displayName()
                    ).showAllowingStateLoss(parentFragmentManager)
                }

                R.id.action_universal_clipboard -> {
                    export(menuGroup.toUniversalLink())
                }

                R.id.action_export_clipboard -> {
                    val groupId = menuGroup.id
                    viewLifecycleOwner.lifecycleScope.launch {
                        try {
                            val (links, unresolved) = groupExport(groupId)
                            if (isAdded) showGroupExportResult(SagerNet.trySetPrimaryClip(links), unresolved)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            if (isAdded) showGroupExportResult(false, 0)
                        }
                    }
                }

                R.id.action_export_file -> {
                    pendingExportGroupId = menuGroup.id
                    startFilesForResult(exportProfiles, "profiles_${menuGroup.displayName()}.txt")
                }

                R.id.action_clear -> {
                    MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.confirm)
                        .setMessage(R.string.clear_profiles_message)
                        .setPositiveButton(R.string.yes) { _, _ ->
                            removeFromGroup(menuGroup.id, deleteGroup = false)
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            }

            return true
        }


        fun bind(group: ProxyGroup) {
            proxyGroup = group

            itemView.setOnClickListener { }

            val isSubscription = proxyGroup.type == GroupType.SUBSCRIPTION
            editButton.isGone = proxyGroup.ungrouped
            groupName.text = proxyGroup.displayName()
            groupJump.isGone = proxyGroup.ungrouped
            groupJump.setOnClickListener {
                (activity as? MainActivity)?.openConfigurationGroup(group.id)
            }
            groupStatus.text = ""

            editButton.setOnClickListener {
                if (group.id in GroupUpdater.updating) return@setOnClickListener
                startActivity(Intent(it.context, GroupSettingsActivity::class.java).apply {
                    putExtra(GroupSettingsActivity.EXTRA_GROUP_ID, group.id)
                })
            }

            updateButton.setOnClickListener {
                GroupUpdater.startUpdate(proxyGroup, true)
            }

            optionsButton.setOnClickListener {
                val popup = PopupMenu(requireContext(), it)
                popup.menuInflater.inflate(R.menu.group_action_menu, popup.menu)

                if (!isSubscription) {
                    popup.menu.removeItem(R.id.action_share_subscription)
                }
                FlMenu.show(it, popup.menu) { item ->
                    view != null && isAdded && onGroupMenuItemClick(item, group)
                }
            }

            val updating = proxyGroup.id in GroupUpdater.updating
            updateButton.isInvisible = !isSubscription || updating
            subscriptionUpdateProgress.isVisible = updating
            if (updating) {
                if (!GroupUpdater.progress.containsKey(proxyGroup.id)) {
                    subscriptionUpdateProgress.isIndeterminate = true
                } else {
                    subscriptionUpdateProgress.isIndeterminate = false
                    GroupUpdater.progress[proxyGroup.id]?.let {
                        subscriptionUpdateProgress.max = it.max
                        subscriptionUpdateProgress.progress = it.progress
                    }
                }
            }
            editButton.isEnabled = !updating
            editButton.alpha = if (editButton.isEnabled) 1f else 0.5f

            val subscription = proxyGroup.subscription
            val details = subscription?.takeIf { isSubscription }?.let {
                SubscriptionCardDetails.from(it.subscriptionUserinfo, it.bytesUsed, it.bytesRemaining, it.expiryDate)
            }
            val usage = details?.let {
                val used = SubscriptionCardDetails.compactBytes(it.used, spaced = true)
                when {
                    it.total != null -> getString(R.string.subscription_card_quota, used,
                        SubscriptionCardDetails.compactBytes(it.total))
                    it.used > 0 -> getString(R.string.subscription_used, used)
                    else -> null
                }
            }
            val expiry = details?.expiry
            groupTraffic.text = if (usage != null && expiry != null) {
                getString(R.string.subscription_card_expiry, usage, expiry)
            } else usage ?: expiry.orEmpty()
            groupTraffic.isInvisible = groupTraffic.text.isEmpty()

            groupUser.text = subscription?.username ?: ""

            val boundGroupId = group.id
            runOnDefaultDispatcher {
                val size = SagerDatabase.proxyDao.countByGroup(boundGroupId)
                onMainDispatcher {
                    if (!isAdded || proxyGroup.id != boundGroupId) return@onMainDispatcher
                    when (group.type) {
                        GroupType.BASIC -> {
                            if (size == 0L) {
                                groupStatus.setText(R.string.group_status_empty)
                            } else {
                                groupStatus.text = app.getString(R.string.group_status_proxies, size)
                            }
                        }

                        GroupType.SUBSCRIPTION -> {
                            groupStatus.text = if (size == 0L) {
                                app.getString(R.string.group_status_empty_subscription)
                            } else {
                                app.getString(
                                    R.string.group_status_proxies_subscription,
                                    size,
                                    SubscriptionCardDetails.updated(subscription?.lastUpdated?.toLong()),
                                )
                            }

                        }
                    }
                }

            }

        }
    }

}
