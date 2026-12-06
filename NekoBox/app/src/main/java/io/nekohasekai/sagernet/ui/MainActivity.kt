package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.widget.showWithDialogBackdrop
import android.Manifest.permission.POST_NOTIFICATIONS
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.RemoteException
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.Toolbar
import io.nekohasekai.sagernet.widget.FlMenu
import io.nekohasekai.sagernet.widget.FlMenuPopup
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.IdRes
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.preference.PreferenceDataStore
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.navigation.NavigationView
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.aidl.SpeedDisplayData
import io.nekohasekai.sagernet.aidl.TrafficData
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.SagerConnection
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.GroupManager
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.database.SubscriptionBean
import io.nekohasekai.sagernet.database.preference.OnPreferenceDataStoreChangeListener
import io.nekohasekai.sagernet.databinding.LayoutMainBinding
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.KryoConverters
import io.nekohasekai.sagernet.fmt.PluginEntry
import io.nekohasekai.sagernet.group.DuplicateGroupScanner
import io.nekohasekai.sagernet.group.GroupInterfaceAdapter
import io.nekohasekai.sagernet.group.GroupUpdater
import io.nekohasekai.sagernet.group.SubscriptionNames
import io.nekohasekai.sagernet.ktx.alert
import io.nekohasekai.sagernet.ktx.isPlay
import io.nekohasekai.sagernet.ktx.isPreview
import io.nekohasekai.sagernet.ktx.launchCustomTab
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.parseProxies
import io.nekohasekai.sagernet.ktx.readableMessage
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.utils.CrashReports
import moe.matsuri.nb4a.utils.Util
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ThemedActivity(),
    SagerConnection.Callback,
    OnPreferenceDataStoreChangeListener,
    NavigationView.OnNavigationItemSelectedListener {

    lateinit var binding: LayoutMainBinding
    private lateinit var navigationMenu: Menu
    private var navigationPopup: FlMenuPopup? = null
    private var currentNavigationId = R.id.nav_configuration
    internal val pageSlideTransition = PageSlideTransition()
    private var navigationGeneration = 0
    private var navigationCommitPending = false
    private var queuedNavigation: (() -> Unit)? = null
    private val dispatchQueuedNavigation = Runnable {
        val next = queuedNavigation
        queuedNavigation = null
        next?.invoke()
    }

    private fun cancelQueuedNavigation() {
        binding.root.removeCallbacks(dispatchQueuedNavigation)
        queuedNavigation = null
    }
    private var pendingConfigurationGroupId = 0L
    private var pageNavigationResumed = false
    private var renderedServiceState = BaseService.State.Idle
    private var controlLatencyTest: Job? = null
    private var vpnStartPending = false
    internal val duplicateGroupSession by lazy { androidx.lifecycle.ViewModelProvider(this)[DuplicateGroupSession::class.java] }
    private var duplicateGroupLookup: Job? = null
    private val createGroup = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            openConfigurationAt(result.data?.getLongExtra(GroupSettingsActivity.EXTRA_CREATED_GROUP_ID, 0L) ?: 0L)
        }
    }

    internal fun launchNewGroup(subscriptionLink: String? = null) {
        if (isFinishing || isDestroyed) return
        createGroup.launch(Intent(this, GroupSettingsActivity::class.java).apply {
            if (subscriptionLink != null) putExtra(GroupSettingsActivity.EXTRA_SUBSCRIPTION_LINK, subscriptionLink)
        })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = LayoutMainBinding.inflate(layoutInflater)
        val controlBarPadding = binding.vpnControlBar.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.vpnControlBar) { view, insets ->
            view.updatePadding(bottom = controlBarPadding + insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom)
            insets
        }
        navigationMenu = PopupMenu(this, binding.root).apply {
            inflate(R.menu.main_drawer_menu)
        }.menu
        // Page checks span XML groups; route-mode checks are independent of the page.
        for (i in 0 until navigationMenu.size()) {
            navigationMenu.setGroupCheckable(navigationMenu.getItem(i).groupId, true, false)
        }
        currentNavigationId = savedInstanceState?.getInt(STATE_NAV_ID, R.id.nav_configuration)
            ?: R.id.nav_configuration
        pendingConfigurationGroupId = savedInstanceState?.getLong(GroupSettingsActivity.EXTRA_CREATED_GROUP_ID) ?: 0L
        binding.drawerLayout.onOpenNavigation = { showNavigationPopup() }

        if (savedInstanceState == null) {
            displayFragmentWithId(R.id.nav_configuration)
        } else {
            activeToolbarFragment()?.let { current ->
                updateBottomBarVisibility(current)
            }
        }
        onBackPressedDispatcher.addCallback {
            if (navigationPopup?.isShowing == true) {
                navigationPopup?.dismiss()
            } else if (activeToolbarFragment()?.onBackPressed() == true) {
                // Let nested pages consume Back before returning to configuration.
            } else if (returnToDuplicateResults() || duplicateGroupSession.pendingResultReturn) {
                // The scanner owns this temporary Configuration visit, not task navigation.
            } else if (activeToolbarFragment() is ConfigurationFragment) {
                navigationGeneration++
                pageSlideTransition.cancel()
                moveTaskToBack(true)
            } else {
                displayFragmentWithId(R.id.nav_configuration)
            }
        }

        binding.vpnControlBar.onToggle {
            if (!binding.vpnControlBar.isShown || duplicateGroupSession.state.value.browse != null) return@onToggle
            val state = DataStore.serviceState
            if (state.canStop) {
                SagerNet.stopService()
            } else if (!vpnStartPending && state != BaseService.State.Stopping) {
                vpnStartPending = true
                renderVpnControl(state, pendingStart = true)
                try {
                    connect.launch(null)
                } catch (e: RuntimeException) {
                    vpnStartPending = false
                    renderVpnControl(state, failed = true)
                    snackbar(getString(R.string.vpn_error, e.readableMessage)).show()
                }
            }
        }
        binding.vpnControlBar.onTest {
            if (binding.vpnControlBar.isShown && duplicateGroupSession.state.value.browse == null) testControlLatency(isManual = true)
        }

        setContentView(binding.root)
        changeState(BaseService.State.Idle)
        connection.connect(this, this)
        DataStore.configurationStore.registerChangeListener(this)
        GroupManager.userInterface = GroupInterfaceAdapter(this)

        if (savedInstanceState == null && intent?.action == Intent.ACTION_VIEW) {
            onNewIntent(intent)
        }

        refreshNavMenu(DataStore.enableClashAPI)

        // sdk 33 notification
        if (Build.VERSION.SDK_INT >= 33) {
            val checkPermission =
                ContextCompat.checkSelfPermission(this@MainActivity, POST_NOTIFICATIONS)
            if (checkPermission != PackageManager.PERMISSION_GRANTED) {
                //动态申请
                ActivityCompat.requestPermissions(
                    this@MainActivity, arrayOf(POST_NOTIFICATIONS), 0
                )
            }
        }

        if (isPreview) {
            MaterialAlertDialogBuilder(this)
                .setTitle(BuildConfig.PRE_VERSION_NAME)
                .setMessage(R.string.preview_version_hint)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
    }

    fun refreshNavMenu(@Suppress("UNUSED_PARAMETER") clashApi: Boolean = true) {
        if (!::navigationMenu.isInitialized) return
        // Dashboard enables its API on demand and remains reachable.
        navigationMenu.findItem(R.id.nav_traffic)?.isVisible = true
        val routeMode = DataStore.routeMode
        for (i in 0 until navigationMenu.size()) {
            val item = navigationMenu.getItem(i)
            item.isChecked = CompactNavigationSelection.isChecked(item.itemId,
                currentNavigationId, routeMode, R.id.nav_mode_rule, R.id.nav_mode_global)
        }
    }

    /** Both the custom three-line button and legacy Toolbar.openDrawer calls arrive here. */
    fun showNavigationPopup(anchor: View? = null) {
        if (isFinishing || isDestroyed || supportFragmentManager.isStateSaved ||
            duplicateGroupSession.state.value.browse != null ||
            (activeToolbarFragment() as? ConfigurationFragment)?.isBrowsingDuplicates == true) return
        if (navigationPopup?.isShowing == true) {
            navigationPopup?.dismiss()
            return
        }
        val fragmentView = activeToolbarFragment()?.view
        val toolbar = fragmentView?.findViewById<Toolbar>(R.id.toolbar)
        val toolbarButton = toolbar?.let { bar ->
            (0 until bar.childCount).map { bar.getChildAt(it) }
                .firstOrNull { it is android.widget.ImageButton && it.isShown }
        }
        val target = anchor
            ?: fragmentView?.findViewById<View>(R.id.compact_navigation_anchor)?.takeIf { it.isShown }
            ?: toolbarButton
            ?: toolbar?.takeIf { it.isShown }
            ?: fragmentView?.findViewById<View>(R.id.appbar)
            ?: binding.root
        if (!target.isAttachedToWindow || target.windowToken == null) return
        refreshNavMenu()
        navigationPopup = FlMenu.showNavigation(target, navigationMenu, ::onNavigationItemSelected)
    }

    fun openDrawer() = showNavigationPopup()

    private fun cancelNavigationPopup() {
        navigationPopup?.cancelImmediately()
        navigationPopup = null
    }

    override fun onSaveInstanceState(outState: Bundle) {
        cancelNavigationPopup()
        cancelQueuedNavigation()
        navigationGeneration++
        pageSlideTransition.cancel()
        outState.putInt(STATE_NAV_ID, currentNavigationId)
        outState.putLong(GroupSettingsActivity.EXTRA_CREATED_GROUP_ID, pendingConfigurationGroupId)
        super.onSaveInstanceState(outState)
    }

    override fun onPostResume() {
        super.onPostResume()
        pageNavigationResumed = true
        activeToolbarFragment()?.let(::updateBottomBarVisibility)
        if (activeToolbarFragment() is GroupFragment && !pageSlideTransition.isRunning) {
            completeDuplicateResultReturn()
        }
        openPendingConfigurationGroup()
        offerRecentLatencyReport()
    }

    private var latencyReportLookup: Job? = null

    private fun offerRecentLatencyReport() {
        if (latencyReportLookup?.isActive == true) return
        val context = applicationContext
        latencyReportLookup = lifecycleScope.launch {
            val report = withContext(Dispatchers.IO) { CrashReports.pendingLatencyExit(context) } ?: return@launch
            if (!pageNavigationResumed || isFinishing || isDestroyed) return@launch
            snackbar(R.string.crash_report_latency_exit).setAction(R.string.share) {
                lifecycleScope.launch {
                    val chooser = withContext(Dispatchers.IO) {
                        CrashReports.shareIntent(context, report, fromLatencyNotice = true)
                    }
                    if (chooser != null && pageNavigationResumed && !isFinishing && !isDestroyed) {
                        try {
                            startActivity(chooser)
                        } catch (_: android.content.ActivityNotFoundException) {
                            snackbar(R.string.crash_report_export_failed).show()
                        } catch (_: SecurityException) {
                            snackbar(R.string.crash_report_export_failed).show()
                        }
                    }
                }
            }.addCallback(object : Snackbar.Callback() {
                override fun onShown(bar: Snackbar) {
                    lifecycleScope.launch(Dispatchers.IO) { CrashReports.acknowledge(context, report) }
                }
            }).show()
        }
    }

    override fun onPause() {
        pageNavigationResumed = false
        super.onPause()
    }

    private fun isSubscriptionUri(uri: Uri): Boolean = when (uri.scheme?.lowercase()) {
        "sn" -> uri.host == "subscription"
        "clash" -> uri.host == "install-config"
        else -> false
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)

        val uri = intent.data ?: return

        runOnDefaultDispatcher {
            if (isSubscriptionUri(uri)) {
                importSubscription(uri)
            } else {
                importProfile(uri)
            }
        }
    }

    suspend fun importSubscription(uri: Uri) {
        val group: ProxyGroup

        val url = uri.getQueryParameter("url")
        if (!url.isNullOrBlank()) {
            group = ProxyGroup(type = GroupType.SUBSCRIPTION)
            val subscription = SubscriptionBean()
            group.subscription = subscription

            // cleartext format
            subscription.link = url
            group.name = SubscriptionNames.fromLinkHints(uri.getQueryParameter("name"), uri.fragment)
                ?: SubscriptionNames.fromUrl(url)
        } else {
            val data = uri.encodedQuery.takeIf { !it.isNullOrBlank() } ?: return
            try {
                group = KryoConverters.deserialize(
                    ProxyGroup().apply { export = true }, Util.zlibDecompress(Util.b64Decode(data))
                ).apply {
                    export = false
                }
            } catch (e: Exception) {
                onMainDispatcher {
                    alert(e.readableMessage).show()
                }
                return
            }
        }

        val link = group.subscription?.link?.takeIf { it.isNotBlank() }
            ?: group.subscription?.token?.takeIf { it.isNotBlank() } ?: return
        val rawName = SubscriptionNames.explicitTitle(group.name) ?: link
        val displayName = if (DataStore.hideNodeAddress) {
            io.nekohasekai.sagernet.ipinfo.AddressRedactor.scrub(rawName)
        } else {
            rawName
        }

        onMainDispatcher {
            MaterialAlertDialogBuilder(this@MainActivity).setTitle(R.string.subscription_import)
                .setMessage(getString(R.string.subscription_import_message, displayName))
                .setPositiveButton(R.string.yes) { _, _ ->
                    runOnDefaultDispatcher {
                        finishImportSubscription(group)
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()

        }

    }

    private suspend fun finishImportSubscription(subscription: ProxyGroup) {
        val created = GroupManager.createGroup(subscription)
        onMainDispatcher { openConfigurationAt(created.id) }
        GroupUpdater.startUpdate(created, true)
    }

    internal fun openConfigurationAt(groupId: Long) {
        if (groupId <= 0L || isFinishing || isDestroyed) return
        pendingConfigurationGroupId = groupId
        openPendingConfigurationGroup()
    }

    private fun openPendingConfigurationGroup() {
        val groupId = pendingConfigurationGroupId
        // Activity results can arrive before FragmentActivity has resumed its pages. Do not
        // consume the destination or start a slide against that stopped/restoring fragment state.
        if (groupId <= 0L || !pageNavigationResumed || supportFragmentManager.isStateSaved ||
            isFinishing || isDestroyed) return
        pendingConfigurationGroupId = 0L
        pendingGroupJump?.cancel()
        abandonDuplicateBrowse()
        val configuration = retainedConfigurationFragment() ?: ConfigurationFragment()
        // Register the stable ID before showing the pager. Unlike an existing-row jump,
        // a successful creation must not depend on a cancellable slide completion callback.
        configuration.selectGroupWhenReady(groupId)
        displayFragment(configuration)
    }

    private var pendingGroupJump: kotlinx.coroutines.Job? = null

    internal fun openGroupAt(groupId: Long) {
        if (groupId <= 0L || isFinishing || supportFragmentManager.isStateSaved) return
        pendingGroupJump?.cancel()
        pendingGroupJump = lifecycleScope.launch {
            val page = GroupFragment()
            if (!page.prepareGroupJump(groupId) || isFinishing || supportFragmentManager.isStateSaved ||
                !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@launch
            abandonDuplicateBrowse()
            displayFragment(page)
            currentNavigationId = R.id.nav_group
            refreshNavMenu()
        }
    }

    suspend fun importProfile(uri: Uri) {
        val profile = try {
            parseProxies(uri.toString()).getOrNull(0) ?: error(getString(R.string.no_proxies_found))
        } catch (e: Exception) {
            onMainDispatcher {
                alert(e.readableMessage).show()
            }
            return
        }

        val safeTitle = io.nekohasekai.sagernet.ipinfo.AddressRedactor.beanTitle(
            profile,
            DataStore.hideNodeAddress,
        )
        onMainDispatcher {
            MaterialAlertDialogBuilder(this@MainActivity).setTitle(R.string.profile_import)
                .setMessage(getString(R.string.profile_import_message, safeTitle))
                .setPositiveButton(R.string.yes) { _, _ ->
                    runOnDefaultDispatcher {
                        finishImportProfile(profile)
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

    }

    private suspend fun finishImportProfile(profile: AbstractBean) {
        val targetId = DataStore.selectedGroupForImport()

        ProfileManager.importProfile(targetId, profile)

        onMainDispatcher {
            displayFragmentWithId(R.id.nav_configuration)

            snackbar(resources.getQuantityString(R.plurals.added, 1, 1)).show()
        }
    }

    override fun missingPlugin(profileName: String, pluginName: String) {
        val pluginEntity = PluginEntry.find(pluginName)

        // unknown exe or neko plugin
        if (pluginEntity == null) {
            snackbar(getString(R.string.plugin_unknown, pluginName)).show()
            return
        }

        val safeName = if (DataStore.hideNodeAddress) {
            io.nekohasekai.sagernet.ipinfo.AddressRedactor.scrub(profileName)
        } else {
            profileName
        }

        MaterialAlertDialogBuilder(this).setTitle(R.string.missing_plugin)
            .setMessage(
                getString(
                    R.string.profile_requiring_plugin, safeName, pluginEntity.displayName
                )
            )
            .setPositiveButton(R.string.action_download) { _, _ ->
                showDownloadDialog(pluginEntity)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.action_learn_more) { _, _ ->
                launchCustomTab("https://matsuridayo.github.io/nb4a-plugin/")
            }
            .show()
    }

    private fun showDownloadDialog(pluginEntry: PluginEntry) {
        var index = 0
        var playIndex = -1
        var fdroidIndex = -1

        val items = mutableListOf<String>()
        if (pluginEntry.downloadSource.playStore) {
            items.add(getString(R.string.install_from_play_store))
            playIndex = index++
        }
        if (pluginEntry.downloadSource.fdroid) {
            items.add(getString(R.string.install_from_fdroid))
            fdroidIndex = index++
        }

        items.add(getString(R.string.download))
        val downloadIndex = index

        MaterialAlertDialogBuilder(this).setTitle(pluginEntry.name)
            .setItems(items.toTypedArray()) { _, which ->
                when (which) {
                    playIndex -> launchCustomTab("https://play.google.com/store/apps/details?id=${pluginEntry.packageName}")
                    fdroidIndex -> launchCustomTab("https://f-droid.org/packages/${pluginEntry.packageName}/")
                    downloadIndex -> launchCustomTab(pluginEntry.downloadSource.downloadLink)
                }
            }
            .showWithDialogBackdrop()
    }

    override fun onNavigationItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.nav_mode_rule -> {
                switchRouteMode(0)
                cancelNavigationPopup()
                return true
            }
            R.id.nav_mode_global -> {
                switchRouteMode(1)
                cancelNavigationPopup()
                return true
            }
        }
        if (item.isChecked) cancelNavigationPopup() else {
            return displayFragmentWithId(item.itemId)
        }
        return true
    }

    /**
     * Switches between Rule (`0`) and Global (`1`) routing modes, synchronizes the menu,
     * and reloads the active VPN service when connected.
     *
     * @param targetMode Target route mode (`0` = rule, `1` = global).
     */
    fun switchRouteMode(targetMode: Int) {
        DataStore.routeMode = targetMode
        refreshNavMenu(DataStore.enableClashAPI)
        val labelRes = if (targetMode == 1) R.string.route_mode_global else R.string.route_mode_rule
        snackbar(getString(R.string.route_mode_switched, getString(labelRes))).show()
        if (DataStore.serviceState.connected) {
            SagerNet.reloadService(io.nekohasekai.sagernet.bg.ReloadReason.RouteModeChanged)
        }
    }

    private fun retainedConfigurationFragment(): ConfigurationFragment? {
        return (supportFragmentManager.findFragmentByTag(TAG_CONFIGURATION_FRAGMENT)
            ?: supportFragmentManager.findFragmentById(R.id.fragment_holder)) as? ConfigurationFragment
    }

    internal fun refreshTemplateOrdering() {
        retainedConfigurationFragment()?.refreshTemplateOrdering()
    }

    internal fun activePageAppBar(): View? = activeToolbarFragment()?.view?.findViewById(R.id.appbar)

    internal fun openConfigurationGroup(groupId: Long) {
        if (groupId <= 0L || currentNavigationId != R.id.nav_group ||
            activeToolbarFragment() !is GroupFragment || supportFragmentManager.isStateSaved ||
            isFinishing || isDestroyed) return
        pendingGroupJump?.cancel()
        val configuration = retainedConfigurationFragment() ?: ConfigurationFragment()
        displayFragment(configuration) { configuration.selectGroupAfterNavigation(groupId) }
    }

    internal fun openDuplicateGroup(match: DuplicateGroupScanner.Match, id: Long) {
        val session = duplicateGroupSession
        val source = activeToolbarFragment()
        if ((source !is GroupFragment && source !is ConfigurationFragment) || !session.canBrowse(match, id) || !pageNavigationResumed ||
            supportFragmentManager.isStateSaved || isFinishing || isDestroyed) return
        duplicateGroupLookup?.cancel()
        duplicateGroupLookup = lifecycleScope.launch {
            val available = try {
                withContext(Dispatchers.IO) {
                    SagerDatabase.groupDao.getById(id)?.let { !it.ungrouped || SagerDatabase.proxyDao.countByGroup(id) > 0 } == true
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (!pageNavigationResumed || supportFragmentManager.isStateSaved || isFinishing || isDestroyed ||
                activeToolbarFragment() !== source || !session.canBrowse(match, id)) return@launch
            if (!available) {
                android.widget.Toast.makeText(this@MainActivity, R.string.duplicate_group_unavailable,
                    android.widget.Toast.LENGTH_SHORT).show()
                return@launch
            }
            if (!session.beginBrowse(match, id, DataStore.selectedGroup)) return@launch
            pendingGroupJump?.cancel()
            val configuration = retainedConfigurationFragment() ?: ConfigurationFragment()
            configuration.renderDuplicateBrowse(session.state.value.browse)
            updateBottomBarVisibility(configuration)
            if (source is GroupFragment) {
                displayFragment(configuration, keepGroupForDuplicateBrowse = true)
            }
        }
    }

    internal fun onDuplicateGroupSettled(match: DuplicateGroupScanner.Match, id: Long): DuplicateGroupSession.Browse? {
        val session = duplicateGroupSession
        val browse = session.state.value.browse ?: return null
        if (browse.match !== match) return null
        if (id == browse.groupId) return browse
        return if (session.beginBrowse(match, id, browse.previousGroupId)) session.state.value.browse else null
    }

    internal fun returnToDuplicateResults(): Boolean {
        if (activeToolbarFragment() !is ConfigurationFragment || duplicateGroupSession.state.value.browse == null ||
            supportFragmentManager.isStateSaved || isFinishing || isDestroyed) return false
        duplicateGroupLookup?.cancel()
        duplicateGroupSession.finishBrowse(returnToResults = true) ?: return false
        retainedConfigurationFragment()?.invalidateReviewActions(null)
        val groups = supportFragmentManager.findFragmentByTag(TAG_SECONDARY_FRAGMENT) as? GroupFragment ?: GroupFragment()
        displayFragment(groups) {
            if (activeToolbarFragment() === groups) completeDuplicateResultReturn()
        }
        return true
    }

    private fun completeDuplicateResultReturn() {
        // Keep the outgoing Configuration scoped to its duplicate cluster until it has faded out.
        if (!duplicateGroupSession.pendingResultReturn) return
        retainedConfigurationFragment()?.renderDuplicateBrowse(null)
        duplicateGroupSession.resumeResults()
    }

    private fun abandonDuplicateBrowse() {
        duplicateGroupLookup?.cancel()
        duplicateGroupSession.finishBrowse(returnToResults = false)
        retainedConfigurationFragment()?.renderDuplicateBrowse(null)
    }

    private fun activeToolbarFragment(): ToolbarFragment? {
        val secondary = supportFragmentManager.findFragmentByTag(TAG_SECONDARY_FRAGMENT) as? ToolbarFragment
        if (secondary != null && !secondary.isHidden) return secondary
        val config = retainedConfigurationFragment()
        if (config != null && !config.isHidden) return config
        return supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ToolbarFragment
    }


    private fun pageOrder(fragment: ToolbarFragment?): Int {
        val id = when (fragment) {
            is ConfigurationFragment -> R.id.nav_configuration
            is GroupFragment -> R.id.nav_group
            is RouteFragment -> R.id.nav_route
            is SettingsFragment -> R.id.nav_settings
            is LogcatFragment -> R.id.nav_logcat
            is WebviewFragment -> R.id.nav_traffic
            is ToolsFragment -> R.id.nav_tools
            is AboutFragment -> R.id.nav_about
            is BuiltInTemplatesFragment -> R.id.nav_builtin_templates
            else -> return -1
        }
        return (0 until navigationMenu.size()).firstOrNull { navigationMenu.getItem(it).itemId == id } ?: -1
    }

    private fun updateBottomBarVisibility(fragment: androidx.fragment.app.Fragment) {
        binding.vpnControlBar.isVisible = fragment is ConfigurationFragment && !fragment.isBrowsingDuplicates &&
            duplicateGroupSession.state.value.browse == null
    }

    @SuppressLint("CommitTransaction")
    fun displayFragment(
        fragment: ToolbarFragment,
        keepGroupForDuplicateBrowse: Boolean = false,
        afterSlide: (() -> Unit)? = null,
    ) {
        val fm = supportFragmentManager
        if (fm.isStateSaved || isFinishing || isDestroyed) return
        if (navigationCommitPending) {
            // Read the actual committed page before planning hide/remove/show again.
            queuedNavigation = { displayFragment(fragment, keepGroupForDuplicateBrowse, afterSlide) }
            cancelNavigationPopup()
            return
        }
        cancelQueuedNavigation()
        currentNavigationId = when (fragment) {
            is ConfigurationFragment -> R.id.nav_configuration
            is GroupFragment -> R.id.nav_group
            is RouteFragment -> R.id.nav_route
            is SettingsFragment -> R.id.nav_settings
            is WebviewFragment -> R.id.nav_traffic
            is ToolsFragment -> R.id.nav_tools
            is LogcatFragment -> R.id.nav_logcat
            is AboutFragment -> R.id.nav_about
            is BuiltInTemplatesFragment -> R.id.nav_builtin_templates
            else -> currentNavigationId
        }
        refreshNavMenu()
        val generation = ++navigationGeneration
        pageSlideTransition.cancel()
        val outgoing = activeToolbarFragment()
        val tx = fm.beginTransaction().setReorderingAllowed(true)
        val existingConfig = fm.findFragmentByTag(TAG_CONFIGURATION_FRAGMENT) as? ConfigurationFragment
        val existingSecondary = fm.findFragmentByTag(TAG_SECONDARY_FRAGMENT)
        val incoming = if (fragment is ConfigurationFragment) existingConfig ?: fragment else fragment
        fun applyWhenCurrent() {
            if (generation != navigationGeneration || queuedNavigation != null || fm.isStateSaved || isFinishing || isDestroyed ||
                activeToolbarFragment() !== incoming) return
            updateBottomBarVisibility(incoming)
            if (incoming.view?.isAttachedToWindow == true &&
                lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) afterSlide?.invoke()
        }
        if (outgoing === incoming) {
            applyWhenCurrent()
            cancelNavigationPopup()
            return
        }
        val outgoingView = outgoing?.view
        val hasSlide = outgoingView?.isLaidOut == true && outgoingView.isShown &&
            binding.root.isAttachedToWindow && binding.root.windowVisibility == View.VISIBLE && pageMotionEnabled()
        if (hasSlide) {
            val motion = when {
                keepGroupForDuplicateBrowse -> HorizontalPageMotion.PUSH
                duplicateGroupSession.pendingResultReturn && incoming is GroupFragment -> HorizontalPageMotion.POP
                afterSlide != null && incoming is ConfigurationFragment -> HorizontalPageMotion.POP
                else -> HorizontalPageMotion.between(pageOrder(outgoing), pageOrder(incoming))
            }
            val animation = R.animator.page_slide
            tx.setCustomAnimations(animation, animation, animation, animation)
            val commitSlide = pageSlideTransition.prepare(binding.fragmentHolder, motion,
                { it === outgoingView || it === incoming.view }, ::applyWhenCurrent)
            tx.runOnCommit { commitSlide() }
        } else if (afterSlide != null) tx.runOnCommit { applyWhenCurrent() }
        navigationCommitPending = true
        tx.runOnCommit {
            navigationCommitPending = false
            if (queuedNavigation != null && !fm.isStateSaved && !isFinishing && !isDestroyed) {
                binding.root.postOnAnimation(dispatchQueuedNavigation)
            }
        }

        if (fragment is ConfigurationFragment) {
            if (existingSecondary != null) {
                if (keepGroupForDuplicateBrowse && existingSecondary is GroupFragment) tx.hide(existingSecondary)
                else tx.remove(existingSecondary)
            }
            val targetConfig = existingConfig ?: fragment
            if (afterSlide == null || !hasSlide) updateBottomBarVisibility(targetConfig)
            if (existingConfig != null) {
                tx.show(existingConfig)
            } else {
                tx.add(R.id.fragment_holder, fragment, TAG_CONFIGURATION_FRAGMENT)
            }
            tx.commitAllowingStateLoss()
        } else {
            updateBottomBarVisibility(fragment)
            if (existingConfig != null && !existingConfig.isHidden) {
                tx.hide(existingConfig)
            }
            if (existingSecondary === fragment) {
                tx.show(fragment)
            } else {
                if (existingSecondary != null) tx.remove(existingSecondary)
                tx.add(R.id.fragment_holder, fragment, TAG_SECONDARY_FRAGMENT)
            }
            tx.commitAllowingStateLoss()
        }
        cancelNavigationPopup()
    }

    fun displayFragmentWithId(@IdRes id: Int): Boolean {
        pendingGroupJump?.cancel()
        abandonDuplicateBrowse()
        when (id) {
            R.id.nav_configuration -> {
                displayFragment(retainedConfigurationFragment() ?: ConfigurationFragment())
            }

            R.id.nav_group -> displayFragment(GroupFragment())
            R.id.nav_route -> displayFragment(RouteFragment())
            R.id.nav_settings -> displayFragment(SettingsFragment())
            R.id.nav_traffic -> displayFragment(WebviewFragment())
            R.id.nav_tools -> displayFragment(ToolsFragment())
            R.id.nav_logcat -> displayFragment(LogcatFragment())
            R.id.nav_about -> displayFragment(AboutFragment())
            R.id.nav_builtin_templates -> displayFragment(BuiltInTemplatesFragment())

            else -> return false
        }
        currentNavigationId = id
        refreshNavMenu()
        return true
    }

    private fun changeState(
        state: BaseService.State,
        msg: String? = null,
    ) {
        val previousState = renderedServiceState
        renderedServiceState = state
        DataStore.serviceState = state

        if (state != previousState || msg != null) vpnStartPending = false
        if (!state.connected) {
            controlLatencyTest?.cancel()
            controlLatencyTest = null
        }
        renderVpnControl(state, failed = !state.started && msg != null, pendingStart = vpnStartPending)
        (activeToolbarFragment() as? WebviewFragment)
            ?.onProxyServiceStateChanged(state)
        if (state == BaseService.State.Connected && previousState != BaseService.State.Connected) {
            retainedConfigurationFragment()?.onActiveNodeConnectedRefreshIp()
            testControlLatency()
        }
        if (msg != null) snackbar(getString(R.string.vpn_error, msg)).show()
    }

    private fun testControlLatency(isManual: Boolean = false) {
        if (!renderedServiceState.connected || !DataStore.serviceState.connected || controlLatencyTest?.isActive == true) return
        val service = connection.service ?: return
        binding.vpnControlBar.renderLatency(null, checking = true)
        controlLatencyTest = lifecycleScope.launch {
            try {
                val elapsed = withContext(Dispatchers.IO) { service.urlTest() }
                if (connection.service === service && DataStore.serviceState.connected) binding.vpnControlBar.renderLatency(elapsed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (connection.service === service && DataStore.serviceState.connected) {
                    binding.vpnControlBar.renderLatency(null, failed = true)
                    if (isManual) snackbar(getString(R.string.connection_test_error, e.readableMessage)).show()
                }
            }
        }
    }

    private fun renderVpnControl(state: BaseService.State, failed: Boolean = false, pendingStart: Boolean = false) {
        val service = connection.service
        val mode = try { service?.serviceMode } catch (_: RemoteException) { null }
        val proxyOnly = (mode?.takeIf(String::isNotEmpty) ?: DataStore.serviceMode) == Key.MODE_PROXY
        val tunnelReady = if (!state.connected || proxyOnly) true else try {
            service?.isVpnEstablished == true
        } catch (_: RemoteException) { false }
        val visibleState = if (tunnelReady) state else BaseService.State.Stopped
        binding.vpnControlBar.renderState(visibleState, failed || !tunnelReady, pendingStart, proxyOnly,
            canStopService = state.canStop)
    }

    override fun snackbarInternal(text: CharSequence): Snackbar {
        return Snackbar.make(binding.coordinator, text, Snackbar.LENGTH_LONG).apply {
            if (binding.vpnControlBar.isShown) {
                anchorView = binding.vpnControlBar
            }
        }
    }

    override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) {
        changeState(state, msg)
    }

    val connection = SagerConnection(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND, true)
    override fun onServiceConnected(service: ISagerNetService) = changeState(
        try {
            BaseService.State.values()[service.state]
        } catch (_: RemoteException) {
            BaseService.State.Idle
        }
    )

    override fun onServiceDisconnected() {
        vpnStartPending = false
        changeState(BaseService.State.Idle)
    }
    override fun onBinderDied() {
        connection.disconnect(this)
        onServiceDisconnected()
        connection.connect(this, this)
    }

    private val connect = registerForActivityResult(VpnRequestActivity.StartService()) {
        if (it) {
            vpnStartPending = false
            renderVpnControl(renderedServiceState)
            snackbar(R.string.vpn_permission_denied).show()
        }
    }

    // may NOT called when app is in background
    // ONLY do UI update here, write DB in bg process
    override fun cbSpeedUpdate(stats: SpeedDisplayData) {
        if (!renderedServiceState.connected || !DataStore.serviceState.connected) return
        val direct = DataStore.showDirectSpeed && stats.txRateProxy + stats.rxRateProxy < 2048L &&
            stats.txRateDirect + stats.rxRateDirect >= 4096L
        if (direct) binding.vpnControlBar.renderSpeed(stats.txRateDirect, stats.rxRateDirect, direct = true)
        else binding.vpnControlBar.renderSpeed(stats.txRateProxy, stats.rxRateProxy)
    }

    override fun cbTrafficUpdate(data: TrafficData) {
        runOnDefaultDispatcher {
            ProfileManager.postUpdate(data)
        }
    }

    override fun cbSelectorUpdate(id: Long) {
        val old = DataStore.selectedProxy
        DataStore.selectedProxy = id
        DataStore.currentProfile = id
        runOnUiThread {
            if (DataStore.serviceState.connected) {
                retainedConfigurationFragment()?.onActiveNodeConnectedRefreshIp()
                if (old != id) {
                    controlLatencyTest?.cancel()
                    controlLatencyTest = null
                    testControlLatency()
                }
            }
        }
        runOnDefaultDispatcher {
            ProfileManager.postUpdate(old, true)
            ProfileManager.postUpdate(id, true)
        }
    }

    override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {
        when (key) {
            Key.SERVICE_MODE -> onBinderDied()
            Key.PROXY_APPS, Key.BYPASS_MODE, Key.INDIVIDUAL -> {
                if (DataStore.serviceState.canStop) {
                    snackbar(getString(R.string.need_reload)).setAction(R.string.apply) {
                        SagerNet.reloadService()
                    }.show()
                }
            }
        }
    }

    override fun onStart() {
        connection.updateConnectionId(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND)
        super.onStart()
    }

    override fun onStop() {
        cancelNavigationPopup()
        cancelQueuedNavigation()
        navigationGeneration++
        pageSlideTransition.cancel()
        connection.updateConnectionId(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND)
        super.onStop()
    }

    override fun onDestroy() {
        cancelQueuedNavigation()
        pageSlideTransition.cancel()
        super.onDestroy()
        GroupManager.userInterface = null
        DataStore.configurationStore.unregisterChangeListener(this)
        connection.disconnect(this)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && navigationPopup?.isShowing == true) {
            navigationPopup?.dismiss()
            return true
        }
        if (super.onKeyDown(keyCode, event)) return true
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
            showNavigationPopup()
            return true
        }
        if (navigationPopup?.isShowing == true) return false

        val fragment = activeToolbarFragment()
        return fragment != null && fragment.onKeyDown(keyCode, event)
    }

    companion object {
        private const val STATE_NAV_ID = "compact_navigation_id"
        private const val TAG_CONFIGURATION_FRAGMENT = "fragment_configuration"
        private const val TAG_SECONDARY_FRAGMENT = "fragment_secondary"
    }

}
