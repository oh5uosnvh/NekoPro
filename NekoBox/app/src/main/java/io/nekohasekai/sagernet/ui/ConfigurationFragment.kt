package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.widget.showWithDialogBackdrop
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.Menu
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.lifecycleScope
import io.nekohasekai.sagernet.widget.QuickLongPress
import io.nekohasekai.sagernet.widget.AnimatedPopupWindow
import android.view.MenuItem
import android.view.View
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.SearchView
import androidx.appcompat.widget.Toolbar
import androidx.core.net.toUri
import androidx.core.view.OneShotPreDrawListener
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.GridLayoutManager
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceDataStore
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator
import io.nekohasekai.sagernet.widget.ConfigurationNodeList
import io.nekohasekai.sagernet.widget.GroupPillMotion
import io.nekohasekai.sagernet.widget.GroupPillTabLayout
import io.nekohasekai.sagernet.widget.GroupTabPill
import io.nekohasekai.sagernet.GroupOrder
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.aidl.TrafficData
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.proto.LatencyBatch
import io.nekohasekai.sagernet.bg.proto.TcpLatencyTest
import io.nekohasekai.sagernet.bg.proto.UrlTest
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.GroupManager
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.database.groupAfterRemoval
import io.nekohasekai.sagernet.database.preference.OnPreferenceDataStoreChangeListener
import io.nekohasekai.sagernet.databinding.LayoutProfileListBinding
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.toUniversalLink
import io.nekohasekai.sagernet.group.GroupUpdater
import io.nekohasekai.sagernet.group.RawUpdater
import io.nekohasekai.sagernet.group.SubscriptionConfigFileStore
import io.nekohasekai.sagernet.ktx.FixedLinearLayoutManager
import io.nekohasekai.sagernet.ipinfo.AddressRedactor
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.SubscriptionFoundException
import io.nekohasekai.sagernet.ktx.alert
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.getColour
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.readableMessage
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.ktx.runOnLifecycleDispatcher
import io.nekohasekai.sagernet.ktx.runOnMainDispatcher
import io.nekohasekai.sagernet.ktx.showAllowingStateLoss
import io.nekohasekai.sagernet.ktx.snackbar
import io.nekohasekai.sagernet.ktx.startFilesForResult
import io.nekohasekai.sagernet.ktx.tryToShow
import io.nekohasekai.sagernet.ui.profile.ChainSettingsActivity
import io.nekohasekai.sagernet.ui.profile.HttpSettingsActivity
import io.nekohasekai.sagernet.ui.profile.HysteriaSettingsActivity
import io.nekohasekai.sagernet.ui.profile.MieruSettingsActivity
import io.nekohasekai.sagernet.ui.profile.NaiveSettingsActivity
import io.nekohasekai.sagernet.ui.profile.SSHSettingsActivity
import io.nekohasekai.sagernet.ui.profile.ShadowsocksSettingsActivity
import io.nekohasekai.sagernet.ui.profile.ShadowsocksRSettingsActivity
import io.nekohasekai.sagernet.ui.profile.SocksSettingsActivity
import io.nekohasekai.sagernet.ui.profile.TrojanGoSettingsActivity
import io.nekohasekai.sagernet.ui.profile.TrojanSettingsActivity
import io.nekohasekai.sagernet.ui.profile.TuicSettingsActivity
import androidx.appcompat.app.AlertDialog
import io.nekohasekai.sagernet.ui.profile.JuicitySettingsActivity
import io.nekohasekai.sagernet.ui.profile.VMessSettingsActivity
import io.nekohasekai.sagernet.ui.profile.WireGuardSettingsActivity
import io.nekohasekai.sagernet.widget.QRCodeDialog
import io.nekohasekai.sagernet.widget.EndpointTextView
import io.nekohasekai.sagernet.widget.ProfileNameTextView
import io.nekohasekai.sagernet.widget.DurableUndoSnackbar
import io.nekohasekai.sagernet.database.DeleteUndoScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.matsuri.nb4a.Protocols
import moe.matsuri.nb4a.proxy.anytls.AnyTLSSettingsActivity
import moe.matsuri.nb4a.proxy.config.ConfigSettingActivity
import moe.matsuri.nb4a.proxy.shadowtls.ShadowTLSSettingsActivity
import moe.matsuri.nb4a.ui.ConnectionTestNotification
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipInputStream

