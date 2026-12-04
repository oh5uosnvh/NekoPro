package io.nekohasekai.sagernet.database

import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.SubscriptionUpdater
import io.nekohasekai.sagernet.group.GroupUpdater
import io.nekohasekai.sagernet.group.SubscriptionConfigStore
import io.nekohasekai.sagernet.ipinfo.AddressRedactor
import java.util.concurrent.Callable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import moe.matsuri.nb4a.Protocols

class ProfileCleanupPreview internal constructor(
    val groupId: Long,
    val names: List<String>,
    internal val ids: List<Long>,
    internal val duplicate: Boolean,
) {
    val count: Int get() = ids.size
}

/** IDs keep their original group and, for a cleanup, must still meet its predicate at commit. */
internal data class NodeDeletionTarget(val groupId: Long, val duplicateCleanup: Boolean? = null)

/** Entry points used by the profile, group and route screens. */
object DurableDeleteManager {
    private fun <T> transaction(work: (SagerDatabase, DeleteUndoStore) -> T): T {
        val db = SagerDatabase.instance
        return db.runInTransaction(Callable { work(db, DeleteUndoStore(db.openHelper.writableDatabase, System.currentTimeMillis())) })
    }

    private fun prune(store: DeleteUndoStore) {
        // A deleted group's private file remains at its original path during undo. No live
        // group can use the ID, and the DB snapshot is not removed until file cleanup runs.
        store.expiredGroups().forEach { id ->
            if (store.ids("SELECT id FROM proxy_groups WHERE id = ?", id).isEmpty()) SubscriptionConfigStore.delete(id)
        }
        store.prune()
    }


    private fun activeIds(): Set<Long> {
        val state = DataStore.serviceState
        return if (state.started || state == BaseService.State.Stopping) setOf(DataStore.selectedProxy, DataStore.currentProfile)
        else setOf(DataStore.selectedProxy)
    }

    /** Call within the transaction that will delete these rows. */
    internal fun canDeleteProfiles(db: SagerDatabase, ids: List<Long>): Boolean {
        val store = DeleteUndoStore(db.openHelper.writableDatabase, System.currentTimeMillis())
        return eligible(db, store, ids, activeIds()).size == ids.size
    }

    internal fun eligible(
        db: SagerDatabase, store: DeleteUndoStore, candidates: Collection<Long>, active: Set<Long>,
        removingGroup: Long? = null,
    ): Set<Long> {
        if (candidates.isEmpty()) return emptySet()
        val eligible = candidates.toMutableSet()
        eligible.removeAll(active)
        eligible.removeAll(store.ids("SELECT DISTINCT outbound FROM rules WHERE outbound > 0").toSet())
        val externalGroups = if (removingGroup == null) "" else " AND id != ?"
        val args = listOfNotNull(removingGroup).toTypedArray()
        eligible.removeAll(store.ids("SELECT DISTINCT frontProxy FROM proxy_groups WHERE frontProxy > 0$externalGroups", *args).toSet())
        eligible.removeAll(store.ids("SELECT DISTINCT landingProxy FROM proxy_groups WHERE landingProxy > 0$externalGroups", *args).toSet())

        // A chain deleted with its targets is safe. Any surviving chain keeps its full
        // dependency closure, including a chain retained because another row references it.
        val chains = store.ids("SELECT id FROM proxy_entities WHERE chainBean IS NOT NULL")
            .chunked(DeleteUndoStore.CHUNK).flatMap { db.proxyDao().getEntities(it) }
            .associate { it.id to it.chainBean?.proxies.orEmpty() }
        val retained = ArrayDeque(chains.keys.filter { it !in eligible })
        while (retained.isNotEmpty()) {
            for (id in chains[retained.removeFirst()].orEmpty()) {
                if (eligible.remove(id) && id in chains) retained.addLast(id)
            }
        }
        return eligible
    }

    private inline fun <T> lockGroup(groupId: Long, work: () -> T?): T? {
        if (!GroupUpdater.updating.add(groupId)) return null
        return try { work() } finally { GroupUpdater.updating.remove(groupId) }
    }

    internal suspend fun removeNodes(groupId: Long, ids: Collection<Long>?): DeleteUndoBatch? =
        withContext(Dispatchers.IO + NonCancellable) {
            val batch = lockGroup(groupId) {
                transaction { db, store ->
                    prune(store)
                    removeNodesInTransaction(db, store, groupId, ids, null)
                }
            }
            batch?.also { GroupManager.postMembershipChange(groupId) }
        }

