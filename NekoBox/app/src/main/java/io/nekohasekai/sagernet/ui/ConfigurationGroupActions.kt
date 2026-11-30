package io.nekohasekai.sagernet.ui

import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.*
import io.nekohasekai.sagernet.ktx.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Stable-ID commands for the tab being held, never DataStore.currentGroup(). */
internal class ConfigurationGroupActions(private val host: ConfigurationFragment) {
    private var pendingExport: Long? = null
    private val busy = mutableSetOf<Long>()
    private val access = Mutex()
    private data class Snapshot(val group: ProxyGroup, val nodes: List<ProxyEntity>,
        val config: io.nekohasekai.sagernet.group.StoredSubscriptionConfig?)
    private val file = host.registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val id = pendingExport
        pendingExport = null
        if (uri != null && id != null) launch {
            val ctx = host.requireContext().applicationContext
            withContext(Dispatchers.IO) {
                checkNotNull(ctx.contentResolver.openOutputStream(uri)).bufferedWriter().use { writer ->
                    links(id).forEachIndexed { index, link ->
                        if (index > 0) writer.append('\n')
                        writer.append(link)
                    }
                }
            }
            host.snackbar(R.string.action_export_msg).show()
        }
    }
    fun restoreState(state: Bundle?) { pendingExport = state?.getLong("native.group.export")?.takeIf { it > 0L } }
    fun saveState(state: Bundle) { pendingExport?.let { state.putLong("native.group.export", it) } }
    fun close() = Unit // SAF request and commands belong to the fragment, not a transient popup.
    private fun launch(block: suspend () -> Unit) = host.lifecycleScope.launch {
        try { block() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            Logs.w(e)
            if (host.isAdded && host.view != null) host.snackbar(R.string.action_export_err).show()
        }
    }
    private fun links(id: Long): List<String> {
        check(SagerDatabase.groupDao.getById(id) != null)
        return SagerDatabase.proxyDao.getByGroup(id).map { it.toStdLink(compact = true) }
    }
    fun toClipboard(id: Long) { launch {
        val text = withContext(Dispatchers.IO) { links(id).joinToString("\n") }
        if (text.toByteArray().size > 192 * 1024) {
            toFile(id, "export")
        } else {
            check(SagerNet.trySetPrimaryClip(text))
            host.snackbar(R.string.action_export_msg).show()
        }
    } }
    fun toFile(id: Long, name: String) {
        if (pendingExport != null) return
        pendingExport = id
        try { file.launch("profiles_${name}.txt") }
        catch (e: Exception) { pendingExport = null; throw e }
    }
    fun openGroup(id: Long) {
        val activity = host.activity as? MainActivity ?: return
        val page = GroupFragment()
        activity.displayFragment(page)
        host.lifecycleScope.launch {
            repeat(60) {
                if (page.isAdded && !page.isHidden && page.view != null) {
                    val list = page.view?.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.group_list)
                    val adapter = list?.adapter
                    val position = if (adapter == null) -1 else (0 until adapter.itemCount).firstOrNull {
                        adapter.getItemId(it) == id
                    } ?: -1
                    if (position >= 0) { list?.smoothScrollToPosition(position); return@launch }
                }
                delay(50)
            }
        }
    }
    fun clear(group: ProxyGroup) {
        MaterialAlertDialogBuilder(host.requireContext()).setTitle(R.string.confirm)
            .setMessage(R.string.clear_profiles_message)
            .setPositiveButton(R.string.yes) { _, _ -> mutate(group, delete = false) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }
    fun delete(group: ProxyGroup) = mutate(group, delete = true)
    private fun mutate(group: ProxyGroup, delete: Boolean) {
        if (!busy.add(group.id)) return
        launch {
            try {
                val selected = DataStore.selectedProxy
                val snapshot = withContext(Dispatchers.IO) { access.withLock {
                    val fresh = SagerDatabase.groupDao.getById(group.id) ?: return@withLock null
                    val nodes = SagerDatabase.proxyDao.getByGroup(group.id)
                    val config = if (delete) io.nekohasekai.sagernet.group.SubscriptionConfigStore.read(group.id) else null
                    if (delete) GroupManager.deleteGroup(group.id) else GroupManager.clearGroup(group.id)
                    Snapshot(fresh, nodes, config)
                } } ?: return@launch
                if (host.view == null) return@launch
                host.snackbar(host.getString(if (delete) R.string.native_group_deleted else R.string.native_group_cleared,
                    snapshot.group.displayName())).setDuration(Snackbar.LENGTH_LONG).setAction(R.string.undo) {
                    launch {
                        withContext(Dispatchers.IO) { access.withLock {
                            var restored = false
                            SagerDatabase.instance.runInTransaction {
                                val exists = SagerDatabase.groupDao.getById(group.id)
                                if (delete && exists != null || !delete && exists == null) return@runInTransaction
                                if (delete) SagerDatabase.groupDao.createGroup(snapshot.group)
                                val missing = snapshot.nodes.filter { SagerDatabase.proxyDao.getById(it.id) == null }
                                if (missing.isNotEmpty()) SagerDatabase.proxyDao.insert(missing)
                                restored = true
                            }
                            if (restored) {
                                snapshot.config?.let { config ->
                                    io.nekohasekai.sagernet.group.SubscriptionConfigStore.save(group.id, config.content, config.userAgent)
                                }
                                if (delete) {
                                    GroupManager.iterator { groupAdd(snapshot.group) }
                                    io.nekohasekai.sagernet.bg.SubscriptionUpdater.reconfigureUpdater()
                                }
                                if (DataStore.selectedProxy == 0L && snapshot.nodes.any { it.id == selected }) DataStore.selectedProxy = selected
                                GroupManager.postReload(group.id)
                            }
                        } }
                        if (host.isAdded && host.view != null) host.adapter.reload()
                    }
                }.show()
            } finally { busy.remove(group.id) }
        }
    }
}
