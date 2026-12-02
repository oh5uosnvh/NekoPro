package io.nekohasekai.sagernet.ui

import android.content.Intent
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.Toolbar
import androidx.core.view.*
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
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.widget.FlMenu
import io.nekohasekai.sagernet.widget.ListListener
import io.nekohasekai.sagernet.widget.QRCodeDialog
import io.nekohasekai.sagernet.widget.DurableUndoSnackbar
import androidx.lifecycle.lifecycleScope
import io.nekohasekai.sagernet.ipinfo.NodeShareExport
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
    private var preparedGroups: List<ProxyGroup>? = null
    private var jump: GroupJumpController? = null
    private var highlightCard: com.google.android.material.card.MaterialCardView? = null
    private var highlightColor: android.content.res.ColorStateList? = null
    private val clearHighlightTask = Runnable { clearJumpHighlight() }

    internal suspend fun prepareGroupJump(id: Long): Boolean {
        val groups = withContext(Dispatchers.IO) { loadVisibleGroups(id) }
        if (groups.none { it.id == id }) return false
        preparedGroupId = id
        preparedGroups = groups
        return true
    }

    private fun loadVisibleGroups(targetId: Long = 0L): List<ProxyGroup> {
        val groups = SagerDatabase.groupDao.allGroups()
        return if (groups.size <= 1) groups else groups.filter {
            !it.ungrouped || it.id == targetId || SagerDatabase.proxyDao.countByGroup(it.id) != 0L
        }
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
        jump?.close()
        jump = null
        if (::undoManager.isInitialized) undoManager.dismiss()
        if (::groupAdapter.isInitialized) GroupManager.removeListener(groupAdapter)
        super.onDestroyView()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        activity = requireActivity() as MainActivity

        ViewCompat.setOnApplyWindowInsetsListener(view, ListListener)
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
        preparedGroups = null
        preparedGroupId = 0L

        undoManager = DurableUndoSnackbar(activity, viewLifecycleOwner)
        undoManager.restore(DeleteUndoScope.GROUPS)

        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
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
                if (proxyGroup.ungrouped || proxyGroup.id in GroupUpdater.updating) {
                    return 0
                }
                return super.getSwipeDirs(recyclerView, viewHolder)
            }

            override fun getDragDirs(
                recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder
            ): Int {
                val proxyGroup = (viewHolder as GroupHolder).proxyGroup
                if (proxyGroup.ungrouped || proxyGroup.id in GroupUpdater.updating) {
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
                groupAdapter.move(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)
                return true
            }

            override fun clearView(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
            ) {
                super.clearView(recyclerView, viewHolder)
                groupAdapter.commitMove()
            }
        }).attachToRecyclerView(groupListView)

    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_new_group -> {
                startActivity(Intent(context, GroupSettingsActivity::class.java))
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
        }
        return true
    }

    private var pendingExportGroupId: Long? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingExportGroupId = savedInstanceState?.getLong(EXPORT_GROUP_STATE)?.takeIf { it > 0L }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingExportGroupId?.let { outState.putLong(EXPORT_GROUP_STATE, it) }
    }

    private companion object {
        const val EXPORT_GROUP_STATE = "groupExport.id"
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

        val groupList = ArrayList<ProxyGroup>().apply { preparedGroups?.let(::addAll) }

        suspend fun reload() {
            val groups = withContext(Dispatchers.IO) {
                val all = SagerDatabase.groupDao.allGroups()
                all.filterNot {
                    it.ungrouped && all.size > 1 && SagerDatabase.proxyDao.countByGroup(it.id) == 0L
                }
            }
            onMainDispatcher {
                if (view == null || groupListView.adapter !== this) return@onMainDispatcher
                groupList.clear()
                groupList.addAll(groups)
                notifyDataSetChanged()
            }
        }

        init {
            setHasStableIds(true)

            if (preparedGroups == null) {
                viewLifecycleOwner.lifecycleScope.launch { reload() }
            }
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

        private val updated = HashSet<ProxyGroup>()

        fun move(from: Int, to: Int) {
            val first = groupList[from]
            var previousOrder = first.userOrder
            val (step, range) = if (from < to) Pair(1, from until to) else Pair(
                -1, to + 1 downTo from
            )
            for (i in range) {
                val next = groupList[i + step]
                val order = next.userOrder
                next.userOrder = previousOrder
                previousOrder = order
                groupList[i] = next
                updated.add(next)
            }
            first.userOrder = previousOrder
            groupList[to] = first
            updated.add(first)
            notifyItemMoved(from, to)
        }

        fun commitMove() = runOnDefaultDispatcher {
            updated.forEach { SagerDatabase.groupDao.updateGroup(it) }
            updated.clear()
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
            val index = groupList.indexOfFirst { it.id == group.id }
            if (index == -1) {
                reload()
                return
            }
            groupList[index] = group
            onMainDispatcher {

                notifyItemChanged(index)
            }
        }

        override suspend fun groupUpdated(groupId: Long) {
            val index = groupList.indexOfFirst { it.id == groupId }
            if (index == -1) {
                reload()
                return
            }
            onMainDispatcher {
                notifyItemChanged(index)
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
            updateButton.isInvisible = !isSubscription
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

            if (proxyGroup.id in GroupUpdater.updating) {
                (groupName.parent as LinearLayout).apply {
                    setPadding(paddingLeft, dp2px(11), paddingRight, paddingBottom)
                }

                subscriptionUpdateProgress.isVisible = true

                if (!GroupUpdater.progress.containsKey(proxyGroup.id)) {
                    subscriptionUpdateProgress.isIndeterminate = true
                } else {
                    subscriptionUpdateProgress.isIndeterminate = false
                    GroupUpdater.progress[proxyGroup.id]?.let {
                        subscriptionUpdateProgress.max = it.max
                        subscriptionUpdateProgress.progress = it.progress
                    }
                }

                updateButton.isInvisible = true
            } else {
                (groupName.parent as LinearLayout).apply {
                    setPadding(paddingLeft, dp2px(15), paddingRight, paddingBottom)
                }

                subscriptionUpdateProgress.isVisible = false
                updateButton.isInvisible = !isSubscription
                editButton.isGone = proxyGroup.ungrouped
            }
            editButton.isEnabled = proxyGroup.id !in GroupUpdater.updating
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
            groupTraffic.isVisible = groupTraffic.text.isNotEmpty()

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