    internal suspend fun previewNodeDeletion(
        ids: Collection<Long>, groupId: Long?, duplicateCleanup: Boolean?,
    ): Map<Long, NodeDeletionTarget> = withContext(Dispatchers.IO) {
        transaction { db, store ->
            val targets = if (groupId != null) {
                ids.associateWith { NodeDeletionTarget(groupId, duplicateCleanup) }
            } else {
                store.nodeGroups(ids).mapValues { (_, group) -> NodeDeletionTarget(group, duplicateCleanup) }
            }
            validatedNodeDeletion(db, store, targets)
        }
    }

    internal fun validatedNodeDeletion(
        db: SagerDatabase, store: DeleteUndoStore, targets: Map<Long, NodeDeletionTarget>,
        active: Set<Long> = activeIds(),
    ): Map<Long, NodeDeletionTarget> {
        val existing = store.nodeGroups(targets.keys)
        val result = mutableMapOf<Long, NodeDeletionTarget>()
        for ((groupId, entries) in targets.entries.groupBy { it.value.groupId }) {
            if (store.ids("SELECT id FROM proxy_groups WHERE id = ?", groupId).isEmpty()) continue
            val cleanupIds = mutableMapOf<Boolean, Set<Long>>()
            val candidates = entries.filter { (id, target) ->
                existing[id] == groupId && (target.duplicateCleanup?.let { duplicate ->
                    id in cleanupIds.getOrPut(duplicate) { cleanupCandidates(db, store, groupId, duplicate, active).ids.toSet() }
                } ?: true)
            }
            // Keep the existing per-group reference policy; each archived group batch remains restorable.
            val removable = eligible(db, store, candidates.map { it.key }, active)
            candidates.forEach { if (it.key in removable) result[it.key] = it.value }
        }
        return result
    }

    /** Called only when the node Snackbar is dismissed without Undo, or its view is torn down. */
    internal suspend fun commitNodeDeletion(targets: Map<Long, NodeDeletionTarget>): Set<Long> =
        withContext(Dispatchers.IO + NonCancellable) {
            val groups = targets.values.mapTo(sortedSetOf()) { it.groupId }
            val locked = mutableSetOf<Long>()
            val removed = try {
                for (group in groups) if (GroupUpdater.updating.add(group)) locked.add(group)
                transaction { db, store ->
                    prune(store)
                    applyNodeDeletion(db, store, targets.filterValues { it.groupId in locked })
                }
            } finally {
                for (group in locked) GroupUpdater.updating.remove(group)
            }
            removed.values.map { it.groupId }.distinct().forEach { GroupManager.postMembershipChange(it) }
            removed.keys
        }

    internal fun applyNodeDeletion(
        db: SagerDatabase, store: DeleteUndoStore, targets: Map<Long, NodeDeletionTarget>,
        active: Set<Long> = activeIds(),
    ): Map<Long, NodeDeletionTarget> {
        val valid = validatedNodeDeletion(db, store, targets, active)
        for ((group, entries) in valid.entries.groupBy { it.value.groupId }) {
            store.removeNodes(DeleteKind.NODES, group, entries.map { it.key })
        }
        return valid
    }

    private fun removeNodesInTransaction(
        db: SagerDatabase, store: DeleteUndoStore, groupId: Long, ids: Collection<Long>?, cleanup: ProfileCleanupPreview?,
    ): DeleteUndoBatch? {
        if (store.ids("SELECT id FROM proxy_groups WHERE id = ?", groupId).isEmpty()) return null
        val active = activeIds()
        val candidates = when {
            cleanup != null -> cleanupCandidates(db, store, groupId, cleanup.duplicate, active).ids
                .toHashSet().let { latest -> cleanup.ids.filter { it in latest } }
            else -> {
                val existing = store.ids("SELECT id FROM proxy_entities WHERE groupId = ?", groupId)
                if (ids == null) existing else ids.toHashSet().let { requested -> existing.filter { it in requested } }
            }
        }
        val kind = if (ids == null && cleanup == null) DeleteKind.CLEAR_GROUP else DeleteKind.NODES
        // Intersecting the preview can leave another candidate alive. Recheck its references.
        val removable = eligible(db, store, candidates, active)
        return store.removeNodes(kind, groupId, removable)
    }

