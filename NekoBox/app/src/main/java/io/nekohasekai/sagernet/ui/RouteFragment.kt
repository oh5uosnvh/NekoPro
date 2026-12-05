package io.nekohasekai.sagernet.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import android.widget.PopupWindow
import androidx.appcompat.widget.PopupMenu
import io.nekohasekai.sagernet.widget.FlMenu
import androidx.appcompat.widget.Toolbar
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.RemoteRouteUpdater
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.databinding.LayoutEmptyRouteBinding
import io.nekohasekai.sagernet.databinding.LayoutRouteItemBinding
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.widget.applyManagementListInsets
import io.nekohasekai.sagernet.widget.DurableUndoSnackbar
import kotlinx.coroutines.CancellationException
import java.util.concurrent.atomic.AtomicLong

class RouteFragment : ToolbarFragment(R.layout.layout_route), Toolbar.OnMenuItemClickListener {

    lateinit var activity: MainActivity
    lateinit var ruleListView: RecyclerView
    lateinit var ruleAdapter: RuleAdapter
    private lateinit var undoManager: DurableUndoSnackbar

    private var outboundPopup: PopupWindow? = null
    private var toolbarPopup: PopupWindow? = null
    private var pendingProfileRuleId = 0L
    private val savingOutbounds = hashSetOf<Long>()
    private var updatingBuiltinRules = false

    override fun onResume() {
        super.onResume()
        if (::ruleAdapter.isInitialized && view != null) viewLifecycleOwner.lifecycleScope.launch { ruleAdapter.reload() }
    }

    private val chooseRuleProfile = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val ruleId = pendingProfileRuleId
        pendingProfileRuleId = 0L
        if (result.resultCode == Activity.RESULT_OK && ruleId > 0) {
            val profileId = result.data?.getLongExtra(ProfileSelectActivity.EXTRA_PROFILE_ID, 0L) ?: 0L
            if (profileId > 0) saveQuickOutbound(ruleId, profileId)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingProfileRuleId = savedInstanceState?.getLong("pendingProfileRuleId", 0L) ?: 0L
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong("pendingProfileRuleId", pendingProfileRuleId)
    }

    private fun showQuickOutbound(anchor: View, ruleId: Long, outbound: Long) {
        if (ruleId in savingOutbounds || pendingProfileRuleId != 0L) return
        outboundPopup?.dismiss()
        outboundPopup = RouteOutboundMenu.show(anchor, outbound) { position ->
            when(position) {
                0 -> saveQuickOutbound(ruleId, 0)
                1 -> saveQuickOutbound(ruleId, -1)
                2 -> saveQuickOutbound(ruleId, -2)
                3 -> {
                    pendingProfileRuleId = ruleId
                    chooseRuleProfile.launch(Intent(requireContext(), ProfileSelectActivity::class.java).apply {
                        if (outbound > 0) ProfileManager.getProfile(outbound)?.let {
                            putExtra(ProfileSelectActivity.EXTRA_SELECTED, it)
                        }
                    })
                }
            }
        }
    }

