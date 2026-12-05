package io.nekohasekai.sagernet.ui

import android.net.Uri
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.*
import io.nekohasekai.sagernet.group.GroupClipboardExport
import io.nekohasekai.sagernet.group.GroupDnsManagement
import io.nekohasekai.sagernet.group.GroupYamlExport
import io.nekohasekai.sagernet.group.SubscriptionConfigStore
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.template.BuiltInTemplates
import io.nekohasekai.sagernet.widget.DurableUndoSnackbar
import kotlinx.coroutines.*
import java.io.Writer

/** Stable-ID commands for the tab being held, never DataStore.currentGroup(). */
internal class ConfigurationGroupActions(private val host: ConfigurationFragment) {
    private enum class ExportFormat(val extension: String) { LINKS("txt"), YAML("yaml") }
    private data class PendingExport(val id: Long, val format: ExportFormat, val matches: LongArray?)

    private var pendingExport: PendingExport? = null
    private var preparedYaml: GroupYamlExport.Result? = null
    private val busy = mutableSetOf<Long>()
    private var undo: DurableUndoSnackbar? = null
    private val file = host.registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) {
        onDocument(it, ExportFormat.LINKS)
    }
    private val yamlFile = host.registerForActivityResult(ActivityResultContracts.CreateDocument("application/yaml")) {
        onDocument(it, ExportFormat.YAML)
    }

    private fun onDocument(uri: Uri?, format: ExportFormat) {
        val pending = pendingExport?.takeIf { it.format == format } ?: return
        val prepared = preparedYaml
        pendingExport = null
        preparedYaml = null
        if (uri == null) return
        launchExport {
            if (format == ExportFormat.LINKS) {
                writeDocument(uri) { writer ->
                    nodeLinks(profiles(pending.id, pending.matches)).forEachIndexed { index, link ->
                        if (index > 0) writer.append('\n')
                        writer.write(link)
                    }
                }
            } else {
                val yaml = prepared ?: buildYaml(pending.id, pending.matches)
                if (prepared != null) {
                    writeYaml(uri, yaml)
                } else {
                    // Process recreation restores only the ID and format, so check loss again.
                    confirmYaml(yaml) { launchExport { writeYaml(uri, yaml) } }
                }
            }
        }
    }

    fun restoreState(state: Bundle?) {
        state ?: return
        val id = state.getLong("native.group.export").takeIf { it > 0L } ?: return
        val format = if (state.getBoolean("native.group.export.yaml")) ExportFormat.YAML else ExportFormat.LINKS
        pendingExport = PendingExport(id, format, state.getLongArray("native.group.export.matches"))
    }

    fun saveState(state: Bundle) {
        pendingExport?.let {
            state.putLong("native.group.export", it.id)
            state.putBoolean("native.group.export.yaml", it.format == ExportFormat.YAML)
            state.putLongArray("native.group.export.matches", it.matches)
        }
    }
    fun bindUndo() {
        val activity = host.activity as? MainActivity ?: return
        undo = DurableUndoSnackbar(activity, host.viewLifecycleOwner)
    }

    fun close() {
        undo?.dismiss()
        undo = null
    }

    private fun launchExport(block: suspend () -> Unit) = host.lifecycleScope.launch {
        try { block() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            // Conversion and I/O exceptions may contain node addresses or credentials.
            if (host.isAdded && host.view != null) host.snackbar(R.string.action_export_err).show()
        }
    }

    private fun profiles(id: Long, matches: LongArray?): List<ProxyEntity> {
        check(SagerDatabase.groupDao.getById(id) != null)
        val dao = SagerDatabase.proxyDao
        if (matches == null) return dao.getByGroup(id)
        val out = ArrayList<ProxyEntity>()
        for (start in matches.indices step 128) {
            val ids = matches.asList().subList(start, minOf(start + 128, matches.size))
            val rows = dao.getEntities(ids).filter { it.groupId == id }.associateBy { it.id }
            ids.mapNotNullTo(out) { rows[it] }
        }
        return out
    }

    private fun nodeLinks(rows: List<ProxyEntity>): Sequence<String> =
        rows.asSequence().map { it.toStdLink(compact = true) }.filter(String::isNotBlank)

    private suspend fun buildYaml(id: Long, matches: LongArray?): GroupYamlExport.Result {
        val ctx = host.requireContext().applicationContext
        return withContext(Dispatchers.IO) {
            val group = checkNotNull(SagerDatabase.groupDao.getById(id))
            val stored = SubscriptionConfigStore.read(id)
            check(matches != null || stored != null || !SubscriptionConfigStore.hasSourceFiles(id))
            GroupYamlExport.fromSource(
                stored?.content.takeIf { matches == null },
                readLocalNodes = { profiles(id, matches).map { it.requireBean() } },
                readTemplate = { BuiltInTemplates.read(ctx, BuiltInTemplates.Kind.CONFIG) },
                readConversion = { BuiltInTemplates.read(ctx, BuiltInTemplates.Kind.SCRIPT) },
                parseLink = { parseConfigNodeLinks(it).singleOrNull() },
                sidebandOverrides = GroupDnsManagement.yamlOverrides(group, stored),
            )
        }
    }

    fun toClipboard(id: Long, name: String, matches: LongArray? = null) { launchExport {
        val text = withContext(Dispatchers.IO) {
            GroupClipboardExport.payloadOrNull(matches?.size?.toLong() ?: SagerDatabase.proxyDao.countByGroup(id)) {
                val rows = profiles(id, matches)
                // A subscription update can add rows between the COUNT and the load.
                if (!GroupClipboardExport.canEncode(rows.size.toLong())) null
                else nodeLinks(rows).joinToString("\n")
            }
        }
        if (matches != null && text?.isEmpty() == true) {
            host.snackbar(R.string.group_export_yaml_empty).show()
            return@launchExport
        }
        GroupClipboardExport.deliver(text, openFile = { openDocument(id, name, ExportFormat.LINKS, matches) }) { payload ->
            if (host.isAdded && host.view != null) {
                check(SagerNet.trySetPrimaryClip(payload))
                host.snackbar(R.string.action_export_msg).show()
            }
        }
    } }

    fun toFile(id: Long, name: String, matches: LongArray? = null) { launchExport {
        if (matches != null && withContext(Dispatchers.IO) { profiles(id, matches).isEmpty() }) {
            host.snackbar(R.string.group_export_yaml_empty).show()
            return@launchExport
        }
        openDocument(id, name, ExportFormat.LINKS, matches)
    } }

    fun toYaml(id: Long, name: String, matches: LongArray? = null) { launchExport {
        if (pendingExport != null) return@launchExport
        val yaml = buildYaml(id, matches)
        confirmYaml(yaml) { openDocument(id, name, ExportFormat.YAML, matches, yaml) }
    } }

    private fun confirmYaml(yaml: GroupYamlExport.Result, proceed: () -> Unit) {
        if (!host.isAdded || host.view == null) return
        if (yaml.document != null && yaml.omitted == 0) {
            proceed()
            return
        }
        val dialog = MaterialAlertDialogBuilder(host.requireContext()).setTitle(R.string.group_export_yaml)
        if (yaml.document == null) {
            dialog.setMessage(if (yaml.omitted == 0) R.string.group_export_yaml_empty else R.string.group_export_yaml_unsupported)
                .setPositiveButton(android.R.string.ok, null)
        } else {
            dialog.setMessage(host.getString(R.string.group_export_yaml_partial, yaml.omitted))
                .setPositiveButton(R.string.group_export_yaml_continue) { _, _ -> launchExport { proceed() } }
                .setNegativeButton(android.R.string.cancel, null)
        }
        dialog.show()
    }

    private fun openDocument(id: Long, name: String, format: ExportFormat, matches: LongArray?, yaml: GroupYamlExport.Result? = null) {
        if (pendingExport != null || !host.isAdded || host.view == null) return
        pendingExport = PendingExport(id, format, matches)
        preparedYaml = yaml
        val safeName = name.map { if (it == '/' || it == '\\' || it.isISOControl()) '_' else it }.joinToString("")
        val filename = "profiles_$safeName.${format.extension}"
        try { (if (format == ExportFormat.YAML) yamlFile else file).launch(filename) }
        catch (e: Exception) { pendingExport = null; preparedYaml = null; throw e }
    }

    private suspend fun writeYaml(uri: Uri, yaml: GroupYamlExport.Result) {
        val document = checkNotNull(yaml.document)
        writeDocument(uri) { it.write(document) }
    }

    private suspend fun writeDocument(uri: Uri, render: (Writer) -> Unit) {
        val resolver = host.requireContext().applicationContext.contentResolver
        withContext(Dispatchers.IO) {
            checkNotNull(resolver.openOutputStream(uri, "wt")).bufferedWriter(Charsets.UTF_8).use(render)
        }
        if (host.isAdded && host.view != null) host.snackbar(R.string.action_export_msg).show()
    }
    fun openGroup(id: Long) {
        (host.activity as? MainActivity)?.openGroupAt(id)
    }
    fun clear(group: ProxyGroup) {
        MaterialAlertDialogBuilder(host.requireContext()).setTitle(R.string.confirm)
            .setMessage(R.string.clear_profiles_message)
            .setPositiveButton(R.string.yes) { _, _ -> host.stageGroupClear(group.id) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }
    fun delete(group: ProxyGroup) {
        if (!busy.add(group.id)) return
        host.viewLifecycleOwner.lifecycleScope.launch {
            try {
                val batch = GroupManager.deleteGroupUndoable(group.id)
                if (batch == null) {
                    host.snackbar(R.string.durable_delete_unavailable).show()
                    return@launch
                }
                val message = host.getString(R.string.native_group_deleted, group.displayName())
                if (undo == null) bindUndo()
                // DurableDeleteManager dispatches groupRestored or postReload after committing undo.
                undo?.show(batch, message)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.w(e)
                if (host.view != null) host.snackbar(R.string.durable_delete_unavailable).show()
            } finally { busy.remove(group.id) }
        }
    }
}