    internal suspend fun removeGroup(groupId: Long): DeleteUndoBatch? = withContext(Dispatchers.IO + NonCancellable) {
        val removed = lockGroup(groupId) {
            transaction { db, store ->
                prune(store)
                val group = db.groupDao().getById(groupId) ?: return@transaction null
                if (group.ungrouped) return@transaction null
                val ids = store.ids("SELECT id FROM proxy_entities WHERE groupId = ?", groupId)
                if (eligible(db, store, ids, activeIds(), removingGroup = groupId).size != ids.size) return@transaction null
                val groups = db.groupDao().allGroups()
                val visible = groups.filterNot {
                    groups.size > 1 && it.ungrouped && db.proxyDao().countByGroup(it.id) == 0L
                }.map { it.id }
                val fallback = groupAfterRemoval(visible, groupId, groupId)
                store.removeGroup(groupId) to fallback
            }
        }
        removed?.first?.also {
            if (DataStore.selectedGroup == groupId) {
                val fallback = removed.second
                if (fallback == null) DataStore.currentGroup() else DataStore.selectedGroup = fallback
            }
            GroupManager.iterator { groupRemoved(groupId) }
            SubscriptionUpdater.reconfigureUpdater()
        }
    }

    internal suspend fun removeRule(ruleId: Long): DeleteUndoBatch? = withContext(Dispatchers.IO + NonCancellable) {
        val batch = transaction { db, store ->
            prune(store)
            db.rulesDao().getById(ruleId)?.let(store::removeRule)
        }
        batch?.also { ProfileManager.ruleIterator { onRemoved(ruleId) } }
    }

    suspend fun undo(batchId: Long): Boolean = withContext(Dispatchers.IO + NonCancellable) {
        val pending = transaction { _, store -> prune(store); store.get(batchId) } ?: return@withContext false
        fun restore(): Boolean = transaction { _, store ->
            val (batch, kind) = store.get(batchId) ?: return@transaction false
            store.restore(batch, kind)
        }
        val (batch, kind) = pending
        val restored = if (kind == DeleteKind.ROUTES) restore() else lockGroup(batch.groupId, ::restore) == true
        if (!restored) return@withContext false
        when (kind) {
            DeleteKind.GROUP -> {
                SagerDatabase.groupDao.getById(batch.groupId)?.let { group ->
                    GroupManager.iterator { groupRestored(group) }
                }
                SubscriptionUpdater.reconfigureUpdater()
            }
            DeleteKind.NODES, DeleteKind.CLEAR_GROUP -> GroupManager.postMembershipChange(batch.groupId)
            DeleteKind.ROUTES -> ProfileManager.ruleIterator { onRestored() }
        }
        true
    }

    internal data class Candidates(val ids: List<Long>, val names: List<String> = emptyList())

    internal fun cleanupCandidates(
        db: SagerDatabase, store: DeleteUndoStore, groupId: Long, duplicate: Boolean, active: Set<Long>,
        hideAddress: Boolean? = null,
    ): Candidates {
        if (!duplicate) {
            val ids = store.ids("SELECT id FROM proxy_entities WHERE groupId = ? AND status NOT IN (0, 1) ORDER BY userOrder, id", groupId)
            return Candidates(eligible(db, store, ids, active).toList())
        }

        val seen = HashSet<String>()
        val ids = mutableListOf<Long>()
        val profilesInOrder = store.ids("SELECT id FROM proxy_entities WHERE groupId = ? ORDER BY userOrder, id", groupId)
        for (chunk in profilesInOrder.chunked(DeleteUndoStore.CHUNK)) {
            val profiles = db.proxyDao().getEntities(chunk).associateBy { it.id }
            for (id in chunk) {
                val profile = profiles[id] ?: continue
                // This is the original equality key, including ConfigBean's raw-content rule.
                val key = Protocols.Deduplication(profile.requireBean(), profile.displayType()).hash()
                if (!seen.add(key)) ids.add(id)
            }
        }
        val removable = eligible(db, store, ids, active)
        val ordered = ids.filter { it in removable }
        val names = if (hideAddress == null || ordered.isEmpty()) emptyList() else {
            val sample = ordered.take(50)
            val profiles = db.proxyDao().getEntities(sample).associateBy { it.id }
            sample.mapNotNull { id -> profiles[id]?.let { AddressRedactor.beanTitle(it.requireBean(), hideAddress) } }
        }
        return Candidates(ordered, names)
    }

    internal suspend fun preview(groupId: Long, duplicate: Boolean, hideAddress: Boolean?) = withContext(Dispatchers.IO) {
        transaction { db, store ->
            val result = cleanupCandidates(db, store, groupId, duplicate, activeIds(), hideAddress)
            ProfileCleanupPreview(groupId, result.names, result.ids, duplicate)
        }
    }

    internal suspend fun applyCleanup(preview: ProfileCleanupPreview): DeleteUndoBatch? = withContext(Dispatchers.IO + NonCancellable) {
        val groupId = preview.groupId
        val batch = lockGroup(groupId) {
            transaction { db, store ->
                prune(store)
                removeNodesInTransaction(db, store, groupId, null, preview)
            }
        }
        batch?.also { GroupManager.postMembershipChange(groupId) }
    }
}
