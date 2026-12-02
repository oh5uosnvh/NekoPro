package io.nekohasekai.sagernet.ui

import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.*
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.widget.DurableUndoSnackbar
import kotlinx.coroutines.*

/** Stable-ID commands for the tab being held, never DataStore.currentGroup(). */
internal class ConfigurationGroupActions(private val host: ConfigurationFragment) {
    private var pendingExport: Long? = null
    private val busy = mutableSetOf<Long>()
    private var undo: DurableUndoSnackbar? = null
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
    fun bindUndo() {
        val activity = host.activity as? MainActivity ?: return
        undo = DurableUndoSnackbar(activity, host.viewLifecycleOwner).also { snackbar ->
            snackbar.restore(DeleteUndoScope.GROUPS, onRestored = ::reloadGroups)
        }
    }

    fun close() {
        undo?.dismiss()
        undo = null
    }

    private fun reloadGroups() {
        if (host.isAdded && host.view != null) host.adapter.reload()
    }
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
        (host.activity as? MainActivity)?.openGroupAt(id)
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
        host.viewLifecycleOwner.lifecycleScope.launch {
            try {
                val batch = if (delete) GroupManager.deleteGroupUndoable(group.id)
                    else GroupManager.clearGroupUndoable(group.id)
                if (batch == null) {
                    host.snackbar(R.string.durable_delete_unavailable).show()
                    return@launch
                }
                val message = if (delete) host.getString(R.string.native_group_deleted, group.displayName()) else null
                if (undo == null) bindUndo()
                undo?.show(batch, message, onRestored = ::reloadGroups)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.w(e)
                if (host.view != null) host.snackbar(R.string.durable_delete_unavailable).show()
            } finally { busy.remove(group.id) }
        }
    }
}