class ConfigurationFragment @JvmOverloads constructor(
    val select: Boolean = false, val selectedItem: ProxyEntity? = null, val titleRes: Int = 0
) : ToolbarFragment(R.layout.layout_group_list),
    PopupMenu.OnMenuItemClickListener,
    Toolbar.OnMenuItemClickListener,
    SearchView.OnQueryTextListener,
    OnPreferenceDataStoreChangeListener {

    interface SelectCallback {
        fun returnProfile(profileId: Long)
    }

    lateinit var adapter: GroupPagerAdapter
    lateinit var tabLayout: GroupPillTabLayout
    lateinit var groupPager: ViewPager2

    /**
     * Tracks the currently running latency test (TCPing or URL test) so forced restarts
     * and Fragment teardown cancel any active test type without leaking dialogs, jobs,
     * or notifications.
     */
    private class ActiveTestHandle(
        val token: Int,
        @Volatile var dialog: AlertDialog? = null,
        @Volatile var notification: ConnectionTestNotification? = null,
        @Volatile var isHidden: Boolean = false,
        private val onCancel: () -> Unit,
    ) {
        private val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)

        fun cancel(dismissDialog: Boolean = true) {
            if (!cancelled.compareAndSet(false, true)) return
            runCatching { onCancel() }.onFailure { Logs.w(it) }
            runCatching { notification?.updateNotification(0, 0, true) }.onFailure { Logs.w(it) }
            notification = null
            if (dismissDialog) {
                runCatching { dialog?.dismiss() }.onFailure { Logs.w(it) }
            }
            dialog = null
            isHidden = false
        }

        fun restoreIfHidden() {
            if (!isHidden || cancelled.get()) return
            isHidden = false
            runCatching { notification?.updateNotification(0, 0, true) }.onFailure { Logs.w(it) }
            notification = null
            runCatching { dialog?.show() }.onFailure { Logs.w(it) }
        }
    }

    @Volatile
    private var activeTestHandle: ActiveTestHandle? = null

    private var lastHideNodeAddress: Boolean? = null

    private val topBar = TopBarController(this)
    private val searchScope = SearchScopeController()
    private var groupTabsMediator: TabLayoutMediator? = null
    private var groupPillMotion: GroupPillMotion? = null
    private val groupTabs = LinkedHashMap<Long, TabLayout.Tab>()
    private var pageTransition: GroupPageTransition? = null
    private val groupSelection = ConfigurationGroupSelection()
    private var groupSelectionPreDraw: OneShotPreDrawListener? = null
    private var restoringPager = false
    private var groupHeaderHeight = 0
    private var groupCapsuleBottom = 0
    private val tabLongPressBindings = java.util.WeakHashMap<View, QuickLongPress>()
    private val groupActions = ConfigurationGroupActions(this)
    private var searchQueryText = ""
    private var searchResultsAdapter: GroupFragment.ConfigurationAdapter? = null
    private var nodeUndo: DurableUndoSnackbar? = null
    private val searchBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = topBar.collapseSearch()
    }
    fun onSearchStateChanged(expanded: Boolean) { searchBackCallback.isEnabled = expanded }
    // Observe the host activity, not tab/navigation hides: backgrounding alone minimizes tests.
    private val hostLifecycleObserver = object : androidx.lifecycle.DefaultLifecycleObserver {
        override fun onStop(owner: androidx.lifecycle.LifecycleOwner) { minimizeActiveLatencyTest() }
        override fun onStart(owner: androidx.lifecycle.LifecycleOwner) { resumeActiveLatencyTest() }
    }

    val alwaysShowAddress: Boolean get() = DataStore.alwaysShowAddress

    fun getCurrentGroupFragment(): GroupFragment? {
        return try {
            adapter.groupList.getOrNull(groupPager.currentItem)?.id?.let { id ->
                (childFragmentManager.findFragmentByTag("f$id") as? GroupFragment) ?: adapter.groupFragments[id]
            }
        } catch (e: Exception) {
            Logs.e(e)
            null
        }
    }

    private fun onGroupPageSettled(position: Int) {
        val id = adapter.groupList.getOrNull(position)?.id ?: return
        adapter.selectedGroupIndex = position
        if (!select && DataStore.configurationStore.getLong(Key.PROFILE_GROUP, -1L) != id) {
            DataStore.selectedGroup = id
        }
        if (searchQueryText.isNotBlank()) onSearchQueryChanged(searchQueryText)
        cancelSelectedCardJump()
    }

    override fun onQueryTextChange(query: String): Boolean {
        onSearchQueryChanged(query)
        return false
    }

    override fun onQueryTextSubmit(query: String): Boolean = false

    @SuppressLint("DetachAndAttachSameFragment")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        groupActions.restoreState(savedInstanceState)
        savedInstanceState?.getLong(STATE_PENDING_GROUP)?.takeIf { it > 0L }?.let(groupSelection::request)
        requireActivity().lifecycle.addObserver(hostLifecycleObserver)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        groupActions.saveState(outState)
        groupSelection.pendingId?.let { outState.putLong(STATE_PENDING_GROUP, it) }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        if (!select) {
            toolbar.menu.clear()
            toolbar.inflateMenu(R.menu.add_profile_menu)
            toolbar.setOnMenuItemClickListener(this)
            updateDisplayMenuItems()
            topBar.attach(toolbar, object : TopBarController.Callbacks {
                override fun onOpenDrawer() {
                    (activity as? MainActivity)?.binding?.drawerLayout?.openDrawer(androidx.core.view.GravityCompat.START)
                }
                override fun onTitleClicked() = scrollToSelectedProfile()
                override fun onTitleLongClicked() = scrollToSelectedProfile(bottom = true)
                override fun onAddClicked(anchor: View) {
                    AppCompatPopupWindowHelper.show(toolbar.menu.findItem(R.id.action_add)?.subMenu,
                        anchor, { onMenuItemClick(it) })
                }
                override fun onMoreClicked(anchor: View) {
                    prepareConfigurationMenu(toolbar.menu)
                    AppCompatPopupWindowHelper.show(toolbar.menu.findItem(R.id.action_misc)?.subMenu,
                        anchor, { onMenuItemClick(it) }, { reserveLatencyTestRequest(it) },
                        { cancelLatencyTestReservation() })
                }
            })
        } else topBar.attachSelection(toolbar, titleRes)

        groupPager = view.findViewById(R.id.group_pager)
        tabLayout = view.findViewById(R.id.group_tab)
        groupPillMotion = GroupPillMotion(tabLayout)
        val groupHeader = view.findViewById<View>(R.id.group_header_overlay)
        fun updateGroupHeader() {
            val height = groupHeader.height
            val capsuleBottom = if (tabLayout.isGone) 0 else tabLayout.bottom
            if (groupHeaderHeight != height || groupCapsuleBottom != capsuleBottom) {
                groupHeaderHeight = height
                groupCapsuleBottom = capsuleBottom
                childFragmentManager.fragments.filterIsInstance<GroupFragment>().forEach {
                    it.applyGroupHeader(height, capsuleBottom)
                }
            }
        }
        groupHeader.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateGroupHeader() }
        tabLayout.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateGroupHeader() }
        adapter = GroupPagerAdapter()
        ProfileManager.addListener(adapter)
        GroupManager.addListener(adapter)
        groupPager.adapter = adapter
        groupPager.offscreenPageLimit = 1
        // Keep Mediator's pager/swipe callbacks. Its adapter observer removes and
        // re-adds every tab, which loses stable views and their in-flight fill.
        groupTabsMediator = TabLayoutMediator(tabLayout, groupPager, false) { tab, position ->
            bindGroupTab(tab, adapter.groupList[position])
        }.also { it.attach() }
        // Mediator observes pager changes; clicks are handled by GroupPageTransition.
        tabLayout.clearOnTabSelectedListeners()
        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                if (!restoringPager && tab.position != groupPager.currentItem) requestGroupPage(tab.position)
            }
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = onTabSelected(tab)
        })
        resetPageTransition()
        view.post { applyPendingGroupSelection() }
        if (!select) {
            (activity as? MainActivity)?.let { host ->
                nodeUndo = DurableUndoSnackbar(host, viewLifecycleOwner)
            }
            groupActions.bindUndo()
        }
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, searchBackCallback)
        DataStore.profileCacheStore.registerChangeListener(this)
        DataStore.configurationStore.registerChangeListener(this)
        // Main.immediate can resume inline. Publish and wire the adapter first.
        adapter.reload()
    }

    private fun bindGroupTab(tab: TabLayout.Tab, group: ProxyGroup) {
        val id = group.id
        GroupTabPill.bindTab(tab, group.displayName())
        tab.view.setOnClickListener { requestGroupPage(tab.position) }
        tabLongPressBindings.remove(tab.view)?.unbind()
        tabLongPressBindings[tab.view] = QuickLongPress(tab.view) { anchor ->
            val current = adapter.groupList.firstOrNull { it.id == id }
            if (isAdded && viewLifecycleOwnerLiveData.value != null && tab.position >= 0 && current != null) {
                showTabGroupMenu(anchor, current)
                true
            } else false
        }
        groupTabs[id] = tab
    }

    /** Update membership in place. A real reorder falls back to rebuilding the strip. */
    private fun syncGroupTabs(): Map<Long, TabLayout.Tab> {
        val ids = adapter.groupList.map { it.id }
        val wanted = ids.toHashSet()
        if (groupTabs.entries.sortedBy { it.value.position }.map { it.key }.filter { it in wanted } !=
            ids.filter { it in groupTabs }) {
            tabLongPressBindings.values.forEach { it.unbind() }
            tabLongPressBindings.clear()
            tabLayout.removeAllTabs()
            groupTabs.clear()
        } else {
            for (id in groupTabs.keys.filterNot { it in wanted }) {
                val tab = groupTabs.remove(id) ?: continue
                tabLongPressBindings.remove(tab.view)?.unbind()
                tabLayout.removeTab(tab)
            }
        }
        for ((index, group) in adapter.groupList.withIndex()) {
            val tab = groupTabs[group.id]
            if (tab == null) {
                val added = tabLayout.newTab()
                bindGroupTab(added, group)
                tabLayout.addTab(added, index, false)
            } else if (tab.text != group.displayName()) {
                GroupTabPill.bindTab(tab, group.displayName())
            }
        }
        return ids.associateWith { groupTabs.getValue(it) }
    }

    internal fun prepareConfigurationMenu(menu: Menu) {
        getCurrentGroupFragment()?.checkOrderMenu()
        LatencyTestMenuPolicy.apply(menu, DataStore.runningTest || pendingLatencyRequest != null)
        updateDisplayMenuItems()
    }

    private fun scrollToSelectedProfile(bottom: Boolean = false) {
        val fragment = getCurrentGroupFragment() ?: return
        val nodes = fragment.adapter ?: return
        val selectedProxy = selectedItem?.id ?: DataStore.selectedProxy
        cancelSelectedCardJump()
        val target = ConfigurationNavigation.cardDestination(nodes.configurationIdList, selectedProxy, bottom) ?: return
        selectedCardScroller = SelectedProfileScroller(fragment.configurationListView).also {
            it.scrollTo(target) { nodes.configurationIdList.toList() }
        }
    }


    private var selectedCardScroller: SelectedProfileScroller? = null
    internal fun cancelSelectedCardJump() {
        selectedCardScroller?.close()
        selectedCardScroller = null
    }
    fun requestGroupPage(position: Int) {
        if (restoringPager || groupSelection.pendingId != null) return
        groupPillMotion?.finish()
        adapter.groupList.getOrNull(position)?.let { pageTransition?.request(it.id) }
    }

    internal fun selectGroupWhenReady(id: Long) {
        if (id <= 0L) return
        groupPillMotion?.finish()
        // Record the request before writing the preference or letting a pager callback run.
        groupSelection.request(id)
        if (!select) DataStore.selectedGroup = id
        if (view != null) {
            resetPageTransition()
            if (!adapter.containsItem(id)) adapter.reload()
            applyPendingGroupSelection()
        }
    }

    private fun applyPendingGroupSelection() {
        val root = view ?: return
        if (restoringPager || pageTransition == null) return
        val position = groupSelection.pendingPosition(adapter.groupList.map { it.id })
        if (position < 0) return
        adapter.selectedGroupIndex = position
        groupPager.setCurrentItem(position, false)
        groupSelectionPreDraw?.removeListener()
        groupSelectionPreDraw = null
        if (isHidden) return
        // Center using post-layout bounds, including newly inserted tabs.
        groupSelectionPreDraw = root.doOnPreDraw {
            groupSelectionPreDraw = null
            val current = groupSelection.pendingPosition(adapter.groupList.map { it.id })
            if (current < 0) return@doOnPreDraw
            if (groupPager.currentItem != current || groupPager.isLayoutRequested || tabLayout.isLayoutRequested ||
                groupPager.scrollState != ViewPager2.SCROLL_STATE_IDLE
            ) {
                applyPendingGroupSelection()
                return@doOnPreDraw
            }
            val tab = tabLayout.getTabAt(current) ?: return@doOnPreDraw
            if (!tab.isSelected) tabLayout.selectTab(tab, false)
            tabLayout.setScrollPosition(current, 0f, true)
            tabLayout.settleSelection(current)
            val id = adapter.groupList[current].id
            if (groupSelection.complete(id)) onGroupPageSettled(current)
        }
        root.postInvalidateOnAnimation()
    }

    private fun resetPageTransition() {
        pageTransition?.let { groupPager.unregisterOnPageChangeCallback(it); it.close() }
        pageTransition = GroupPageTransition(groupPager, tabLayout,
            ids = { adapter.groupList.map { it.id } },
            ignoreAutomaticCallbacks = { restoringPager || groupSelection.pendingId != null || tabLayout.isViewportLocked },
            onDragStarted = { groupPillMotion?.finish() },
            onSettled = { position ->
                if (!restoringPager && groupSelection.acceptsPagerCallback(position, groupPager.currentItem)) {
                    onGroupPageSettled(position)
                }
            },
        ).also { groupPager.registerOnPageChangeCallback(it) }
    }

    override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {
        runOnMainDispatcher {
            if (key == Key.ALWAYS_SHOW_ADDRESS) {
                if (view != null) refreshCardDisplay()
            }
            // editingGroup
            if (store === DataStore.profileCacheStore && key == Key.PROFILE_GROUP) {
                if (view == null || groupSelection.pendingId != null) return@runOnMainDispatcher
                val targetId = DataStore.editingGroup
                if (targetId > 0 && targetId != DataStore.selectedGroup) {
                    groupPillMotion?.finish()
                    DataStore.selectedGroup = targetId
                    val targetIndex = adapter.groupList.indexOfFirst { it.id == targetId }
                    if (targetIndex >= 0) {
                        groupPager.setCurrentItem(targetIndex, false)
                    } else {
                        adapter.reload()
                    }
                }
            }
        }
    }

    override fun onDestroyView() {
        // Dismiss active test dialog to prevent WindowLeaked when view detaches.
        activeTestHandle?.let { handle ->
            runCatching { handle.dialog?.dismiss() }.onFailure { Logs.w(it) }
            handle.dialog = null
        }
        cancelSelectedCardJump()
        cancelLatencyTestReservation()
        activeLatencyDialog?.cancel?.invoke()
        activeLatencyDialog = null
        cardLatencyResults = null
        attachedLatencyCards.clear()
        latencyOverlay?.release()
        latencyOverlay = null
        topBar.detach()
        searchScope.detach()
        searchBackCallback.isEnabled = false
        searchQueryText = ""
        searchResultsAdapter = null
        groupSelectionPreDraw?.removeListener()
        groupSelectionPreDraw = null
        groupPillMotion?.finish()
        groupPillMotion = null
        groupTabs.clear()
        groupTabsMediator?.detach()
        groupTabsMediator = null
        if (::groupPager.isInitialized) pageTransition?.let { groupPager.unregisterOnPageChangeCallback(it); it.close() }
        pageTransition = null
        groupHeaderHeight = 0
        groupCapsuleBottom = 0
        if (::tabLayout.isInitialized) tabLayout.clearOnTabSelectedListeners()
        tabLongPressBindings.values.forEach { it.unbind() }
        tabLongPressBindings.clear()
        nodeUndo?.dismiss()
        nodeUndo = null
        groupActions.close()
        DataStore.profileCacheStore.unregisterChangeListener(this)
        DataStore.configurationStore.unregisterChangeListener(this)
        if (::adapter.isInitialized) {
            GroupManager.removeListener(adapter)
            ProfileManager.removeListener(adapter)
        }
        super.onDestroyView()
    }

    override fun onDestroy() {
        activity?.lifecycle?.removeObserver(hostLifecycleObserver)
        cancelAllTests()
        DataStore.profileCacheStore.unregisterChangeListener(this)
        DataStore.configurationStore.unregisterChangeListener(this)

        if (::adapter.isInitialized) {
            GroupManager.removeListener(adapter)
            ProfileManager.removeListener(adapter)
        }

        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        val currentHidden = DataStore.hideNodeAddress
        if (lastHideNodeAddress != currentHidden && ::adapter.isInitialized) {
            lastHideNodeAddress = currentHidden
            adapter.groupFragments.values.forEach { it.adapter?.notifyDataSetChanged() }
        }
        updateDisplayMenuItems()

        activeTestHandle?.restoreIfHidden()
        resumeActiveLatencyTest()
    }

    private fun updateDisplayMenuItems() {
        if (select || !isAdded) return
        toolbar.menu.findItem(R.id.action_always_show_address)?.isChecked = DataStore.alwaysShowAddress
    }

    private fun refreshCardDisplay() {
        updateDisplayMenuItems()
        if (::adapter.isInitialized) {
            adapter.groupFragments.values.forEach { it.adapter?.notifyDataSetChanged() }
        }
    }

    private fun onSearchQueryChanged(query: String) {
        searchQueryText = query
        val current = getCurrentGroupFragment()?.adapter
        if (searchResultsAdapter !== current) {
            searchResultsAdapter?.filter("", global = false)
            searchResultsAdapter = current
        }
        // Old rows are still on screen while the new query loads. They are not deletable results.
        searchScope.updateDeleteVisibility(false)
        current?.filter(query, global = searchScope.current == SearchScopeController.Scope.GLOBAL)
    }

    private fun onSearchResultsChanged(source: GroupFragment.ConfigurationAdapter) {
        if (getCurrentGroupFragment()?.adapter !== source) return
        searchScope.updateDeleteVisibility(
            !select && searchQueryText.isNotBlank() && source.hasCurrentSearchResult() &&
                source.configurationIdList.isNotEmpty(),
        )
    }

    private fun deleteCurrentSearchResults() {
        val query = topBar.searchField?.query?.toString().orEmpty()
        val page = getCurrentGroupFragment() ?: return
        val adapter = page.adapter ?: return
        if (query.isBlank() || !adapter.hasCurrentSearchResult()) return
        val scope = searchScope.current
        val ids = adapter.configurationIdList.toList()
        if (ids.isEmpty()) return
        val owner = viewLifecycleOwner
        owner.lifecycleScope.launch {
            val names = withContext(Dispatchers.IO) {
                val first = ids.take(10)
                val rows = ProfileManager.getProfiles(first).associateBy { it.id }
                first.mapNotNull { id -> rows[id]?.let { AddressRedactor.beanTitle(it.requireBean(), DataStore.hideNodeAddress) } }
            }
            if (page.adapter !== adapter || !adapter.hasCurrentSearchResult() || adapter.configurationIdList != ids) return@launch
            val message = resources.getQuantityString(R.plurals.configuration_cleanup_count, ids.size, ids.size) +
                "\n\n" + names.joinToString("\n") + if (ids.size > names.size) "\n…" else ""
            MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.confirm).setMessage(message)
                .setPositiveButton(R.string.yes) { _, _ ->
                    if (getCurrentGroupFragment() !== page || page.adapter !== adapter || !adapter.hasCurrentSearchResult() ||
                        searchScope.current != scope || topBar.searchField?.query?.toString() != query ||
                        adapter.configurationIdList != ids) return@setPositiveButton
                    page.deleteNodes(ids, global = scope == SearchScopeController.Scope.GLOBAL)
                }.setNegativeButton(R.string.no, null).show()
        }
    }

    private fun confirmCleanup(groupId: Long, duplicate: Boolean) {
        if (DataStore.runningTest || pendingLatencyRequest != null) return
        val owner = viewLifecycleOwner
        owner.lifecycleScope.launch {
            try {
                val preview = if (duplicate) ProfileManager.previewDuplicateCleanup(groupId, DataStore.hideNodeAddress)
                    else ProfileManager.previewUnavailableCleanup(groupId)
                if (preview.count == 0) {
                    snackbar(R.string.configuration_no_cleanup).show()
                    return@launch
                }
                val count = preview.count
                val message = buildString {
                    append(resources.getQuantityString(R.plurals.configuration_cleanup_count, count, count))
                    if (preview.names.isNotEmpty()) {
                        append("\n\n").append(preview.names.joinToString("\n"))
                        if (count > preview.names.size) append("\n…")
                    }
                }
                MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.confirm).setMessage(message)
                    .setPositiveButton(R.string.yes) { _, _ ->
                        if (owner !== viewLifecycleOwnerLiveData.value) return@setPositiveButton
                        owner.lifecycleScope.launch {
                            val token = DataStore.acquireTestToken()
                            if (token == 0) return@launch
                            try {
                                val batch = ProfileManager.applyCleanup(preview)
                                if (batch != null) nodeUndo?.show(batch) else snackbar(R.string.configuration_cleanup_changed).show()
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Logs.w(e)
                                snackbar(R.string.configuration_cleanup_changed).show()
                            } finally { DataStore.releaseTestToken(token) }
                        }
                    }.setNegativeButton(R.string.no, null).show()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.w(e)
                snackbar(R.string.configuration_cleanup_changed).show()
            }
        }
    }

    fun createSearchView(): SearchView = SearchView(requireContext()).apply {
        setOnQueryTextListener(this@ConfigurationFragment)
        searchScope.attach(this, { onSearchQueryChanged(query.toString()) }, { deleteCurrentSearchResults() })
    }
    fun clearSearchQuery() = onSearchQueryChanged("")
    fun showKeyboard(v: View) {
        v.post { (context?.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)
            ?.showSoftInput(v.findFocus() ?: v, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT) }
    }
    fun hideKeyboard() {
        (context?.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)
            ?.hideSoftInputFromWindow(view?.windowToken, 0)
    }
    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (hidden) {
            groupPillMotion?.finish()
            topBar.collapseSearch()
            topBar.dismissGroupPicker(immediate = true)
        } else {
            applyPendingGroupSelection()
            resumeActiveLatencyTest()
        }
    }

    override fun onKeyDown(ketCode: Int, event: KeyEvent): Boolean {
        val fragment = getCurrentGroupFragment()
        fragment?.configurationListView?.apply {
            if (!hasFocus()) requestFocus()
        }
        return super.onKeyDown(ketCode, event)
    }

    private fun readBoundedBytes(input: java.io.InputStream, maxBytes: Int): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw IllegalArgumentException("Import file exceeds size limit")
            }
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    private val importFile =
        registerForActivityResult(ActivityResultContracts.GetContent()) { file ->
            if (file != null) {
                val resolver = context?.contentResolver ?: return@registerForActivityResult
                runOnDefaultDispatcher {
                    try {
                        val fileName =
                            resolver.query(file, null, null, null, null)
                                ?.use { cursor ->
                                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                    if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
                                }
                        val proxies = mutableListOf<AbstractBean>()
                        val importedHosts = linkedMapOf<String, List<String>>()
                        var source: String? = null
                        suspend fun parseFile(text: String, name: String) {
                            val nodes = RawUpdater.parseRaw(text, name).orEmpty()
                            proxies.addAll(nodes)
                            importedHosts.putAll(io.nekohasekai.sagernet.group.GroupHosts.fromImportedFile(
                                text, nodes.mapNotNull { it.serverAddress },
                            ))
                        }
                        if (fileName != null && fileName.endsWith(".zip", ignoreCase = true)) {
                            // try parse wireguard zip (bounded against zip bombs)
                            val maxEntries = 256
                            val maxEntryBytes = 2 * 1024 * 1024
                            val maxTotalBytes = 16 * 1024 * 1024
                            val inputStream = resolver.openInputStream(file)
                                ?: throw java.io.IOException("Failed to open selected archive")
                            ZipInputStream(inputStream).use { zip ->
                                var entryCount = 0
                                var totalBytes = 0
                                while (true) {
                                    val entry = zip.nextEntry ?: break
                                    try {
                                        if (entry.isDirectory) continue
                                        entryCount++
                                        if (entryCount > maxEntries) {
                                            throw IllegalArgumentException("Zip archive contains too many entries")
                                        }
                                        val remaining = (maxTotalBytes - totalBytes).coerceAtMost(maxEntryBytes)
                                        val bytes = readBoundedBytes(zip, remaining)
                                        totalBytes += bytes.size
                                        val fileText = String(bytes, Charsets.UTF_8)
                                        parseFile(fileText, entry.name)
                                    } finally {
                                        zip.closeEntry()
                                    }
                                }
                            }
                        } else {
                            val inputStream = resolver.openInputStream(file)
                                ?: throw java.io.IOException("Failed to open selected file")
                            val fileText = inputStream.use {
                                readBoundedBytes(it, SubscriptionConfigFileStore.MAX_CONFIG_BYTES)
                                    .decodeToString(throwOnInvalidSequence = true)
                            }
                            source = fileText
                            parseFile(fileText, fileName.orEmpty())
                        }
                        if (proxies.isEmpty()) onMainDispatcher {
                            if (!isAdded) return@onMainDispatcher
                            snackbar(getString(R.string.no_proxies_found_in_file)).show()
                        } else import(proxies, importedHosts, source)
                    } catch (e: SubscriptionFoundException) {
                        onMainDispatcher {
                            (activity as? MainActivity)?.importSubscription(e.link.toUri())
                        }
                    } catch (e: Exception) {
                        Logs.w(e)
                        onMainDispatcher {
                            if (!isAdded) return@onMainDispatcher
                            snackbar(Protocols.sanitizeErrorMessage(e.readableMessage)).show()
                        }
                    }
                }
            }
        }

    suspend fun import(
        proxies: List<AbstractBean>, importedHosts: Map<String, List<String>> = emptyMap(), source: String? = null,
    ) {
        require(source == null || source.encodeToByteArray().size <= SubscriptionConfigFileStore.MAX_CONFIG_BYTES) {
            "Import source exceeds size limit"
        }
        val targetId = DataStore.selectedGroupForImport()
        val inserted = io.nekohasekai.sagernet.database.ProfileBulkImport.insert(targetId, proxies)
        if (source != null) {
            io.nekohasekai.sagernet.group.GroupDnsManagement.rememberImportedConfig(
                targetId, source, importedHosts, ownedProfileIds = inserted,
            )
        } else {
            io.nekohasekai.sagernet.group.GroupDnsManagement.rememberImportedHosts(targetId, importedHosts)
        }
        onMainDispatcher {
            selectGroupWhenReady(targetId)
            val ctx = context ?: return@onMainDispatcher
            if (!isAdded) return@onMainDispatcher
            snackbar(
                ctx.resources.getQuantityString(
                    R.plurals.added, proxies.size, proxies.size
                )
            ).show()
        }

    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_recover_deleted_nodes -> nodeUndo?.offerLatest(DeleteUndoScope.NODES)
            R.id.action_always_show_address -> {
                DataStore.alwaysShowAddress = !DataStore.alwaysShowAddress
                item.isChecked = DataStore.alwaysShowAddress
                refreshCardDisplay()
            }
            R.id.action_new_group -> (activity as? MainActivity)?.launchNewGroup()
            R.id.action_add_xhttp -> startActivity(Intent(requireContext(),
                moe.matsuri.nb4a.proxy.xhttp.XhttpSettingsActivity::class.java))

            R.id.action_scan_qr_code -> {
                startActivity(Intent(context, ScannerActivity::class.java))
            }

            R.id.action_import_clipboard -> {
                val text = SagerNet.getClipboardText()
                if (text.isBlank()) {
                    snackbar(getString(R.string.clipboard_empty)).show()
                } else runOnDefaultDispatcher {
                    try {
                        require(text.encodeToByteArray().size <= SubscriptionConfigFileStore.MAX_CONFIG_BYTES) {
                            "Clipboard source exceeds size limit"
                        }
                        val proxies = RawUpdater.parseRaw(text)
                        if (proxies.isNullOrEmpty()) onMainDispatcher {
                            if (!isAdded) return@onMainDispatcher
                            snackbar(getString(R.string.no_proxies_found_in_clipboard)).show()
                        } else import(proxies, source = text)
                    } catch (e: SubscriptionFoundException) {
                        onMainDispatcher {
                            (activity as? MainActivity)?.importSubscription(e.link.toUri())
                        }
                    } catch (e: Exception) {
                        Logs.w(e)

                        onMainDispatcher {
                            if (!isAdded) return@onMainDispatcher
                            snackbar(Protocols.sanitizeErrorMessage(e.readableMessage)).show()
                        }
                    }
                }
            }

            R.id.action_import_file -> {
                startFilesForResult(importFile, "*/*")
            }

            R.id.action_new_socks -> {
                startActivity(Intent(requireActivity(), SocksSettingsActivity::class.java))
            }

            R.id.action_new_http -> {
                startActivity(Intent(requireActivity(), HttpSettingsActivity::class.java))
            }

            R.id.action_new_ssr -> {
                startActivity(Intent(requireActivity(), ShadowsocksRSettingsActivity::class.java))
            }

            R.id.action_new_ss -> {
                startActivity(Intent(requireActivity(), ShadowsocksSettingsActivity::class.java))
            }

            R.id.action_new_vmess -> {
                startActivity(Intent(requireActivity(), VMessSettingsActivity::class.java))
            }

            R.id.action_new_vless -> {
                startActivity(Intent(requireActivity(), VMessSettingsActivity::class.java).apply {
                    putExtra("vless", true)
                })
            }

            R.id.action_new_trojan -> {
                startActivity(Intent(requireActivity(), TrojanSettingsActivity::class.java))
            }

            R.id.action_new_trojan_go -> {
                startActivity(Intent(requireActivity(), TrojanGoSettingsActivity::class.java))
            }

            R.id.action_new_mieru -> {
                startActivity(Intent(requireActivity(), MieruSettingsActivity::class.java))
            }

            R.id.action_new_naive -> {
                startActivity(Intent(requireActivity(), NaiveSettingsActivity::class.java))
            }

            R.id.action_new_hysteria -> {
                startActivity(Intent(requireActivity(), HysteriaSettingsActivity::class.java))
            }

            R.id.action_new_tuic -> {
                startActivity(Intent(requireActivity(), TuicSettingsActivity::class.java))
            }

            R.id.action_new_juicity -> {
                startActivity(Intent(requireActivity(), JuicitySettingsActivity::class.java))
            }

            R.id.action_new_masque -> {
                startActivity(Intent(requireActivity(), io.nekohasekai.sagernet.ui.profile.MASQUESettingsActivity::class.java))
            }

            R.id.action_new_ssh -> {
                startActivity(Intent(requireActivity(), SSHSettingsActivity::class.java))
            }

            R.id.action_new_wg -> {
                startActivity(Intent(requireActivity(), WireGuardSettingsActivity::class.java))
            }

            R.id.action_new_shadowtls -> {
                startActivity(Intent(requireActivity(), ShadowTLSSettingsActivity::class.java))
            }

            R.id.action_new_anytls -> {
                startActivity(Intent(requireActivity(), moe.matsuri.nb4a.proxy.anytls.AnyTLSSettingsActivity::class.java))
            }
            R.id.action_new_snell -> {
                startActivity(Intent(requireActivity(), moe.matsuri.nb4a.proxy.snell.SnellSettingsActivity::class.java))
            }

            R.id.action_new_config -> {
                startActivity(Intent(requireActivity(), ConfigSettingActivity::class.java))
            }

            R.id.action_new_chain -> {
                startActivity(Intent(requireActivity(), ChainSettingsActivity::class.java))
            }

            R.id.action_update_subscription -> {
                val group = DataStore.currentGroup()
                if (group.type != GroupType.SUBSCRIPTION) {
                    snackbar(R.string.group_not_subscription).show()
                    Logs.e("onMenuItemClick: Group(${group.displayName()}) is not subscription")
                } else {
                    runOnLifecycleDispatcher {
                        GroupUpdater.startUpdate(group, true)
                    }
                }
            }

            R.id.action_group_private_dns -> {
                PrivateDnsDialogHelper.showForCurrentGroup(this, groupId = adapter.groupList.getOrNull(groupPager.currentItem)?.id)
            }

            R.id.action_edit_subscription_config -> {
                openSubscriptionConfigFromMainMenu()
            }

            R.id.action_clear_traffic_statistics -> {
                runOnDefaultDispatcher {
                    val profiles = SagerDatabase.proxyDao.getByGroup(DataStore.currentGroupId())
                    val toClear = mutableListOf<ProxyEntity>()
                    if (profiles.isNotEmpty()) for (profile in profiles) {
                        if (profile.tx != 0L || profile.rx != 0L) {
                            profile.tx = 0
                            profile.rx = 0
                            toClear.add(profile)
                        }
                    }
                    if (toClear.isNotEmpty()) {
                        ProfileManager.updateProfile(toClear)
                    }
                }
            }

            R.id.action_connection_test_clear_results -> {
                val cleanupToken = DataStore.acquireTestToken()
                if (cleanupToken == 0) return true
                val cleanupGroup = adapter.groupList.getOrNull(groupPager.currentItem)?.id
                if (cleanupGroup == null) { DataStore.releaseTestToken(cleanupToken); return true }
                runOnDefaultDispatcher {
                    try {
                    val groupId = cleanupGroup
                    SagerDatabase.proxyDao.clearTestResults(groupId)
                    onMainDispatcher {
                        if (!isAdded || !::adapter.isInitialized) return@onMainDispatcher
                        adapter.groupFragments.values.forEach { fragment ->
                            fragment.adapter?.apply {
                                configurationList.values.forEach { profile ->
                                    if (profile.groupId == groupId) {
                                        profile.status = 0
                                        profile.ping = 0
                                        profile.error = null
                                    }
                                }
                                notifyDataSetChanged()
                            }
                        }
                    }
                    } finally { DataStore.releaseTestToken(cleanupToken) }
                }
            }

            R.id.action_connection_test_delete_unavailable, R.id.action_remove_duplicate -> {
                val groupId = adapter.groupList.getOrNull(groupPager.currentItem)?.id ?: return true
                confirmCleanup(groupId, item.itemId == R.id.action_remove_duplicate)
            }

            R.id.action_connection_tcp_ping, R.id.action_connection_url_test -> return true
            R.id.action_tcp_ping_all, R.id.action_tcp_ping_failed, R.id.action_tcp_ping_untested,
            R.id.action_url_test_all, R.id.action_url_test_failed, R.id.action_url_test_untested -> {
                startReservedLatencyTest(item)
            }
        }
        return true
    }

    private fun showTabGroupMenu(anchor: View, group: ProxyGroup) {
        val context = requireContext()

        fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

        fun themeColor(attr: Int): Int {
            val ta = context.obtainStyledAttributes(intArrayOf(attr))
            val c = ta.getColor(0, 0xFF888888.toInt())
            ta.recycle()
            return c
        }

        var popupRef: AnimatedPopupWindow? = null

        fun closeGroupMenu(action: () -> Unit) {
            val popup = popupRef
            if (popup == null || !popup.isShowing) {
                popup?.dismiss()
                action()
                return
            }
            // Start navigation immediately. Waiting for the popup exit animation here
            // made menu selection feel stuck before the pager could react.
            action()
            popup.dismiss()
        }

        fun menuItem(label: String, action: () -> Unit): TextView {
            val item = TextView(context)
            item.text = label
            item.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15f)
            item.setTextColor(themeColor(android.R.attr.textColorPrimary))
            val ripple = android.util.TypedValue()
            context.theme.resolveAttribute(
                android.R.attr.selectableItemBackground, ripple, true
            )
            item.background = androidx.core.content.ContextCompat.getDrawable(
                context, ripple.resourceId
            )
            item.setPadding(dp(16), dp(11), dp(16), dp(11))
            item.isClickable = true
            item.setOnClickListener {
                closeGroupMenu(action)
            }
            return item
        }

        // 操作 / 导出 / 清理之间的虚线（左右各留 16dp，不顶满）
        fun dashedDivider(): View {
            val view = object : View(context) {
                override fun onDraw(canvas: android.graphics.Canvas) {
                    super.onDraw(canvas)
                    val paint = android.graphics.Paint().apply {
                        isAntiAlias = true
                        color = 0x33888888
                        strokeWidth = dp(1).toFloat()
                        pathEffect = android.graphics.DashPathEffect(
                            floatArrayOf(dp(4).toFloat(), dp(3).toFloat()), 0f
                        )
                    }
                    val y = height / 2f
                    canvas.drawLine(
                        dp(16).toFloat(), y, (width - dp(16)).toFloat(), y, paint
                    )
                }
            }
            view.layoutParams = android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, dp(9)
            )
            return view
        }

        val column = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(4))
            background = io.nekohasekai.sagernet.widget.MenuAppearance.popupBackground(context)
        }

        val rows = arrayListOf<View>()
        fun addRow(build: () -> View) {
            val v = build()
            rows.add(v)
            column.addView(v)
        }
        addRow {
            menuItem(getString(R.string.configuration_edit_group)) {
                context.startActivity(
                    Intent(context, GroupSettingsActivity::class.java)
                        .putExtra(GroupSettingsActivity.EXTRA_GROUP_ID, group.id)
                )
            }
        }
        addRow {
            menuItem(getString(R.string.edit_config)) {
                startActivity(Intent(context, SubscriptionConfigActivity::class.java)
                    .putExtra(SubscriptionConfigActivity.EXTRA_GROUP_ID, group.id))
            }
        }
        addRow {
            menuItem(getString(R.string.jump_to_group)) {
                groupActions.openGroup(group.id)
            }
        }
        addRow { dashedDivider() }
        addRow {
            menuItem(getString(R.string.action_export_clipboard)) {
                groupActions.toClipboard(group.id)
            }
        }
        addRow {
            menuItem(getString(R.string.action_export_file)) {
                groupActions.toFile(group.id, group.displayName())
            }
        }
        addRow { dashedDivider() }
        addRow {
            menuItem(getString(R.string.configuration_clear_group)) {
                groupActions.clear(group)
            }
        }
        addRow {
            menuItem(getString(R.string.configuration_delete_group)) {
                MaterialAlertDialogBuilder(context).setTitle(R.string.confirm)
                    .setMessage(R.string.delete_group_prompt)
                    .setPositiveButton(R.string.yes) { _, _ -> groupActions.delete(group) }
                    .setNegativeButton(android.R.string.cancel, null).show()
            }
        }

        // 统一行宽 = 最宽行实测宽：面板宽度随内容收紧，右侧不再留白
        val spec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        var maxW = 0
        for (row in rows) {
            row.measure(spec, spec)
            maxW = maxOf(maxW, row.measuredWidth)
        }
        for (row in rows) {
            val lp = row.layoutParams as android.widget.LinearLayout.LayoutParams
            lp.width = maxW
            row.layoutParams = lp
        }

        val popup = AnimatedPopupWindow(
            column,
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
            true,
            anchor,
        ).apply {
            isOutsideTouchable = true
            elevation = dp(8).toFloat()
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0x00000000))
        }
        popupRef = popup
        popup.setOnDismissListener {
            if (popupRef === popup) popupRef = null
        }
        popup.showAsDropDown(anchor, 0, dp(4))
        io.nekohasekai.sagernet.widget.PopupEntrance.animate(column, popup.isAboveAnchor, anchor)

        // 面板超出屏幕右缘时整体左移（-1 = 宽高不变）
        val loc = IntArray(2)
        anchor.getLocationOnScreen(loc)
        val overflow = loc[0] + maxW + dp(8) - resources.displayMetrics.widthPixels
        if (overflow > 0) popup.update(anchor, -overflow, dp(4), -1, -1)
    }

    private var pendingLatencyRequest: LatencyTestRequest? = null
    private var pendingLatencyToken = 0
    private var latencyCleanupInProgress = false
    private fun latencyRequest(itemId: Int): LatencyTestRequest? {
        val target = adapter.groupList.getOrNull(groupPager.currentItem)?.id ?: return null
        val pair = when (itemId) {
            R.id.action_tcp_ping_all -> LatencyTestMethod.TCP to LatencyTestScope.ALL
            R.id.action_tcp_ping_failed -> LatencyTestMethod.TCP to LatencyTestScope.FAILED
            R.id.action_tcp_ping_untested -> LatencyTestMethod.TCP to LatencyTestScope.UNTESTED
            R.id.action_url_test_all -> LatencyTestMethod.URL to LatencyTestScope.ALL
            R.id.action_url_test_failed -> LatencyTestMethod.URL to LatencyTestScope.FAILED
            R.id.action_url_test_untested -> LatencyTestMethod.URL to LatencyTestScope.UNTESTED
            else -> return null
        }
        return LatencyTestRequest(target, pair.first, pair.second)
    }
    private fun reserveLatencyTestRequest(item: MenuItem): Boolean {
        if (LatencyTestMenuPolicy.isCleanup(item.itemId) &&
            (DataStore.runningTest || pendingLatencyRequest != null)) return false
        val request = latencyRequest(item.itemId) ?: return true
        if (pendingLatencyRequest != null || latencyCleanupInProgress) return false
        val token = DataStore.acquireTestToken()
        if (token == 0) return false
        pendingLatencyToken = token
        pendingLatencyRequest = request
        return true
    }
    private fun cancelLatencyTestReservation() {
        val token = pendingLatencyToken
        pendingLatencyRequest = null
        pendingLatencyToken = 0
        if (token != 0) DataStore.releaseTestToken(token)
    }
    private fun startReservedLatencyTest(item: MenuItem) {
        if (pendingLatencyRequest == null && !reserveLatencyTestRequest(item)) return
        val request = pendingLatencyRequest ?: return
        val token = pendingLatencyToken
        pendingLatencyRequest = null
        pendingLatencyToken = 0
        if (!DataStore.isTestTokenActive(token)) return
        when (request.method) {
            LatencyTestMethod.TCP -> pingTest(false, requested = request, preAcquiredToken = token)
            LatencyTestMethod.URL -> urlTest(requested = request, preAcquiredToken = token)
        }
    }
    private fun emptyLatencyMessage(scope: LatencyTestScope): Int = when (scope) {
        LatencyTestScope.ALL -> R.string.native_test_empty
        LatencyTestScope.FAILED -> R.string.native_no_failed
        LatencyTestScope.UNTESTED -> R.string.native_no_untested
    }
    /** One transaction and one reload, with no entity decoding or per-row list events. */
    private suspend fun persistLatencyResults(test: TestDialog, token: Int, groupId: Long) {
        if (test.results.isEmpty() || !DataStore.isTestTokenActive(token)) return
        val changed = withContext(Dispatchers.IO) {
            SagerDatabase.instance.runInTransaction(java.util.concurrent.Callable {
                val dao = SagerDatabase.proxyDao
                var rows = 0
                for (measured in test.results) {
                    if (!DataStore.isTestTokenActive(token)) throw SupersededLatencyResults()
                    rows += dao.updateLatency(measured.id, groupId, measured.status, measured.ping, measured.error)
                }
                if (!DataStore.isTestTokenActive(token)) throw SupersededLatencyResults()
                rows
            })
        }
        if (changed > 0 && DataStore.isTestTokenActive(token)) GroupManager.postReload(groupId)
    }

    private class SupersededLatencyResults : kotlinx.coroutines.CancellationException()

    // MainActivity still calls this on connect; topology refresh has been retired.
    fun onActiveNodeConnectedRefreshIp() = Unit

    /**
     * Cancels the active latency test, clears its notification, and invalidates its token.
     */
    private fun cancelAllTests() {
        val previous = activeTestHandle
        activeTestHandle = null
        previous?.cancel(dismissDialog = true)
        // Invalidate any stale token (even if a cancelled run stalled before finally) and release.
        DataStore.releaseTestToken(DataStore.forceTestToken())
    }

    /**
     * Opens the DoH Manager from the top-right toolbar menu.
     *
     * When the active tab is a subscription group, launches [PrivateDnsDialogHelper.showManagerForGroup]
     * directly with `autoInspectDns = true` so users land straight in subscription DoH detection/management.
     * When on a basic group (e.g. "My group") while subscription groups exist, lets the user either
     * configure manual DoH for the current group or jump straight into any subscription's DoH detector.
     */
    private fun openDohManagerFromMainMenu(targetGroupId: Long? = null) {
        val hostActivity = activity as? androidx.appcompat.app.AppCompatActivity ?: return
        if (targetGroupId != null && targetGroupId > 0L) {
            PrivateDnsDialogHelper.showManagerForGroup(
                activity = hostActivity,
                groupId = targetGroupId,
                autoInspectDns = true,
            )
            return
        }
        runOnDefaultDispatcher {
            val currentGroup = DataStore.currentGroup()
            if (currentGroup.type == GroupType.SUBSCRIPTION) {
                onMainDispatcher {
                    if (!isAdded || hostActivity.isFinishing || hostActivity.isDestroyed) return@onMainDispatcher
                    PrivateDnsDialogHelper.showManagerForGroup(
                        activity = hostActivity,
                        groupId = currentGroup.id,
                        autoInspectDns = true,
                    )
                }
                return@runOnDefaultDispatcher
            }
            val subscriptionGroups = SagerDatabase.groupDao.allGroups()
                .filter { it.type == GroupType.SUBSCRIPTION }
            onMainDispatcher {
                if (!isAdded || hostActivity.isFinishing || hostActivity.isDestroyed) return@onMainDispatcher
                if (subscriptionGroups.isEmpty()) {
                    PrivateDnsDialogHelper.showManagerForGroup(
                        activity = hostActivity,
                        groupId = currentGroup.id,
                        autoInspectDns = false,
                    )
                    return@onMainDispatcher
                }
                val targets = ArrayList<ProxyGroup>(subscriptionGroups.size + 1).apply {
                    add(currentGroup)
                    addAll(subscriptionGroups)
                }
                val labels = Array(targets.size) { index ->
                    val grp = targets[index]
                    if (index == 0) {
                        getString(R.string.doh_manager_current_group_item, grp.displayName())
                    } else {
                        getString(R.string.doh_manager_subscription_item, grp.displayName())
                    }
                }
                MaterialAlertDialogBuilder(hostActivity)
                    .setTitle(R.string.doh_manager_pick_target)
                    .setItems(labels) { _, which ->
                        val chosen = targets.getOrNull(which) ?: return@setItems
                        PrivateDnsDialogHelper.showManagerForGroup(
                            activity = hostActivity,
                            groupId = chosen.id,
                            autoInspectDns = chosen.type == GroupType.SUBSCRIPTION,
                        )
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .showWithDialogBackdrop()
            }
        }
    }

    private fun openSubscriptionConfigFromMainMenu() {
        runOnDefaultDispatcher {
            val currentGroup = DataStore.currentGroup()
            if (currentGroup.type == GroupType.SUBSCRIPTION) {
                onMainDispatcher {
                    if (!isAdded) return@onMainDispatcher
                    startActivity(
                        Intent(requireContext(), SubscriptionConfigActivity::class.java).apply {
                            putExtra(SubscriptionConfigActivity.EXTRA_GROUP_ID, currentGroup.id)
                        }
                    )
                }
                return@runOnDefaultDispatcher
            }
            val subscriptionGroups = SagerDatabase.groupDao.allGroups()
                .filter { it.type == GroupType.SUBSCRIPTION }
            onMainDispatcher {
                if (!isAdded) return@onMainDispatcher
                when {
                    subscriptionGroups.isEmpty() -> snackbar(R.string.group_not_subscription).show()
                    subscriptionGroups.size == 1 -> {
                        startActivity(
                            Intent(requireContext(), SubscriptionConfigActivity::class.java).apply {
                                putExtra(SubscriptionConfigActivity.EXTRA_GROUP_ID, subscriptionGroups.single().id)
                            }
                        )
                    }
                    else -> {
                        val names = subscriptionGroups.map { it.displayName() }.toTypedArray()
                        MaterialAlertDialogBuilder(requireContext())
                            .setTitle(R.string.subscription_config_view_edit)
                            .setItems(names) { _, which ->
                                val chosen = subscriptionGroups.getOrNull(which) ?: return@setItems
                                startActivity(
                                    Intent(requireContext(), SubscriptionConfigActivity::class.java).apply {
                                        putExtra(SubscriptionConfigActivity.EXTRA_GROUP_ID, chosen.id)
                                    }
                                )
                            }
                            .setNegativeButton(android.R.string.cancel, null)
                            .showWithDialogBackdrop()
                    }
                }
            }
        }
    }

    private var latencyOverlay: LatencyTestOverlay? = null
    private var activeLatencyDialog: TestDialog? = null
    // Owned by the main thread. Keep completed measurements available during the batch save.
    private var cardLatencyResults: CardLatencyResults<LatencyMeasurement>? = null
    private val attachedLatencyCards = mutableSetOf<GroupFragment.ConfigurationHolder>()

    private fun refreshCardLatency(fade: Boolean, settle: Boolean = false) {
        attachedLatencyCards.forEach { it.refreshLatency(fade = fade, settle = settle) }
    }

    private fun latencyOverlay(): LatencyTestOverlay? {
        val root = view ?: return null
        return latencyOverlay ?: LatencyTestOverlay(root) { activeLatencyDialog?.cancel?.invoke() }
            .also { latencyOverlay = it }
    }
    fun minimizeActiveLatencyTest() { activeLatencyDialog?.minimize?.invoke() }
    fun resumeActiveLatencyTest() {
        activeLatencyDialog?.let { test ->
            if (test.dialogStatus.compareAndSet(1, 0)) {
                test.notification?.updateNotification(0, 0, true)
                test.notification = null
                activeTestHandle?.notification = null
                activeTestHandle?.isHidden = false
                val progress = test.progress.snapshot()
                latencyOverlay()?.running(progress.finished, test.proxyN, progress.failed)
            }
        }
    }
    inner class TestDialog(private val testToken: Int) {
        lateinit var cancel: () -> Unit
        lateinit var minimize: () -> Unit
        val dialogStatus = AtomicInteger(0)
        @Volatile var notification: ConnectionTestNotification? = null
        internal val results = java.util.concurrent.ConcurrentLinkedQueue<LatencyMeasurement>()
        @Volatile var proxyN = 0
        private val main = android.os.Handler(android.os.Looper.getMainLooper())
        @Volatile private var cards: CardLatencyResults<LatencyMeasurement>? = null

        fun startCards(ids: Set<Long>) {
            if (view == null || activeLatencyDialog !== this || dialogStatus.get() == 2 ||
                !DataStore.isTestTokenActive(testToken)
            ) return
            val live = CardLatencyResults<LatencyMeasurement>(ids, { main.postDelayed(it, 16L) }, main::removeCallbacks) {
                if (activeLatencyDialog === this && dialogStatus.get() != 2 &&
                    DataStore.isTestTokenActive(testToken)
                ) refreshCardLatency(fade = true)
            }
            cards = live
            cardLatencyResults = live
            refreshCardLatency(fade = false)
        }

        fun stopCards(interrupted: Boolean) {
            val live = cards ?: return
            live.stop()
            if (cardLatencyResults === live) refreshCardLatency(fade = !interrupted, settle = interrupted)
        }

        fun releaseCards() {
            if (cardLatencyResults === cards) cardLatencyResults = null
            cards = null
        }

        internal val progress = LatencyProgress({ task, delay -> main.postDelayed(task, delay) }, main::removeCallbacks) { counts ->
            if (DataStore.isTestTokenActive(testToken) && activeLatencyDialog === this && dialogStatus.get() != 2) {
                notification?.updateNotification(counts.finished, proxyN, counts.finished >= proxyN)
                if (isAdded && view != null && dialogStatus.get() == 0)
                    latencyOverlay()?.running(counts.finished, proxyN, counts.failed)
            }
        }

        fun update(profile: ProxyEntity) {
            if (!DataStore.isTestTokenActive(testToken) || dialogStatus.get() == 2) return
            val measurement = LatencyMeasurement(profile.id, profile.status, profile.ping, profile.error)
            results.add(measurement)
            cards?.complete(measurement.id, measurement)
            progress.record(profile.status == 1)
        }
    }

    internal data class LatencyMeasurement(val id: Long, val status: Int, val ping: Int, val error: String?)

    private fun showLatencyResult(test: TestDialog, interrupted: Boolean) {
        test.progress.close()
        val counts = test.progress.snapshot()
        latencyOverlay()?.completed(counts.success, counts.failed, interrupted)
    }

    private suspend fun finishLatencyTest(test: TestDialog, handle: ActiveTestHandle, groupId: Long?) {
        val token = handle.token
        withContext(NonCancellable) {
            try {
                // Show the terminal state before the database and list refresh. The token
                // stays held until both are scheduled, so cleanup cannot race the save.
                withContext(Dispatchers.Main.immediate) {
                    test.stopCards(interrupted = test.dialogStatus.get() == 2 || !DataStore.isTestTokenActive(token))
                    if (DataStore.isTestTokenActive(token) && activeLatencyDialog === test &&
                        test.dialogStatus.get() != 2 && test.proxyN > 0 && view != null
                    ) showLatencyResult(test, interrupted = false)
                    test.progress.close()
                    test.dialogStatus.set(2)
                    if (activeLatencyDialog === test) activeLatencyDialog = null
                    if (activeTestHandle === handle) {
                        test.notification?.updateNotification(0, 0, true)
                        activeTestHandle = null
                    }
                    test.notification = null
                }
                if (groupId != null) persistLatencyResults(test, token, groupId)
            } catch (_: SupersededLatencyResults) {
                // Roll back if this generation was invalidated during the write.
            } catch (e: Exception) {
                Logs.w(e)
            } finally {
                withContext(Dispatchers.Main.immediate) {
                    test.releaseCards()
                    DataStore.releaseTestToken(token)
                }
            }
        }
    }

    @OptIn(DelicateCoroutinesApi::class)
    @Suppress("EXPERIMENTAL_API_USAGE")
    fun pingTest(icmpPing: Boolean, force: Boolean = false, requested: LatencyTestRequest? = null, preAcquiredToken: Int = 0) {
        if (!isAdded) {
            if (preAcquiredToken != 0) DataStore.releaseTestToken(preAcquiredToken)
            return
        }
        val request = requested ?: LatencyTestRequest(DataStore.currentGroupId(),
            LatencyTestMethod.TCP, LatencyTestScope.ALL)
        val testToken = if (preAcquiredToken != 0) preAcquiredToken else DataStore.acquireTestToken()
        if (testToken == 0) return
        val group = SagerDatabase.groupDao.getById(request.groupId)
        if (group == null) { DataStore.releaseTestToken(testToken); return }

        val test = TestDialog(testToken)
        activeLatencyDialog = test
        latencyOverlay()?.running(0, 0, 0)
        val tcpTest = TcpLatencyTest(group.effectiveNodeDnsList(), group.requiresNodeDnsAdoption(), DataStore.connectionTestTimeoutMs)
        val concurrency = DataStore.connectionTestConcurrent

        var mainJob: Job? = null
        val handle = ActiveTestHandle(token = testToken, dialog = null) {
            test.dialogStatus.set(2)
            test.progress.close()
            test.stopCards(interrupted = true)
            mainJob?.cancel()
        }
        activeTestHandle = handle

        test.cancel = {
            showLatencyResult(test, interrupted = true)
            handle.cancel(dismissDialog = true)
        }
        test.minimize = {
            if (isAdded && DataStore.isTestTokenActive(testToken) && test.dialogStatus.compareAndSet(0, 1)) {
                val notif = ConnectionTestNotification(
                    requireContext(),
                    "[${group.displayName()}] ${getString(R.string.connection_test)}"
                )
                test.notification = notif
                handle.notification = notif
                handle.isHidden = true

            }
        }

        mainJob = kotlinx.coroutines.GlobalScope.launch(
            Dispatchers.Default + kotlinx.coroutines.CoroutineExceptionHandler { _, error -> Logs.w(error) },
            start = kotlinx.coroutines.CoroutineStart.ATOMIC,
        ) {
            try {
                val profilesList = LatencyTestSelector.select(SagerDatabase.proxyDao.getByGroup(request.groupId), request) {
                    if (icmpPing) {
                        it.requireBean().canICMPing()
                    } else {
                        it.requireBean().canTCPing()
                    }
                }
                test.proxyN = profilesList.size
                if (profilesList.isEmpty()) {
                    onMainDispatcher {
                        if (isAdded && DataStore.isTestTokenActive(testToken)) latencyOverlay()?.empty(getString(emptyLatencyMessage(request.scope)))
                    }
                    return@launch
                }
                val cardIds = profilesList.mapTo(HashSet(profilesList.size)) { it.id }
                onMainDispatcher {
                    if (isAdded && DataStore.isTestTokenActive(testToken)) {
                        test.startCards(cardIds)
                        latencyOverlay()?.running(0, profilesList.size, 0)
                    }
                }
                LatencyBatch.run(profilesList, concurrency, { DataStore.isTestTokenActive(testToken) }) { profile ->
                    try {
                        if (icmpPing) return@run // ICMP is disabled in favor of TCP/URL tests.
                        val bean = profile.requireBean()
                        profile.ping = tcpTest.doTest(bean.serverAddress.orEmpty(), bean.serverPort!!)
                        profile.status = 1
                        profile.error = ""
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: TcpLatencyTest.NameNotResolved) {
                        profile.status = 2
                        profile.error = app.getString(R.string.connection_test_domain_not_found)
                    } catch (e: Exception) {
                        val message = Protocols.sanitizeErrorMessage(e.readableMessage)
                        profile.status = 2
                        profile.error = when {
                            e is SocketTimeoutException -> "timeout"
                            message.contains("ECONNREFUSED") -> app.getString(R.string.connection_test_refused)
                            message.contains("ENETUNREACH") -> app.getString(R.string.connection_test_unreachable)
                            else -> {
                                profile.status = 3
                                message
                            }
                        }
                    }
                    test.update(profile)
                }
            } finally {
                finishLatencyTest(test, handle, group.id)
            }
        }
    }

    @OptIn(DelicateCoroutinesApi::class)
    fun urlTest(force: Boolean = false, requested: LatencyTestRequest? = null, preAcquiredToken: Int = 0) {
        if (!isAdded) {
            if (preAcquiredToken != 0) DataStore.releaseTestToken(preAcquiredToken)
            return
        }
        val testToken = if (preAcquiredToken != 0) preAcquiredToken else DataStore.acquireTestToken()
        if (testToken == 0) return

        val test = TestDialog(testToken)
        activeLatencyDialog = test
        latencyOverlay()?.running(0, 0, 0)
        val visibleGroup = if (::adapter.isInitialized) adapter.groupList.getOrNull(groupPager.currentItem) else null
        val notificationTitle = getString(R.string.connection_test).let { title ->
            visibleGroup?.takeIf { requested == null || it.id == requested.groupId }
                ?.let { "[${it.displayName()}] $title" } ?: title
        }

        var mainJob: Job? = null
        val handle = ActiveTestHandle(token = testToken, dialog = null) {
            test.dialogStatus.set(2)
            test.progress.close()
            test.stopCards(interrupted = true)
            mainJob?.cancel()
        }
        activeTestHandle = handle

        test.cancel = {
            showLatencyResult(test, interrupted = true)
            handle.cancel(dismissDialog = true)
        }
        test.minimize = {
            if (isAdded && DataStore.isTestTokenActive(testToken) && test.dialogStatus.compareAndSet(0, 1)) {
                val notif = ConnectionTestNotification(
                    requireContext(),
                    notificationTitle
                )
                test.notification = notif
                handle.notification = notif
                handle.isHidden = true

            }
        }

        mainJob = kotlinx.coroutines.GlobalScope.launch(
            Dispatchers.Default + kotlinx.coroutines.CoroutineExceptionHandler { _, error -> Logs.w(error) },
            start = kotlinx.coroutines.CoroutineStart.ATOMIC,
        ) {
            var groupId: Long? = null
            try {
                val request = requested ?: withContext(Dispatchers.IO) {
                    LatencyTestRequest(DataStore.currentGroupId(), LatencyTestMethod.URL, LatencyTestScope.ALL)
                }
                groupId = request.groupId
                val profilesList = LatencyTestSelector.select(SagerDatabase.proxyDao.getByGroup(request.groupId), request) { true }
                test.proxyN = profilesList.size
                if (profilesList.isEmpty()) {
                    onMainDispatcher {
                        if (isAdded && DataStore.isTestTokenActive(testToken)) latencyOverlay()?.empty(getString(emptyLatencyMessage(request.scope)))
                    }
                    return@launch
                }
                val cardIds = profilesList.mapTo(HashSet(profilesList.size)) { it.id }
                onMainDispatcher {
                    if (isAdded && DataStore.isTestTokenActive(testToken)) {
                        test.startCards(cardIds)
                        latencyOverlay()?.running(0, profilesList.size, 0)
                    }
                }
                val (urlTest, concurrency) = withContext(Dispatchers.IO) { UrlTest() to DataStore.connectionTestConcurrent }
                LatencyBatch.run(profilesList, concurrency, { DataStore.isTestTokenActive(testToken) }) { profile ->
                    try {
                        profile.ping = urlTest.doTest(profile)
                        profile.status = 1
                        profile.error = ""
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        profile.status = 3
                        profile.error = Protocols.sanitizeErrorMessage(e.readableMessage)
                    }
                    test.update(profile)
                }
            } finally {
                finishLatencyTest(test, handle, groupId)
            }
        }
    }

    private companion object {
        const val STATE_PENDING_GROUP = "pending_configuration_group"
    }

    inner class GroupPagerAdapter : FragmentStateAdapter(this),
        ProfileManager.Listener,
        GroupManager.Listener {

        var selectedGroupIndex = 0
        var groupList: ArrayList<ProxyGroup> = ArrayList()
        var groupFragments: HashMap<Long, GroupFragment> = HashMap()

        private var reloadJob: Job? = null
        // Restore and ordinary insertion both add IDs, so keep the restore cause.
        private val restoredGroups = mutableSetOf<Long>()
        private val recentlyRemovedGroups = LinkedHashSet<Long>()

        fun reload() {
            val owner = viewLifecycleOwnerLiveData.value ?: return
            reloadJob?.cancel()
            reloadJob = owner.lifecycleScope.launch {
                val newGroupList = withContext(Dispatchers.IO) {
                    var groups = ArrayList(SagerDatabase.groupDao.allGroups())
                    if (groups.isEmpty()) {
                        SagerDatabase.groupDao.createGroup(ProxyGroup(ungrouped = true))
                        groups = ArrayList(SagerDatabase.groupDao.allGroups())
                    }
                    if (groups.size > 1) {
                        groups.firstOrNull { it.ungrouped }?.let {
                            if (SagerDatabase.proxyDao.countByGroup(it.id) == 0L) groups.remove(it)
                        }
                    }
                    groups
                }
                if (viewLifecycleOwnerLiveData.value !== owner || adapter !== this@GroupPagerAdapter) return@launch

                val ids = newGroupList.map { it.id }
                val oldIds = groupList.map { it.id }
                // A generic reload can observe a committed deletion before its callback.
                val visibleIds = ids.toHashSet()
                val removed = groupList.filter { !it.ungrouped && it.id !in visibleIds }.map { it.id }
                // An unrelated reload can also be the first to observe a restored ID.
                val restored = ids.any { it !in oldIds && (it in restoredGroups || it in recentlyRemovedGroups) }
                restoredGroups.clear()
                recentlyRemovedGroups.removeAll(visibleIds)
                recentlyRemovedGroups.addAll(removed)
                while (recentlyRemovedGroups.size > 64) recentlyRemovedGroups.remove(recentlyRemovedGroups.first())
                if (removed.isNotEmpty() || restored) {
                    val current = groupSelection.pendingId ?: oldIds.getOrNull(groupPager.currentItem)
                    val selectedWasRemoved = current != null && current in removed
                    val keepId = if (current != null && selectedWasRemoved) {
                        groupAfterRemoval(oldIds.filter { it == current || it in ids }, current, current)
                    } else current
                    applyGroupMutation(newGroupList, keepId, selectedWasRemoved)
                    return@launch
                }

                // Profile-only refreshes must not interrupt a running strip animation.
                if (oldIds == ids && groupSelection.pendingId == null) {
                    groupList = newGroupList
                    syncGroupTabs()
                    return@launch
                }
                groupPillMotion?.finish()
                // Resolve against the arriving list using the latest selection, not a stale DB snapshot.
                val preferred = selectedItem?.groupId ?: DataStore.configurationStore.getLong(Key.PROFILE_GROUP, -1L)
                groupSelection.restore(ids, preferred)
                restoringPager = true
                try {
                    resetPageTransition()
                    selectedGroupIndex = groupSelection.pendingPosition(ids)
                    replaceGroups(newGroupList)
                } finally {
                    restoringPager = false
                }
                applyPendingGroupSelection()
            }
        }

        private fun replaceGroups(groups: ArrayList<ProxyGroup>): Map<Long, TabLayout.Tab> {
            groupList = groups
            val ids = groups.mapTo(HashSet()) { it.id }
            groupFragments.keys.retainAll(ids)
            val tabs = syncGroupTabs()
            notifyDataSetChanged()
            tabLayout.isGone = groups.isEmpty()
            toolbar.elevation = 0F
            return tabs
        }

        private fun applyGroupMutation(groups: ArrayList<ProxyGroup>, keepId: Long?, revealSelection: Boolean) {
            val ids = groups.map { it.id }
            val selectedId = keepId?.takeIf(ids::contains) ?: ids.firstOrNull()
            val position = ids.indexOf(selectedId)
            val before = groupTabs.entries.sortedBy { it.value.position }.associate { it.key to it.value }
            groupSelectionPreDraw?.removeListener()
            groupSelectionPreDraw = null
            restoringPager = true
            try {
                resetPageTransition()
                selectedGroupIndex = position
                val align = {
                    if (position >= 0) {
                        if (groupPager.currentItem != position) groupPager.setCurrentItem(position, false)
                        val tab = tabLayout.getTabAt(position)
                        if (tab?.isSelected == false) tabLayout.selectTab(tab, false)
                        for ((id, item) in groupTabs) item.view.isSelected = id == selectedId
                    }
                }
                val motion = groupPillMotion
                if (motion != null && !isHidden && tabLayout.isShown && tabLayout.isLaidOut && before.isNotEmpty()) {
                    motion.change(before, ids, selectedId, revealSelection, { replaceGroups(groups) }, align)
                } else {
                    motion?.finish()
                    replaceGroups(groups)
                    align()
                    tabLayout.settleSelection(position)
                }
                if (selectedId != null) {
                    groupSelection.pendingId?.let(groupSelection::complete)
                    onGroupPageSettled(position)
                }
            } finally {
                restoringPager = false
            }
        }

        override fun getItemCount(): Int {
            return groupList.size
        }

        override fun createFragment(position: Int): Fragment {
            return GroupFragment().apply {
                proxyGroup = groupList[position]
                groupFragments[proxyGroup.id] = this
                if (position == selectedGroupIndex) {
                    selected = true
                }
            }
        }

        override fun getItemId(position: Int): Long {
            return groupList[position].id
        }

        override fun containsItem(itemId: Long): Boolean {
            return groupList.any { it.id == itemId }
        }

        override suspend fun groupAdd(group: ProxyGroup) {
            onMainDispatcher { if (view != null && adapter === this@GroupPagerAdapter) reload() }
        }

        override suspend fun groupRestored(group: ProxyGroup) {
            onMainDispatcher {
                if (view == null || adapter !== this@GroupPagerAdapter) return@onMainDispatcher
                restoredGroups.add(group.id)
                reload()
            }
        }

        override suspend fun groupRemoved(groupId: Long) {
            onMainDispatcher {
                if (view == null || adapter !== this@GroupPagerAdapter) return@onMainDispatcher
                reload()
            }
        }

        override suspend fun groupUpdated(group: ProxyGroup) {
            tabLayout.post {
                if (view == null || adapter !== this@GroupPagerAdapter) return@post
                val index = groupList.indexOfFirst { it.id == group.id }
                if (index < 0) return@post
                val orderChanged = groupList[index].userOrder != group.userOrder
                groupList[index] = group
                if (orderChanged) reload() else {
                    groupTabs[group.id]?.let { GroupTabPill.bindTab(it, group.displayName()) }
                }
            }
        }

        override suspend fun groupUpdated(groupId: Long) {
            tabLayout.post {
                if (view != null && adapter === this@GroupPagerAdapter && !containsItem(groupId)) reload()
            }
        }

        override suspend fun onAdd(profile: ProxyEntity) {
            onMainDispatcher {
                if (view == null || adapter !== this@GroupPagerAdapter || containsItem(profile.groupId)) return@onMainDispatcher
                if (!select && groupSelection.pendingId == null) DataStore.selectedGroup = profile.groupId
                reload()
            }
        }

        override suspend fun onUpdated(data: TrafficData) = Unit

        override suspend fun onUpdated(profile: ProxyEntity, noTraffic: Boolean) = Unit

        override suspend fun onRemoved(groupId: Long, profileId: Long) {
            val ungrouped = onMainDispatcher { groupList.any { it.id == groupId && it.ungrouped } }
            if (ungrouped && SagerDatabase.proxyDao.countByGroup(groupId) == 0L) onMainDispatcher {
                if (view != null && adapter === this@GroupPagerAdapter) reload()
            }
        }
    }

    class GroupFragment : Fragment() {

        lateinit var proxyGroup: ProxyGroup
        var selected = false

        override fun onCreateView(
            inflater: LayoutInflater,
            container: ViewGroup?,
            savedInstanceState: Bundle?,
        ): View {
            return LayoutProfileListBinding.inflate(inflater).root
        }

        var adapter: ConfigurationAdapter? = null

        override fun onSaveInstanceState(outState: Bundle) {
            super.onSaveInstanceState(outState)

            if (::proxyGroup.isInitialized) {
                outState.putParcelable("proxyGroup", proxyGroup)
            }
        }

        override fun onViewStateRestored(savedInstanceState: Bundle?) {
            super.onViewStateRestored(savedInstanceState)

            savedInstanceState?.getParcelable<ProxyGroup>("proxyGroup")?.also {
                proxyGroup = it
                onViewCreated(requireView(), null)
            }
        }

        private val isEnabled: Boolean
            get() {
                return DataStore.serviceState.let { it.canStop || it == BaseService.State.Stopped }
            }

        lateinit var layoutManager: LinearLayoutManager
        lateinit var configurationListView: RecyclerView

        val select by lazy {
            try {
                (parentFragment as ConfigurationFragment).select
            } catch (e: Exception) {
                Logs.e(e)
                false
            }
        }
        val selectedItem by lazy {
            try {
                (parentFragment as ConfigurationFragment).selectedItem
            } catch (e: Exception) {
                Logs.e(e)
                null
            }
        }

        override fun onResume() {
            super.onResume()

            if (!::configurationListView.isInitialized) {
                onViewCreated(requireView(), null)
            }
            checkOrderMenu()
            configurationListView.requestFocus()
        }

        fun applyLayoutMode() {
            if (!::configurationListView.isInitialized) return
            val mode = DataStore.profileLayoutMode
            layoutManager = if (mode == 1) {
                GridLayoutManager(context, 2)
            } else {
                FixedLinearLayoutManager(configurationListView)
            }
            configurationListView.layoutManager = layoutManager
            adapter?.notifyDataSetChanged()
        }

        private var baseCardTopPadding = 0

        fun applyGroupHeader(height: Int, capsuleBottom: Int) {
            if (!::configurationListView.isInitialized) return
            val list = configurationListView
            list.setPaddingRelative(list.paddingStart, baseCardTopPadding + height, list.paddingEnd, list.paddingBottom)
            (list as ConfigurationNodeList).setGroupCapsuleBottom(capsuleBottom)
        }

        fun checkOrderMenu() {
            if (select) return

            val pf = requireParentFragment() as? ToolbarFragment ?: return
            val menu = pf.toolbar.menu
            val origin = menu.findItem(R.id.action_order_origin)
            val byName = menu.findItem(R.id.action_order_by_name)
            val byDelay = menu.findItem(R.id.action_order_by_delay)
            when (proxyGroup.order) {
                GroupOrder.BY_NAME -> {
                    byName?.isChecked = true
                }

                GroupOrder.BY_DELAY -> {
                    byDelay?.isChecked = true
                }

                else -> origin?.isChecked = true
            }

            val layoutSingle = menu.findItem(R.id.action_layout_single)
            val layoutDouble = menu.findItem(R.id.action_layout_double)
            if (DataStore.profileLayoutMode == 1) {
                layoutDouble?.isChecked = true
            } else {
                layoutSingle?.isChecked = true
            }

            fun updateTo(order: Int) {
                if (proxyGroup.order == order) return
                runOnDefaultDispatcher {
                    proxyGroup.order = order
                    GroupManager.updateGroup(proxyGroup)
                }
            }

            fun updateLayout(mode: Int) {
                if (DataStore.profileLayoutMode == mode) return
                DataStore.profileLayoutMode = mode
                // Apply to all active group fragments in parent
                (parentFragment as? ConfigurationFragment)?.childFragmentManager?.fragments?.forEach { frag ->
                    (frag as? GroupFragment)?.applyLayoutMode()
                }
            }

            origin?.setOnMenuItemClickListener {
                it.isChecked = true
                updateTo(GroupOrder.ORIGIN)
                true
            }
            byName?.setOnMenuItemClickListener {
                it.isChecked = true
                updateTo(GroupOrder.BY_NAME)
                true
            }
            byDelay?.setOnMenuItemClickListener {
                it.isChecked = true
                updateTo(GroupOrder.BY_DELAY)
                true
            }
            layoutSingle?.setOnMenuItemClickListener {
                it.isChecked = true
                updateLayout(0)
                true
            }
            layoutDouble?.setOnMenuItemClickListener {
                it.isChecked = true
                updateLayout(1)
                true
            }
        }

        override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
            if (!::proxyGroup.isInitialized) return

            adapter?.let {
                ProfileManager.removeListener(it)
                GroupManager.removeListener(it)
            }
            configurationListView = view.findViewById(R.id.configuration_list)
            val list = configurationListView
            val overlayClearance = resources.getDimensionPixelSize(R.dimen.vpn_bar_scroll_clearance)
            val baseBottomPadding = if (activity is MainActivity && !select) overlayClearance else 0
            // Drawing through the padding lets cards scroll under the pill and clear it at the end.
            ViewCompat.setOnApplyWindowInsetsListener(list) { _, insets ->
                list.updatePadding(bottom = baseBottomPadding + insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom)
                insets
            }
            list.updatePadding(bottom = baseBottomPadding + (ViewCompat.getRootWindowInsets(list)
                ?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0))
            ViewCompat.requestApplyInsets(list)
            baseCardTopPadding = resources.getDimensionPixelSize(R.dimen.configuration_card_top_padding)
            val parent = parentFragment as? ConfigurationFragment
            applyGroupHeader(parent?.groupHeaderHeight ?: 0, parent?.groupCapsuleBottom ?: 0)
            applyLayoutMode()
            adapter = ConfigurationAdapter()
            ProfileManager.addListener(adapter!!)
            GroupManager.addListener(adapter!!)
            configurationListView.adapter = adapter
            configurationListView.setItemViewCacheSize(20)
            adapter?.reloadProfiles()

            if (!select) {
                ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
                    // GridLayoutManager reports cross-column targets through LEFT/RIGHT.
                    // Include all four axes so onMove can apply the same stable-id reorder
                    // transaction for same-column, cross-column, and cross-row drags.
                    ItemTouchHelper.UP or ItemTouchHelper.DOWN or
                        ItemTouchHelper.START or ItemTouchHelper.END, 0
                ) {
                    override fun interpolateOutOfBoundsScroll(
                        recyclerView: RecyclerView,
                        viewSize: Int,
                        viewSizeOutOfBounds: Int,
                        totalSize: Int,
                        msSinceStartScroll: Long,
                    ): Int = GroupDragScroll.pixels(recyclerView, viewSizeOutOfBounds)

                    override fun getSwipeDirs(
                        recyclerView: RecyclerView,
                        viewHolder: RecyclerView.ViewHolder,
                    ): Int {
                        return 0
                    }

                    override fun getDragDirs(
                        recyclerView: RecyclerView,
                        viewHolder: RecyclerView.ViewHolder,
                    ) = if (isEnabled && (parentFragment as? ConfigurationFragment)?.searchQueryText.isNullOrBlank())
                        super.getDragDirs(recyclerView, viewHolder) else 0

                    override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                    }

                    override fun onMove(
                        recyclerView: RecyclerView,
                        viewHolder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder,
                    ): Boolean {
                        adapter?.move(
                            viewHolder.bindingAdapterPosition, target.bindingAdapterPosition
                        )
                        return true
                    }

                    override fun clearView(
                        recyclerView: RecyclerView,
                        viewHolder: RecyclerView.ViewHolder,
                    ) {
                        super.clearView(recyclerView, viewHolder)
                        adapter?.commitMove()
                    }
                }).attachToRecyclerView(configurationListView)

            }

        }

        override fun onDestroyView() {
            adapter?.cancelSearch()
            adapter?.let {
                ProfileManager.removeListener(it)
                GroupManager.removeListener(it)
            }
            (parentFragment as? ConfigurationFragment)?.let { host ->
                if (host.view != null && ::proxyGroup.isInitialized && host.adapter.groupFragments[proxyGroup.id] === this) {
                    host.adapter.groupFragments.remove(proxyGroup.id)
                }
            }
            if (::configurationListView.isInitialized) configurationListView.adapter = null
            adapter = null
            super.onDestroyView()
        }

        override fun onDestroy() {
            adapter?.let {
                ProfileManager.removeListener(it)
                GroupManager.removeListener(it)
            }

            super.onDestroy()

        }

        inner class ConfigurationAdapter : RecyclerView.Adapter<ConfigurationHolder>(),
            ProfileManager.Listener,
            GroupManager.Listener {

            init {
                setHasStableIds(true)
            }

            var configurationIdList: MutableList<Long> = mutableListOf()
            val configurationList = object : LinkedHashMap<Long, ProxyEntity>(256, .75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ProxyEntity>?) = size > 256
            }
            private val pendingLoads = mutableMapOf<Int, Job>()
            private val boundPageSize = 48

            fun isPageReady() = appliedSearch != null

            private fun loadCards(position: Int) {
                val start = position / boundPageSize * boundPageSize
                val end = minOf(start + boundPageSize, configurationIdList.size)
                if (position !in configurationIdList.indices || start in pendingLoads) return
                val pageIds = configurationIdList.subList(start, end).toList()
                if (pageIds.all { it in configurationList }) return
                val owner = viewLifecycleOwnerLiveData.value ?: return
                pendingLoads[start] = owner.lifecycleScope.launch {
                    try {
                        val rows = withContext(Dispatchers.IO) { ProfileManager.getProfiles(pageIds) }
                        if (end > configurationIdList.size || configurationIdList.subList(start, end) != pageIds) return@launch
                        for (row in rows) if (row.id !in configurationList) configurationList[row.id] = row
                        // Rebind only visible holders that were actually waiting for the page.
                        for (index in start until end) {
                            val holder = configurationListView.findViewHolderForAdapterPosition(index) as? ConfigurationHolder
                            if (holder?.isWaiting == true) notifyItemChanged(index)
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logs.w(e)
                    } finally {
                        if (pendingLoads[start] === coroutineContext[Job]) pendingLoads.remove(start)
                    }
                }
            }

            override fun onCreateViewHolder(
                parent: ViewGroup,
                viewType: Int,
            ): ConfigurationHolder {
                return ConfigurationHolder(
                    LayoutInflater.from(parent.context)
                        .inflate(R.layout.layout_profile, parent, false)
                )
            }

            override fun getItemId(position: Int): Long {
                return configurationIdList[position]
            }

            override fun onBindViewHolder(holder: ConfigurationHolder, position: Int) {
                val item = holder.itemView
                val margins = item.layoutParams as RecyclerView.LayoutParams
                val verticalMargin = item.resources.getDimensionPixelSize(
                    // Keep the grid row gap identical to the single-column card gap.
                    // layout_profile.xml still supplies the shared horizontal inset.
                    R.dimen.rule_card_vertical_margin,
                )
                if (margins.topMargin != verticalMargin || margins.bottomMargin != verticalMargin) {
                    margins.topMargin = verticalMargin
                    margins.bottomMargin = verticalMargin
                    item.layoutParams = margins
                }
                val row = configurationList[configurationIdList[position]]
                if (row == null) {
                    holder.waitForProfile()
                    loadCards(position)
                } else holder.bind(row)
                if (position % boundPageSize >= boundPageSize - 8) loadCards(position + 8)
                if (position % boundPageSize < 8 && position >= boundPageSize) loadCards(position - 8)
            }

            override fun onViewAttachedToWindow(holder: ConfigurationHolder) {
                (parentFragment as? ConfigurationFragment)?.attachedLatencyCards?.add(holder)
                holder.attachLatency()
            }

            override fun onViewDetachedFromWindow(holder: ConfigurationHolder) {
                (parentFragment as? ConfigurationFragment)?.attachedLatencyCards?.remove(holder)
                holder.detachLatency()
            }

            override fun onViewRecycled(holder: ConfigurationHolder) {
                (parentFragment as? ConfigurationFragment)?.attachedLatencyCards?.remove(holder)
                holder.waitForProfile()
            }

            override fun getItemCount(): Int {
                return configurationIdList.size
            }

            private val updated = HashSet<ProxyEntity>()

            private val searchGeneration = ProfileSearchGeneration()
            private var searchLoading: Job? = null
            private var appliedSearch: ProfileSearchGeneration.Request? = null
            fun hasCurrentSearchResult(): Boolean = appliedSearch?.let { searchGeneration.accepts(it) } == true
            fun cancelSearch() {
                searchLoading?.cancel()
                pendingLoads.values.toList().forEach { it.cancel() }
                pendingLoads.clear()
                searchGeneration.invalidate()
                appliedSearch = null
            }
            fun filter(name: String, global: Boolean = false) {
                val query = ProfileSearchQuery(name, proxyGroup.id, global)
                val request = searchGeneration.begin(query)
                appliedSearch = null
                searchLoading?.cancel()
                val owner = viewLifecycleOwnerLiveData.value ?: return
                val order = proxyGroup.order
                searchLoading = owner.lifecycleScope.launch(Dispatchers.IO) {
                    val dao = SagerDatabase.proxyDao
                    val ids = when {
                        query.isGlobal -> dao.getAllIds()
                        order == GroupOrder.BY_DELAY -> dao.getIdsByGroupByDelay(query.groupId)
                        else -> dao.getIdsByGroup(query.groupId)
                    }
                    val hideAddress = DataStore.hideNodeAddress
                    val liveIds = ids
                    val lower = query.text.lowercase(java.util.Locale.ROOT)
                    fun matches(entity: ProxyEntity): Boolean =
                        if (hideAddress) {
                            AddressRedactor.beanTitle(entity.requireBean(), true).lowercase().contains(lower) ||
                                entity.displayType().lowercase().contains(lower)
                        } else entity.displayName().lowercase().contains(lower) ||
                            entity.displayType().lowercase().contains(lower) ||
                            entity.displayAddress().lowercase().contains(lower)
                    val ordered = if (lower.isBlank() && order != GroupOrder.BY_NAME) liveIds else {
                        val labels = ArrayList<Pair<Long, String>>()
                        for (page in liveIds.chunked(128)) {
                            ensureActive()
                            val rows = dao.getEntities(page).associateBy { it.id }
                            for (id in page) {
                                val row = rows[id] ?: continue
                                if (lower.isNotBlank() && !matches(row)) continue
                                val key = when (order) {
                                    GroupOrder.BY_NAME -> row.displayName()
                                    GroupOrder.BY_DELAY -> if (query.isGlobal) (if (row.status == 1) row.ping else Int.MAX_VALUE)
                                        .toString().padStart(11, '0') else ""
                                    else -> ""
                                }
                                labels.add(id to key)
                            }
                        }
                        if (order == GroupOrder.BY_NAME || (order == GroupOrder.BY_DELAY && query.isGlobal)) {
                            labels.sortBy { it.second }
                        }
                        labels.map { it.first }
                    }
                    val firstPageIds = ordered.take(boundPageSize)
                    val firstPage = if (firstPageIds.isEmpty()) emptyList() else dao.getEntities(firstPageIds)
                    onMainDispatcher {
                        if (!isAdded || view == null || !searchGeneration.accepts(request) ||
                            hideAddress != DataStore.hideNodeAddress) return@onMainDispatcher
                        pendingLoads.values.toList().forEach { it.cancel() }
                        pendingLoads.clear()
                        configurationList.clear()
                        configurationList.putAll(firstPage.associateBy { it.id })
                        configurationIdList = ordered.toMutableList()
                        appliedSearch = request
                        notifyDataSetChanged()
                        (parentFragment as? ConfigurationFragment)?.onSearchResultsChanged(this@ConfigurationAdapter)
                    }
                }
            }

            fun move(from: Int, to: Int) {
                if (from !in configurationIdList.indices || to !in configurationIdList.indices) return
                val affected = minOf(from, to)..maxOf(from, to)
                if (affected.any { configurationIdList[it] !in configurationList }) return
                val first = configurationList.getValue(configurationIdList[from])
                var previousOrder = first.userOrder
                val (step, range) = if (from < to) Pair(1, from until to) else Pair(
                    -1, to + 1 downTo from
                )
                for (i in range) {
                    val next = configurationList.getValue(configurationIdList[i + step])
                    val order = next.userOrder
                    next.userOrder = previousOrder
                    previousOrder = order
                    configurationIdList[i] = next.id
                    updated.add(next)
                }
                first.userOrder = previousOrder
                configurationIdList[to] = first.id
                updated.add(first)
                notifyItemMoved(from, to)
            }

            fun commitMove() = runOnDefaultDispatcher {
                updated.forEach { SagerDatabase.proxyDao.updateProxy(it) }
                updated.clear()
            }

            override suspend fun onAdd(profile: ProxyEntity) {
                if (searchGeneration.currentQuery?.text?.isNotBlank() == true || proxyGroup.order != GroupOrder.ORIGIN) {
                    reloadProfiles()
                    return
                }
                if (profile.groupId != proxyGroup.id) return

                configurationListView.post {
                    if (view == null || adapter !== this@ConfigurationAdapter || profile.id in configurationIdList) return@post
                    val pos = itemCount
                    configurationList[profile.id] = profile
                    configurationIdList.add(profile.id)
                    notifyItemInserted(pos)
                }
            }

            override suspend fun onUpdated(profile: ProxyEntity, noTraffic: Boolean) {
                if (searchGeneration.currentQuery?.text?.isNotBlank() == true) {
                    reloadProfiles()
                    return
                }
                if (profile.groupId != proxyGroup.id) return
                configurationListView.post {
                    if (view == null || adapter !== this@ConfigurationAdapter) return@post
                    val index = configurationIdList.indexOf(profile.id)
                    if (index < 0) return@post
                    val oldProfile = configurationList[profile.id]
                    // WHY: Preserve live rx/tx counters directly on the new entity before binding
                    // instead of scheduling a second TrafficData callback that could re-bind a
                    // recycled or not-yet-swapped holder.entity with stale fields.
                    if (noTraffic && oldProfile != null) {
                        profile.rx = oldProfile.rx
                        profile.tx = oldProfile.tx
                    }
                    configurationList[profile.id] = profile
                    val holder = layoutManager.findViewByPosition(index)
                        ?.let { configurationListView.getChildViewHolder(it) } as? ConfigurationHolder
                    if (holder != null && !holder.isWaiting && holder.entity.id == profile.id) {
                        holder.bind(profile)
                    } else {
                        notifyItemChanged(index)
                    }
                }
            }

            override suspend fun onUpdated(data: TrafficData) {
                try {
                    onMainDispatcher {
                        if (!isAdded) return@onMainDispatcher
                        val index = configurationIdList.indexOf(data.id)
                        if (index < 0) return@onMainDispatcher
                        val latestEntity = configurationList[data.id]
                        if (latestEntity != null) {
                            latestEntity.rx = data.rx
                            latestEntity.tx = data.tx
                        }
                        val holder = layoutManager.findViewByPosition(index)
                            ?.let { configurationListView.getChildViewHolder(it) } as? ConfigurationHolder
                        if (holder != null && !holder.isWaiting && holder.entity.id == data.id) {
                            holder.bindTraffic(latestEntity ?: holder.entity, data)
                        }
                    }
                } catch (e: Exception) {
                    Logs.w(e)
                }
            }

            override suspend fun onRemoved(groupId: Long, profileId: Long) {
                if (searchGeneration.currentQuery?.isGlobal != true && groupId != proxyGroup.id) return
                configurationListView.post {
                    if (view == null || adapter !== this@ConfigurationAdapter) return@post
                    val index = configurationIdList.indexOf(profileId)
                    if (index < 0) return@post
                    configurationIdList.removeAt(index)
                    configurationList.remove(profileId)
                    notifyItemRemoved(index)
                }
            }

            override suspend fun groupAdd(group: ProxyGroup) = Unit
            override suspend fun groupRemoved(groupId: Long) = Unit

            override suspend fun groupUpdated(group: ProxyGroup) {
                if (group.id != proxyGroup.id) return
                proxyGroup = group
                reloadProfiles()
            }

            override suspend fun groupUpdated(groupId: Long) {
                if (groupId == proxyGroup.id) {
                    proxyGroup = SagerDatabase.groupDao.getById(groupId) ?: return
                } else if (searchGeneration.currentQuery?.isGlobal != true) return
                reloadProfiles()
            }

            fun reloadProfiles() {
                val host = parentFragment as? ConfigurationFragment
                configurationListView.post {
                    val active = host?.takeIf { it.getCurrentGroupFragment()?.adapter === this }
                    filter(active?.searchQueryText.orEmpty(), active?.searchScope?.current == SearchScopeController.Scope.GLOBAL)
                }
            }

        }

        fun deleteNodes(ids: List<Long>, global: Boolean = false, groupId: Long = proxyGroup.id) {
            val host = parentFragment as? ConfigurationFragment ?: return
            host.viewLifecycleOwner.lifecycleScope.launch {
                try {
                    val groups = if (global) withContext(Dispatchers.IO) {
                        val byGroup = linkedMapOf<Long, MutableList<Long>>()
                        for (page in ids.chunked(128)) {
                            ensureActive()
                            SagerDatabase.proxyDao.getEntities(page).forEach { row ->
                                byGroup.getOrPut(row.groupId) { mutableListOf() }.add(row.id)
                            }
                        }
                        byGroup
                    } else mapOf(groupId to ids)
                    var removed = false
                    for ((id, nodes) in groups) {
                        ProfileManager.deleteProfilesUndoable(id, nodes)?.let { batch ->
                            removed = true
                            host.nodeUndo?.show(batch)
                        }
                    }
                    host.getCurrentGroupFragment()?.adapter?.reloadProfiles()
                    if (!removed) host.snackbar(R.string.configuration_no_cleanup).show()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logs.w(e)
                    host.snackbar(R.string.configuration_cleanup_changed).show()
                }
            }
        }

        val profileAccess = Mutex()
        val reloadAccess = Mutex()

        inner class ConfigurationHolder(val view: View) : RecyclerView.ViewHolder(view),
            PopupMenu.OnMenuItemClickListener {

            lateinit var entity: ProxyEntity
            var isWaiting = true
                private set

            fun waitForProfile() {
                isWaiting = true
                cardLatency.reset()
                renderedLatency = null
                view.visibility = View.INVISIBLE
                view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }

            private val card = view as com.google.android.material.card.MaterialCardView
            private val selectedStrokeWidth = resources.getDimensionPixelSize(R.dimen.card_stroke_width_selected)
            val profileName: ProfileNameTextView = view.findViewById(R.id.profile_name)
            val profileType: TextView = view.findViewById(R.id.profile_type)
            private val profileAddress: EndpointTextView = view.findViewById(R.id.profile_address)
            private val addressRow: View = view.findViewById(R.id.address_row)
            private val titleContainer: View = view.findViewById(R.id.title_text_container)
            private val profileStatus: CardLatencyTextView = view.findViewById(R.id.profile_status)
            private val defaultStatusColors = profileStatus.textColors
            private val cardLatency = profileStatus.latencyBinding
            private var renderedLatency: LatencyMeasurement? = null
            val trafficText: TextView = view.findViewById(R.id.traffic_text)
            private val dualColumnMenu: ImageView = view.findViewById(R.id.double_column_menu)
            val editButton: ImageView = view.findViewById(R.id.edit)
            val shareLayout: LinearLayout = view.findViewById(R.id.share)
            val shareLayer: LinearLayout = view.findViewById(R.id.share_layer)
            val shareButton: ImageView = view.findViewById(R.id.shareIcon)
            val removeButton: ImageView = view.findViewById(R.id.remove)

            fun bind(proxyEntity: ProxyEntity) {
                val pf = parentFragment as? ConfigurationFragment ?: return
                val isDualColumn = layoutManager is GridLayoutManager

                if (isWaiting || !::entity.isInitialized || entity.id != proxyEntity.id) {
                    cardLatency.reset()
                    renderedLatency = null
                }
                entity = proxyEntity
                isWaiting = false
                view.visibility = View.VISIBLE
                view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO

                if (select) {
                    view.setOnClickListener {
                        (activity as? SelectCallback)?.returnProfile(proxyEntity.id)
                    }
                } else {
                    view.setOnClickListener {
                        runOnDefaultDispatcher {
                            if (!SagerNet.isTv && DataStore.selectedProxy == proxyEntity.id) return@runOnDefaultDispatcher
                            var update: Boolean
                            var lastSelected: Long
                            profileAccess.withLock {
                                update = DataStore.selectedProxy != proxyEntity.id
                                lastSelected = DataStore.selectedProxy
                                DataStore.selectedProxy = proxyEntity.id
                                onMainDispatcher {
                                    if (!isAdded) return@onMainDispatcher
                                    if (entity.id == proxyEntity.id) applySelected(true)

                                }
                            }

                            if (update) {
                                ProfileManager.postUpdate(lastSelected)
                                if (DataStore.serviceState.canStop && reloadAccess.tryLock()) {
                                    SagerNet.reloadService(io.nekohasekai.sagernet.bg.ReloadReason.SelectorOnly(proxyEntity.id))
                                    reloadAccess.unlock()
                                }
                            } else if (SagerNet.isTv) {
                                if (DataStore.serviceState.started) {
                                    SagerNet.stopService()
                                } else {
                                    SagerNet.startService()
                                }
                            }
                        }
                    }
                }

                profileName.text = proxyEntity.displayName()
                profileName.minLines = 2
                profileName.maxLines = 2
                profileName.twoColumnDisplay = isDualColumn
                profileName.wrapLongNames = !isDualColumn
                titleContainer.setPaddingRelative(
                    titleContainer.paddingStart, 0,
                    resources.getDimensionPixelSize(
                        when {
                            select -> R.dimen.profile_card_no_actions_width
                            isDualColumn -> R.dimen.profile_card_action_width
                            else -> R.dimen.profile_card_actions_width
                        }
                    ), 0
                )
                val firstLineCenter = profileName.paint.fontMetricsInt.run { (bottom - top) / 2 }
                val actionCenter = resources.getDimensionPixelSize(R.dimen.profile_card_action_width) / 2
                profileName.gravity = Gravity.TOP
                profileName.setPadding(0, (actionCenter - firstLineCenter).coerceAtLeast(0), 0, 0)
                val fullProtocol = proxyEntity.displayType()
                profileType.text = io.nekohasekai.sagernet.widget.TwoColumnProtocolLabel.display(fullProtocol, isDualColumn)
                profileType.contentDescription = fullProtocol

                bindTraffic(proxyEntity)
                val showAddress = pf.alwaysShowAddress && !DataStore.hideNodeAddress
                profileAddress.text = if (showAddress) proxyEntity.displayAddress() else ""
                addressRow.isVisible = showAddress

                refreshLatency(fade = true, force = true)
                bindActions(proxyEntity, isDualColumn)
            }

            fun attachLatency() {
                refreshLatency(fade = false)
                cardLatency.attach()
            }

            fun detachLatency() = cardLatency.detach()

            fun refreshLatency(fade: Boolean, force: Boolean = false, settle: Boolean = false) {
                if (isWaiting || !::entity.isInitialized || entity.id != itemId) return
                val pf = parentFragment as? ConfigurationFragment ?: return
                val proxyEntity = entity
                val live = pf.cardLatencyResults?.state(itemId)
                if (settle) cardLatency.detach()
                if (live?.pending == true) {
                    if (renderedLatency != null || force) {
                        profileStatus.text = ""
                        profileStatus.setOnClickListener(null)
                        profileStatus.isClickable = false
                        renderedLatency = null
                    }
                    cardLatency.showPending(defaultStatusColors.defaultColor)
                    return
                }
                val measurement = live?.result ?: LatencyMeasurement(
                    proxyEntity.id, proxyEntity.status, proxyEntity.ping, proxyEntity.error,
                )
                val isDualColumn = layoutManager is GridLayoutManager
                if (!force && renderedLatency == measurement) return
                renderedLatency = measurement
                profileStatus.text = ""
                profileStatus.setTextColor(defaultStatusColors)
                profileStatus.setOnClickListener(null)
                profileStatus.isClickable = false
                profileStatus.maxWidth = if (measurement.status > 1) {
                    resources.getDimensionPixelSize(
                        if (isDualColumn) R.dimen.profile_card_error_width_dual else R.dimen.profile_card_error_width
                    )
                } else Int.MAX_VALUE
                profileStatus.ellipsize = if (measurement.status > 1) android.text.TextUtils.TruncateAt.END else null
                if (measurement.status == 1) {
                    val pingText = getString(R.string.available, measurement.ping)
                    profileStatus.text = pingText
                    profileStatus.setTextColor(requireContext().getColour(R.color.surge_green))
                } else if (measurement.status > 1) {
                    profileStatus.setTextColor(requireContext().getColour(R.color.surge_red))
                    val rawError = measurement.error.orEmpty()
                    val label = when (LatencyFailure.fromSavedError(rawError)) {
                        LatencyFailure.TIMEOUT -> R.string.connection_test_timeout
                        LatencyFailure.UNAVAILABLE -> R.string.unavailable
                        LatencyFailure.CONNECTION_RESET -> R.string.connection_test_reset
                    }
                    profileStatus.setText(label)
                    if (rawError.isNotBlank()) {
                        profileStatus.setOnClickListener {
                            val ctx = context ?: return@setOnClickListener
                            val sanitizedErr = Protocols.sanitizeErrorMessage(rawError)
                                .let { if (DataStore.hideNodeAddress) AddressRedactor.scrub(it) else it }
                            val isDnsError = rawError.contains("SERVFAIL", ignoreCase = true) ||
                                rawError.contains("NXDOMAIN", ignoreCase = true) ||
                                rawError.contains("lookup ", ignoreCase = true) ||
                                rawError.contains("no such host", ignoreCase = true)
                            val builder = MaterialAlertDialogBuilder(ctx)
                                .setTitle(label)
                                .setMessage(sanitizedErr)
                                .setPositiveButton(android.R.string.ok, null)
                            if (isDnsError) {
                                builder.setNeutralButton(R.string.error_dialog_open_doh_manager) { _, _ ->
                                    pf.openDohManagerFromMainMenu(proxyEntity.groupId)
                                }
                            }
                            builder.show()
                        }
                    }
                }
                cardLatency.showResult(fade = fade && live?.result != null)
            }

            private fun bindActions(proxyEntity: ProxyEntity, isDualColumn: Boolean) {
                editButton.setOnClickListener {
                    it.context.startActivity(
                        proxyEntity.settingIntent(
                            it.context, proxyGroup.type == GroupType.SUBSCRIPTION
                        )
                    )
                }

                removeButton.setOnClickListener { removeProfile(proxyEntity) }
                val canShare = !select && proxyEntity.type != ProxyEntity.TYPE_CHAIN && proxyEntity.nekoBean == null
                shareLayout.isVisible = canShare && !isDualColumn
                editButton.isVisible = !select && !isDualColumn
                removeButton.isVisible = !select && !isDualColumn
                dualColumnMenu.isVisible = !select && isDualColumn
                shareLayout.setOnClickListener(if (canShare && !isDualColumn) View.OnClickListener { anchor ->
                    val popup = PopupMenu(anchor.context, anchor)
                    populateShareMenu(popup.menu, popup.menuInflater, proxyEntity)
                    io.nekohasekai.sagernet.widget.FlMenu.show(anchor, popup.menu) { onMenuItemClick(it) }
                } else null)
                shareLayer.setBackgroundColor(Color.TRANSPARENT)
                shareButton.setImageResource(R.drawable.ic_social_share)
                shareButton.setColorFilter(view.context.getColour(R.color.card_icon_tint))
                shareButton.isVisible = true

                val selected = (selectedItem?.id ?: DataStore.selectedProxy) == proxyEntity.id
                val started = selected && DataStore.serviceState.started && DataStore.currentProfile == proxyEntity.id
                editButton.isEnabled = !started
                removeButton.isEnabled = !started
                dualColumnMenu.setOnClickListener(if (!select && isDualColumn) View.OnClickListener { anchor ->
                    showDualColumnMenu(anchor, proxyEntity, canShare, started)
                } else null)
                applySelected(selected)
            }

            private fun applySelected(selected: Boolean) {
                card.strokeWidth = if (selected) selectedStrokeWidth else 0
            }

            private fun removeProfile(profile: ProxyEntity) {
                deleteNodes(listOf(profile.id), groupId = profile.groupId)
            }

            fun bindTraffic(profile: ProxyEntity, data: TrafficData? = null) {
                val tx = data?.tx ?: profile.tx
                val rx = data?.rx ?: profile.rx
                val show = DataStore.profileTrafficStatistics && layoutManager !is GridLayoutManager &&
                    (tx != 0L || rx != 0L)
                trafficText.isVisible = show
                val ctx = view.context
                trafficText.text = if (show) ctx.getString(
                    R.string.traffic, Formatter.formatFileSize(ctx, tx), Formatter.formatFileSize(ctx, rx)
                ) else ""
            }

            private fun populateShareMenu(menu: android.view.Menu, inflater: android.view.MenuInflater, profile: ProxyEntity) {
                inflater.inflate(R.menu.profile_share_menu, menu)
                if (!profile.haveLink()) {
                    menu.removeItem(R.id.action_group_qr)
                    menu.removeItem(R.id.action_group_clipboard)
                } else if (!profile.haveStandardLink()) {
                    menu.findItem(R.id.action_group_qr)?.subMenu?.removeItem(R.id.action_standard_qr)
                    menu.findItem(R.id.action_group_clipboard)?.subMenu?.removeItem(R.id.action_standard_clipboard)
                }
            }

            private fun showDualColumnMenu(anchor: View, profile: ProxyEntity, canShare: Boolean, started: Boolean) {
                val popup = PopupMenu(anchor.context, anchor)
                popup.menuInflater.inflate(R.menu.double_column_item_menu, popup.menu)
                popup.menu.findItem(R.id.action_edit)?.isEnabled = !started
                popup.menu.findItem(R.id.action_delete)?.isEnabled = !started
                val share = popup.menu.findItem(R.id.action_share)
                popup.menu.removeItem(R.id.action_share)
                if (canShare && share != null) {
                    val submenu = popup.menu.addSubMenu(share.groupId, share.itemId, share.order, share.title)
                    populateShareMenu(submenu, popup.menuInflater, profile)
                }
                io.nekohasekai.sagernet.widget.FlMenu.show(anchor, popup.menu) { item ->
                    when (item.itemId) {
                        R.id.action_edit -> {
                            anchor.context.startActivity(profile.settingIntent(anchor.context, proxyGroup.type == GroupType.SUBSCRIPTION))
                            true
                        }
                        R.id.action_delete -> {
                            removeProfile(profile)
                            true
                        }
                        else -> onMenuItemClick(item)
                    }
                }
            }

            /** Resolve only via the saved group DNS; never reuse card IPs or call an attribution API. */
            private fun <T> exportWithResolvedIp(
                render: (ProxyEntity, String?) -> T,
                publish: (T) -> Unit,
            ) {
                val profile = entity
                viewLifecycleOwner.lifecycleScope.launch {
                    try {
                        val (result, unresolved) = withContext(Dispatchers.IO) {
                            val groupDns = SagerDatabase.groupDao.getById(profile.groupId)?.effectiveNodeDnsList().orEmpty()
                            val snapshot = io.nekohasekai.sagernet.ipinfo.NodeShareExport(groupDns)
                            render(profile, snapshot.entryAddress(profile)) to snapshot.unresolvedCount
                        }
                        if (!isAdded) return@launch
                        publish(result)
                        if (unresolved != 0) {
                            (activity as? MainActivity)?.snackbar(R.string.share_entry_ip_unavailable)?.show()
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        (activity as? MainActivity)?.snackbar(R.string.action_export_err)?.show()
                    }
                }
            }

            fun showCode(link: String, name: String) {
                QRCodeDialog(link, name).showAllowingStateLoss(parentFragmentManager)
            }

            fun export(link: String) {
                val success = SagerNet.trySetPrimaryClip(link)
                (activity as? MainActivity)?.snackbar(
                    if (success) R.string.action_export_msg else R.string.action_export_err
                )?.show()
            }

            /**
             * Confirms with the user if an exported sing-box JSON still embeds private
             * `dns-group-*` server URLs (which may contain subscription tokens/paths).
             */
            private fun confirmConfigExportIfPrivateDns(configText: String, onProceed: () -> Unit) {
                if (!configText.contains("\"dns-group-")) {
                    onProceed()
                    return
                }
                val ctx = context ?: return
                MaterialAlertDialogBuilder(ctx)
                    .setTitle(R.string.action_export_file)
                    .setMessage(R.string.export_config_private_dns_warning)
                    .setPositiveButton(android.R.string.ok) { _, _ -> onProceed() }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }

            override fun onMenuItemClick(item: MenuItem): Boolean {
                try {
                    when (item.itemId) {
                        R.id.action_standard_qr, R.id.action_universal_qr -> {
                            val name = AddressRedactor.beanTitle(
                                entity.requireBean(),
                                DataStore.hideNodeAddress,
                            )
                            val universal = item.itemId == R.id.action_universal_qr
                            exportWithResolvedIp({ profile, ip -> profile.exportLink(universal, ip) }) {
                                showCode(it, name)
                            }
                        }
                        R.id.action_standard_clipboard, R.id.action_universal_clipboard -> {
                            val universal = item.itemId == R.id.action_universal_clipboard
                            exportWithResolvedIp({ profile, ip -> profile.exportLink(universal, ip) }, ::export)
                        }
                        R.id.action_config_export_clipboard -> exportWithResolvedIp(ProxyEntity::exportConfig) { config ->
                            confirmConfigExportIfPrivateDns(config.first) {
                                export(config.first)
                            }
                        }
                        R.id.action_config_export_file -> exportWithResolvedIp(ProxyEntity::exportConfig) { config ->
                            confirmConfigExportIfPrivateDns(config.first) {
                                DataStore.serverConfig = config.first
                                (parentFragment as? ConfigurationFragment)?.let { parent ->
                                    startFilesForResult(parent.exportConfig, config.second)
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    Logs.w(e)
                    (activity as? MainActivity)?.snackbar(Protocols.sanitizeErrorMessage(e.readableMessage))?.show()
                    return true
                }
                return true
            }
        }

    }

    private val exportConfig =
        registerForActivityResult(ActivityResultContracts.CreateDocument()) { data ->
            if (data != null) {
                val resolver = context?.contentResolver ?: return@registerForActivityResult
                runOnDefaultDispatcher {
                    try {
                        val stream = resolver.openOutputStream(data)
                            ?: throw java.io.IOException("Failed to open output stream")
                        stream.bufferedWriter().use {
                            it.write(DataStore.serverConfig)
                        }
                        onMainDispatcher {
                            if (!isAdded) return@onMainDispatcher
                            snackbar(getString(R.string.action_export_msg)).show()
                        }
                    } catch (e: Exception) {
                        Logs.w(e)
                        onMainDispatcher {
                            if (!isAdded) return@onMainDispatcher
                            snackbar(Protocols.sanitizeErrorMessage(e.readableMessage)).show()
                        }
                    }

                }
            }
        }

}
