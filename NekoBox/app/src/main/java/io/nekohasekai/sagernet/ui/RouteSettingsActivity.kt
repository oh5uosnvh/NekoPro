package io.nekohasekai.sagernet.ui

import android.app.Activity
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.os.Parcelable
import android.text.InputType
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.component1
import androidx.activity.result.component2
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.LayoutRes
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.lifecycle.lifecycleScope
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceDataStore
import androidx.preference.PreferenceFragmentCompat
import com.github.shadowsocks.plugin.Empty
import com.github.shadowsocks.plugin.fragment.AlertDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.nekohasekai.sagernet.database.DefaultRouteCatalog
import io.nekohasekai.sagernet.database.RemoteRouteUpdater
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.database.preference.OnPreferenceDataStoreChangeListener
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.utils.PackageCache
import io.nekohasekai.sagernet.widget.AppListPreference
import io.nekohasekai.sagernet.widget.ListListener
import io.nekohasekai.sagernet.widget.OutboundPreference
import kotlinx.parcelize.Parcelize
import moe.matsuri.nb4a.ui.EditConfigPreference

@Suppress("UNCHECKED_CAST")
class RouteSettingsActivity(
    @LayoutRes resId: Int = R.layout.layout_settings_activity,
) : ThemedActivity(resId),
    OnPreferenceDataStoreChangeListener {

    fun init(packageName: String?) {
        RuleEntity().apply {
            if (!packageName.isNullOrBlank()) {
                packages = setOf(packageName)
                name = app.getString(R.string.route_for, PackageCache.loadLabel(packageName))
            }
        }.init()
    }

    fun RuleEntity.init() {
        DataStore.routeName = name
        ruleUrl = sourceUrl.ifBlank { DefaultRouteCatalog.defaultSourceUrl(builtinKey) }
        DataStore.serverConfig = config
        DataStore.routeDomain = domains
        DataStore.routeIP = ip
        DataStore.routePort = port
        DataStore.routeSourcePort = sourcePort
        DataStore.routeNetwork = network
        DataStore.routeSource = source
        DataStore.routeProtocol = protocol
        DataStore.routeOutboundRule = outbound
        DataStore.routeOutbound = when (outbound) {
            0L -> 0
            -1L -> 1
            -2L -> 2
            else -> 3
        }
        DataStore.routePackages = packages.joinToString("\n")
    }

    fun RuleEntity.serialize() {
        name = DataStore.routeName
        if (!hasCatalogSource) {
            config = DataStore.serverConfig
        }
        if (!hasCatalogSource && (!hasDownloadedCriteria || ruleUrl.isBlank())) {
            domains = DataStore.routeDomain
            ip = DataStore.routeIP
        }
        port = DataStore.routePort
        sourcePort = DataStore.routeSourcePort
        network = DataStore.routeNetwork
        source = DataStore.routeSource
        protocol = DataStore.routeProtocol
        outbound = when (DataStore.routeOutbound) {
            0 -> 0L
            1 -> -1L
            2 -> -2L
            else -> DataStore.routeOutboundRule
        }
        packages = DataStore.routePackages.split("\n").filter { it.isNotBlank() }.toSet()

        if (DataStore.editingId == 0L) {
            enabled = true
        }
    }

    private lateinit var editConfigPreference: EditConfigPreference
    private lateinit var ruleUrlPreference: EditTextPreference
    private var refreshRuleUrl = false
    private var saveJob: Job? = null
    private var ruleUrl: String
        get() = DataStore.profileCacheStore.getString(RULE_URL_KEY).orEmpty()
        set(value) = DataStore.profileCacheStore.putString(RULE_URL_KEY, value)

    private fun hasRuleContent(): Boolean {
        return DataStore.routeDomain.isNotBlank() ||
            DataStore.routeIP.isNotBlank() ||
            DataStore.routePort.isNotBlank() ||
            DataStore.routeSourcePort.isNotBlank() ||
            DataStore.routeNetwork.isNotBlank() ||
            DataStore.routeSource.isNotBlank() ||
            DataStore.routeProtocol.isNotBlank() ||
            DataStore.routePackages.isNotBlank() ||
            DataStore.serverConfig.isNotBlank()
    }

    fun needSave(): Boolean {
        return refreshRuleUrl || DataStore.dirty || (DataStore.editingId == 0L && hasRuleContent())
    }

    fun PreferenceFragmentCompat.createPreferences(rootKey: String?) {
        setPreferencesFromResource(R.xml.route_preferences, rootKey)

        editConfigPreference = findPreference(Key.SERVER_CONFIG)!!
        val edited = SagerDatabase.rulesDao.getById(DataStore.editingId)
        fun updateCriteriaAvailability(url: String) {
            val ownsCriteria = edited?.hasCatalogSource == true ||
                (edited?.hasDownloadedCriteria == true && url.isNotBlank())
            findPreference<Preference>(Key.ROUTE_DOMAIN)?.isEnabled = !ownsCriteria
            findPreference<Preference>(Key.ROUTE_IP)?.isEnabled = !ownsCriteria
            editConfigPreference.isEnabled = edited?.hasCatalogSource != true
        }

        updateCriteriaAvailability(ruleUrl)
        ruleUrlPreference = findPreference(RULE_URL_KEY)!!
        ruleUrlPreference.apply {
            setOnBindEditTextListener {
                it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                it.setSingleLine(true)
            }
            setOnPreferenceChangeListener { _, value ->
                val url = value.toString().trim()
                if (url.isNotEmpty() && !RemoteRouteUpdater.isValidSourceUrl(url)) {
                    Toast.makeText(requireContext(), R.string.route_rule_url_invalid, Toast.LENGTH_LONG).show()
                    return@setOnPreferenceChangeListener false
                }
                // Confirming an unchanged URL explicitly requests a refresh on Apply.
                refreshRuleUrl = true
                updateCriteriaAvailability(url)
                true
            }
        }
    }

    override fun onResume() {
        super.onResume()

        if (::editConfigPreference.isInitialized) {
            editConfigPreference.notifyChanged()
        }
    }

    val selectProfileForAdd = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { (resultCode, data) ->
        if (resultCode == Activity.RESULT_OK) runOnDefaultDispatcher {
            val profile = ProfileManager.getProfile(
                data!!.getLongExtra(
                    ProfileSelectActivity.EXTRA_PROFILE_ID, 0
                )
            ) ?: return@runOnDefaultDispatcher
            DataStore.routeOutboundRule = profile.id
            onMainDispatcher {
                outbound.value = "3"
            }
        }
    }

    val selectAppList = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { (_, _) ->
        apps.postUpdate()
    }

    lateinit var outbound: OutboundPreference
    lateinit var apps: AppListPreference

    fun PreferenceFragmentCompat.viewCreated(view: View, savedInstanceState: Bundle?) {
        outbound = findPreference(Key.ROUTE_OUTBOUND)!!
        apps = findPreference(Key.ROUTE_PACKAGES)!!

        outbound.setOnPreferenceChangeListener { _, newValue ->
            if (newValue.toString() == "3") {
                selectProfileForAdd.launch(
                    Intent(
                        this@RouteSettingsActivity, ProfileSelectActivity::class.java
                    )
                )
                false
            } else {
                true
            }
        }

        apps.setOnPreferenceClickListener {
            selectAppList.launch(
                Intent(
                    this@RouteSettingsActivity, AppListActivity::class.java
                )
            )
            true
        }
    }

    fun displayPreferenceDialog(preference: Preference): Boolean {
        return false
    }

    class UnsavedChangesDialogFragment : AlertDialogFragment<Empty, Empty>() {
        override fun AlertDialog.Builder.prepare(listener: DialogInterface.OnClickListener) {
            setTitle(R.string.unsaved_changes_prompt)
            setPositiveButton(R.string.yes) { _, _ ->
                (requireActivity() as RouteSettingsActivity).requestSave()
            }
            setNegativeButton(R.string.no) { _, _ ->
                requireActivity().finish()
            }
            setNeutralButton(android.R.string.cancel, null)
        }
    }

    @Parcelize
    data class ProfileIdArg(val ruleId: Long) : Parcelable
    class DeleteConfirmationDialogFragment : AlertDialogFragment<ProfileIdArg, Empty>() {
        override fun AlertDialog.Builder.prepare(listener: DialogInterface.OnClickListener) {
            setTitle(R.string.delete_route_prompt)
            setPositiveButton(R.string.yes) { _, _ ->
                runOnDefaultDispatcher {
                    ProfileManager.deleteRule(arg.ruleId)
                }
                requireActivity().finish()
            }
            setNegativeButton(R.string.no, null)
        }
    }

    companion object {
        const val EXTRA_ROUTE_ID = "id"
        const val EXTRA_PACKAGE_NAME = "pkg"
        private const val RULE_URL_KEY = "routeRuleUrl"
        private const val REFRESH_RULE_URL = "refreshRuleUrl"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        refreshRuleUrl = savedInstanceState?.getBoolean(REFRESH_RULE_URL) ?: false
        super.onCreate(savedInstanceState)
        if (ConfigurationEditorMotion.isEntry(this)) onBackPressedDispatcher.addCallback(this) { onSupportNavigateUp() }
        setSupportActionBar(findViewById(R.id.toolbar))
        supportActionBar?.apply {
            setTitle(R.string.cag_route)
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.ic_navigation_close)
        }

        if (savedInstanceState == null || childFragment() == null) {
            val editingId = intent.getLongExtra(EXTRA_ROUTE_ID, 0L)
            DataStore.editingId = editingId
            runOnDefaultDispatcher {
                if (editingId == 0L) {
                    init(intent.getStringExtra(EXTRA_PACKAGE_NAME))
                } else {
                    val ruleEntity = SagerDatabase.rulesDao.getById(editingId)
                    if (ruleEntity == null) {
                        onMainDispatcher {
                            finish()
                        }
                        return@runOnDefaultDispatcher
                    }
                    ruleEntity.init()
                }

                onMainDispatcher {
                    if (isFinishing || isDestroyed || supportFragmentManager.isStateSaved) {
                        return@onMainDispatcher
                    }
                    supportFragmentManager.beginTransaction()
                        .replace(R.id.settings, MyPreferenceFragmentCompat())
                        .commit()

                    DataStore.dirty = false
                    DataStore.profileCacheStore.registerChangeListener(this@RouteSettingsActivity)
                }
            }


        } else {
            DataStore.profileCacheStore.registerChangeListener(this)
        }

    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(REFRESH_RULE_URL, refreshRuleUrl)
        super.onSaveInstanceState(outState)
    }

    private fun requestSave() {
        if (!::ruleUrlPreference.isInitialized || saveJob?.isActive == true) return
        saveJob = lifecycleScope.launch {
            try {
                saveAndExit()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                Toast.makeText(this@RouteSettingsActivity, R.string.route_edit_save_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    private suspend fun saveAndExit() {
        val editingId = DataStore.editingId
        if (editingId != intent.getLongExtra(EXTRA_ROUTE_ID, 0L)) return
        val enteredUrl = ruleUrl.trim()
        if (editingId == 0L && enteredUrl.isEmpty() && !hasRuleContent()) {
            MaterialAlertDialogBuilder(this).setTitle(R.string.empty_route)
                .setMessage(R.string.empty_route_notice)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        if (!needSave()) {
            finish()
            return
        }

        val original = if (editingId == 0L) null else withContext(Dispatchers.IO) {
            checkNotNull(SagerDatabase.rulesDao.getById(editingId))
        }
        val defaultUrl = DefaultRouteCatalog.defaultSourceUrl(original?.builtinKey.orEmpty())
        val effectiveUrl = enteredUrl.ifBlank { defaultUrl }
        val oldUrl = original?.sourceUrl.orEmpty().ifBlank { defaultUrl }
        val needsDownload = effectiveUrl.isNotEmpty() && (refreshRuleUrl || effectiveUrl != oldUrl)
        val result = if (needsDownload) {
            val dialog = MaterialAlertDialogBuilder(this).setMessage(R.string.route_updating)
                .setNegativeButton(android.R.string.cancel) { _, _ -> saveJob?.cancel() }
                .setOnCancelListener { saveJob?.cancel() }
                .show()
            try {
                RemoteRouteUpdater.download(effectiveUrl)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                MaterialAlertDialogBuilder(this).setMessage(R.string.route_rule_download_failed)
                    .setPositiveButton(android.R.string.ok, null).show()
                return
            } finally {
                dialog.dismiss()
            }
        } else null

        check(DataStore.editingId == editingId && !isFinishing)
        fun RuleEntity.saveDraft() {
            serialize()
            if (result != null) {
                RemoteRouteUpdater.applyResult(this, effectiveUrl, result)
            } else if (effectiveUrl.isEmpty() && sourceUrl.isNotEmpty()) {
                // Detach a non-catalog list, keeping its criteria as ordinary editable fields.
                sourceUrl = ""
                cachedRuleCount = 0
                skippedRuleCount = 0
                subscriptionState = ""
                lastUpdateError = ""
            }
        }

        withContext(Dispatchers.IO) {
            if (original == null) {
                ProfileManager.createRule(RuleEntity().apply { saveDraft() })
            } else {
                lateinit var saved: RuleEntity
                SagerDatabase.instance.runInTransaction {
                    saved = checkNotNull(SagerDatabase.rulesDao.getById(editingId))
                    check(saved.builtinKey == original.builtinKey && saved.sourceUrl == original.sourceUrl)
                    saved.saveDraft()
                    SagerDatabase.rulesDao.updateRule(saved)
                }
                ProfileManager.ruleIterator { onUpdated(saved) }
            }
        }
        if (editingId == 0L && intent.hasExtra(EXTRA_PACKAGE_NAME)) setResult(RESULT_OK, Intent())
        finish()

    }

    private fun childFragment(): MyPreferenceFragmentCompat? =
        supportFragmentManager.findFragmentById(R.id.settings) as? MyPreferenceFragmentCompat

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.profile_config_menu, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            return onSupportNavigateUp()
        }
        return childFragment()?.onOptionsItemSelected(item) == true || super.onOptionsItemSelected(item)
    }

    override fun onBackPressed() {
        if (saveJob?.isActive == true) return
        if (needSave()) {
            UnsavedChangesDialogFragment().apply { key() }.show(supportFragmentManager, null)
        } else super.onBackPressed()
    }

    override fun onSupportNavigateUp(): Boolean {
        if (saveJob?.isActive == true) return true
        if (needSave()) {
            UnsavedChangesDialogFragment().apply { key() }.show(supportFragmentManager, null)
        } else if (ConfigurationEditorMotion.isEntry(this) || !super.onSupportNavigateUp()) {
            finish()
        }
        return true
    }

    override fun onDestroy() {
        DataStore.profileCacheStore.unregisterChangeListener(this)
        super.onDestroy()
    }

    override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {
        if (key != Key.PROFILE_DIRTY) {
            DataStore.dirty = true
        }
    }

    class MyPreferenceFragmentCompat : Pre26PreferenceFragment() {

        var activity: RouteSettingsActivity? = null

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            preferenceManager.preferenceDataStore = DataStore.profileCacheStore
            try {
                activity = (requireActivity() as RouteSettingsActivity).apply {
                    createPreferences(rootKey)
                }
            } catch (e: Exception) {
                Toast.makeText(
                    SagerNet.application,
                    "Error on createPreferences, please try again.",
                    Toast.LENGTH_SHORT
                ).show()
                Logs.e(e)
            }
        }

        override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
            super.onViewCreated(view, savedInstanceState)

            ViewCompat.setOnApplyWindowInsetsListener(listView, ListListener)

            activity?.apply {
                viewCreated(view, savedInstanceState)
            }
        }

        override fun onOptionsItemSelected(item: MenuItem): Boolean {
            if (activity?.saveJob?.isActive == true &&
                (item.itemId == R.id.action_delete || item.itemId == R.id.action_apply)
            ) return true

            return when (item.itemId) {
                R.id.action_delete -> {
                    if (DataStore.editingId == 0L) {
                        requireActivity().finish()
                    } else {
                        DeleteConfirmationDialogFragment().apply {
                            arg(ProfileIdArg(DataStore.editingId))
                            key()
                        }.show(parentFragmentManager, null)
                    }
                    true
                }

                R.id.action_apply -> {
                    activity?.requestSave()
                    true
                }

                else -> false
            }
        }

        override fun onDisplayPreferenceDialog(preference: Preference) {
            activity?.apply {
                if (displayPreferenceDialog(preference)) return
            }
            super.onDisplayPreferenceDialog(preference)
        }

    }

    object PasswordSummaryProvider : Preference.SummaryProvider<EditTextPreference> {

        override fun provideSummary(preference: EditTextPreference): CharSequence {
            val text = preference.text
            return if (text.isNullOrBlank()) {
                preference.context.getString(androidx.preference.R.string.not_set)
            } else {
                "\u2022".repeat(text.length)
            }
        }

    }

}
