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

    suspend fun latest(scope: DeleteUndoScope, groupId: Long? = null): DeleteUndoBatch? = withContext(Dispatchers.IO) {
        transaction { _, store ->
            prune(store)
            store.latest(scope, groupId)
        }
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
            batch?.also { GroupManager.postReload(groupId) }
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
            DeleteKind.NODES, DeleteKind.CLEAR_GROUP -> GroupManager.postReload(batch.groupId)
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
        batch?.also { GroupManager.postReload(groupId) }
    }
}