    private fun saveQuickOutbound(ruleId: Long, outbound: Long) {
        if (!savingOutbounds.add(ruleId)) return
        lifecycleScope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { RouteOutboundStore.set(SagerDatabase.instance, ruleId, outbound) }
                if (saved == null) {
                    if (isAdded) snackbar(getString(R.string.route_quick_save_failed)).show()
                    return@launch
                }
                // UI labels are published from the latest persisted row so parallel switch updates win correctly.
                val latest = withContext(Dispatchers.IO) { SagerDatabase.rulesDao.getById(ruleId) } ?: return@launch
                ProfileManager.ruleIterator { onUpdated(latest) }
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                Logs.w(error)
                if (isAdded) snackbar(getString(R.string.route_quick_save_failed)).show()
            } finally { savingOutbounds.remove(ruleId) }
        }
    }

    override fun onDestroyView() {
        outboundPopup?.dismiss()
        outboundPopup = null
        toolbarPopup?.dismiss()
        toolbarPopup = null
        if (::ruleAdapter.isInitialized) ProfileManager.removeListener(ruleAdapter)
        if (::undoManager.isInitialized) undoManager.dismiss()
        if (::ruleListView.isInitialized) ruleListView.adapter = null
        super.onDestroyView()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        activity = requireActivity() as MainActivity

        view.applyManagementListInsets(requireActivity().findViewById(R.id.vpn_control_bar))
        toolbar.setTitle(R.string.menu_route)
        toolbar.menu.clear()
        toolbar.inflateMenu(R.menu.route_unified)
        toolbar.setOnMenuItemClickListener(this)

        ruleListView = view.findViewById(R.id.route_list)
        ruleListView.layoutManager = FixedLinearLayoutManager(ruleListView)
        ruleAdapter = RuleAdapter()
        ProfileManager.addListener(ruleAdapter)
        ruleListView.adapter = ruleAdapter
        undoManager = DurableUndoSnackbar(activity, viewLifecycleOwner)

        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, ItemTouchHelper.START) {

            override fun getSwipeDirs(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
            ) = if (viewHolder is RuleAdapter.DocumentHolder) {
                0
            } else {
                super.getSwipeDirs(recyclerView, viewHolder)
            }

            override fun getDragDirs(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
            ) = if (viewHolder is RuleAdapter.DocumentHolder) {
                0
            } else {
                super.getDragDirs(recyclerView, viewHolder)
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val id = (viewHolder as RuleAdapter.RuleHolder).rule.id
                viewLifecycleOwner.lifecycleScope.launch {
                    try {
                        val batch = ProfileManager.deleteRuleUndoable(id)
                        if (batch != null) undoManager.show(batch)
                        else snackbar(R.string.durable_delete_unavailable).show()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logs.w(e)
                        snackbar(R.string.durable_delete_unavailable).show()
                    } finally {
                        ruleAdapter.reload()
                    }
                }
            }

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder,
            ): Boolean {
                return if (target is RuleAdapter.DocumentHolder) {
                    false
                } else {
                    ruleAdapter.move(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)
                    true
                }
            }

            override fun clearView(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
            ) {
                super.clearView(recyclerView, viewHolder)
                ruleAdapter.commitMove()
            }

            // REQ-04：与配置页/分组页统一——拖到列表边缘匀速自动滚动（不随停留
            // 渐进加速），速度由偏好 dragScrollSpeed 驱动，替换默认的加速滚动。
            override fun interpolateOutOfBoundsScroll(
                recyclerView: RecyclerView,
                viewSize: Int,
                viewSizeOutOfBounds: Int,
                totalSize: Int,
                msSinceStartScroll: Long,
            ): Int {
                return GroupDragScroll.pixels(recyclerView, viewSizeOutOfBounds)
            }
        }).attachToRecyclerView(ruleListView)
    }

    override fun onDestroy() {
        if (::ruleAdapter.isInitialized) {
            ProfileManager.removeListener(ruleAdapter)
        }
        super.onDestroy()
    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_route_unified -> {
                toolbarPopup?.dismiss()
                val anchor = toolbar.findViewById<View>(R.id.action_route_unified) ?: toolbar
                val menu = PopupMenu(requireContext(), anchor).menu
                requireActivity().menuInflater.inflate(R.menu.route_unified_actions, menu)
                menu.findItem(R.id.action_update_builtin_routes).isEnabled = !updatingBuiltinRules
                toolbarPopup = FlMenu.show(anchor, menu, ::onMenuItemClick)
            }
            R.id.action_new_route -> {
                startActivity(Intent(context, RouteSettingsActivity::class.java))
            }
            R.id.action_reset_route -> {
                MaterialAlertDialogBuilder(activity).setTitle(R.string.route_reset_title)
                    .setMessage(R.string.route_reset_message)
                    .setPositiveButton(R.string.route_reset) { _, _ ->
                        undoManager.dismiss()
                        runOnDefaultDispatcher {
                            // Restore only the catalog entries; custom routes and manual rules survive.
                            ProfileManager.ensureDefaultRoutes(reset = true)
                            ruleAdapter.reload()
                            onMainDispatcher { if (view != null) needReload() }
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            R.id.action_update_builtin_routes -> {
                if (updatingBuiltinRules) return true
                updatingBuiltinRules = true
                item.isEnabled = false
                snackbar(R.string.route_updating).show()
                viewLifecycleOwner.lifecycleScope.launch {
                    try {
                    withContext(Dispatchers.IO) { ProfileManager.ensureDefaultRoutes() }
                    val result = RemoteRouteUpdater.updateAllDetailed()
                    ruleAdapter.reload()
                    needReload()
                    if (isAdded) {
                        val count = result.succeeded.sumOf { it.second }
                        val message = if (result.failed.isEmpty()) {
                            getString(R.string.route_update_success, result.succeeded.size, count)
                        } else getString(R.string.route_update_partial, result.succeeded.size, count,
                            result.failed.size, result.failed.joinToString(", ") { it.first })
                        MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.route_update_result)
                            .setMessage(message).setPositiveButton(android.R.string.ok, null).show()
                    }
                    } finally {
                        updatingBuiltinRules = false
                        item.isEnabled = true
                    }
                }
            }
            R.id.action_manage_assets -> {
                startActivity(Intent(requireContext(), AssetsActivity::class.java))
            }
        }
        return true
    }

    inner class RuleAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>(), ProfileManager.RuleListener {

        val ruleList = ArrayList<RuleEntity>()
        private val rowChanged = Any()
        private val rowRevision = AtomicLong()

        suspend fun reload() {
            val revision = rowRevision.get()
            val rules = withContext(Dispatchers.IO) { ProfileManager.getRules() }
            ruleListView.post {
                if (view == null || ruleListView.adapter !== this) return@post
                // A saved choice received while this snapshot was loading makes it stale.
                if (rowRevision.get() != revision) {
                    viewLifecycleOwner.lifecycleScope.launch { reload() }
                    return@post
                }
                // A resume refresh (including return from the profile picker) must not replace
                // visible holders before they can animate their old outbound label.
                val sameRows = rules.size == ruleList.size && rules.indices.all { rules[it].id == ruleList[it].id }
                ruleList.clear()
                ruleList.addAll(rules)
                if (!sameRows) notifyDataSetChanged()
                else if (rules.isNotEmpty()) notifyItemRangeChanged(1, rules.size, rowChanged)
            }
        }

        init {
            runOnDefaultDispatcher {
                reload()
            }
        }

        override fun onCreateViewHolder(
            parent: ViewGroup,
            viewType: Int,
        ): RecyclerView.ViewHolder {
            return if (viewType == 0) {
                DocumentHolder(LayoutEmptyRouteBinding.inflate(layoutInflater, parent, false))
            } else {
                RuleHolder(LayoutRouteItemBinding.inflate(layoutInflater, parent, false))
            }
        }

        override fun getItemViewType(position: Int): Int {
            if (position == 0) return 0
            return 1
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            if (holder is DocumentHolder) {
                holder.bind()
            } else if (holder is RuleHolder) {
                holder.bind(ruleList[position - 1])
            }
        }

        override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
            if (holder is RuleHolder) holder.routeOutbound.recycle()
            super.onViewRecycled(holder)
        }

        override fun getItemCount(): Int {
            return ruleList.size + 1
        }

        override fun getItemId(position: Int): Long {
            if (position == 0) return 0L
            return ruleList[position - 1].id
        }

        private val updated = HashSet<RuleEntity>()
        fun move(from: Int, to: Int) {
            val first = ruleList[from - 1]
            var previousOrder = first.userOrder
            val (step, range) = if (from < to) Pair(1, from - 1 until to - 1) else Pair(-1, to downTo from - 1)
            for (i in range) {
                val next = ruleList[i + step]
                val order = next.userOrder
                next.userOrder = previousOrder
                previousOrder = order
                ruleList[i] = next
                updated.add(next)
            }
            first.userOrder = previousOrder
            ruleList[to - 1] = first
            updated.add(first)
            notifyItemMoved(from, to)
        }

        fun commitMove() {
            val changes = updated.map { it.id to it.userOrder }
            updated.clear()
            if (changes.isEmpty()) return
            lifecycleScope.launch {
                withContext(Dispatchers.IO) {
                    SagerDatabase.instance.runInTransaction {
                        changes.forEach { (id, order) -> SagerDatabase.rulesDao.updateOrder(id, order) }
                    }
                }
                needReload()
            }
        }

        override suspend fun onAdd(rule: RuleEntity) {
            ruleListView.post {
                if (view == null || ruleListView.adapter !== this) return@post
                // A concurrent reload may already include this newly persisted row.
                if (ruleList.any { it.id == rule.id }) {
                    needReload()
                    return@post
                }
                ruleList.add(rule)
                ruleAdapter.notifyItemInserted(ruleList.size)
                needReload()
            }
        }

        override suspend fun onUpdated(rule: RuleEntity) {
            rowRevision.incrementAndGet()
            ruleListView.post {
                if (view == null || ruleListView.adapter !== this) return@post
                val index = ruleList.indexOfFirst { it.id == rule.id }
                if (index < 0) return@post
                // Quick outbound changes must not undo an in-progress reorder or switch interaction.
                val updated = rule.copy(userOrder = ruleList[index].userOrder)
                if (ruleList[index] != updated) {
                    ruleList[index] = updated
                    // A non-null payload keeps this a same-holder update, not a card crossfade.
                    notifyItemChanged(index + 1, rowChanged)
                }
                needReload()
            }
        }

        override suspend fun onRemoved(ruleId: Long) {
            reload()
            onMainDispatcher { if (view != null) needReload() }
        }

        override suspend fun onRestored() {
            reload()
            onMainDispatcher { if (view != null) needReload() }
        }

        override suspend fun onCleared() {
            ruleListView.post {
                ruleList.clear()
                ruleAdapter.notifyDataSetChanged()
                needReload()
            }
        }

        inner class DocumentHolder(binding: LayoutEmptyRouteBinding) : RecyclerView.ViewHolder(binding.root) {
            fun bind() {
                itemView.setOnClickListener {
                    it.context.launchCustomTab("https://matsuridayo.github.io/nb4a-route/")
                }
            }
        }

        private fun postFreshRule(ruleId: Long) {
            runOnDefaultDispatcher {
                val fresh = SagerDatabase.rulesDao.getById(ruleId) ?: return@runOnDefaultDispatcher
                ProfileManager.ruleIterator { onUpdated(fresh) }
            }
        }

        inner class RuleHolder(binding: LayoutRouteItemBinding) : RecyclerView.ViewHolder(binding.root) {

            lateinit var rule: RuleEntity
            val profileName = binding.profileName
            val profileType = binding.profileType
            internal val routeOutbound = binding.routeOutbound
            val editButton = binding.edit
            val shareLayout = binding.share
            val enableSwitch = binding.enable

            fun bind(ruleEntity: RuleEntity) {
                rule = ruleEntity
                val name = rule.displayName()
                if (profileName.text.toString() != name) profileName.text = name
                val summary = rule.mkSummary()
                if (profileType.text.toString() != summary) profileType.text = summary
                routeOutbound.bind(rule.id, RouteOutboundLabel(
                    rule.outbound,
                    rule.displayOutbound(),
                    ContextCompat.getColor(itemView.context, RouteOutboundMenu.color(rule.outbound)),
                ))
                routeOutbound.isClickable = true
                routeOutbound.isFocusable = true
                routeOutbound.setOnClickListener { anchor ->
                    showQuickOutbound(anchor, rule.id, rule.outbound)
                }

                itemView.setOnClickListener(null)
                itemView.isClickable = false
                itemView.isFocusable = false
                enableSwitch.setOnCheckedChangeListener(null)
                enableSwitch.isChecked = rule.enabled
                enableSwitch.setOnCheckedChangeListener { _, isChecked ->
                    val ruleId = rule.id
                    rule.enabled = isChecked
                    runOnDefaultDispatcher {
                        SagerDatabase.rulesDao.updateEnabled(ruleId, isChecked)
                        postFreshRule(ruleId)
                        onMainDispatcher {
                            needReload()
                        }
                    }
                }
                editButton.setOnClickListener {
                    startActivity(Intent(it.context, RouteSettingsActivity::class.java).apply {
                        putExtra(RouteSettingsActivity.EXTRA_ROUTE_ID, rule.id)
                    })
                }
            }
        }

    }

}
