package io.nekohasekai.sagernet.group

import androidx.room.withTransaction
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.GroupManager
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.matsuri.nb4a.SingBoxDnsServerParser

object GroupDnsManagement {
    internal class InvalidDns(line: Int) : IllegalArgumentException("Invalid DNS on line $line") {
        val lineNumber = line
    }

    internal class InvalidHosts : IllegalArgumentException("Invalid Hosts mapping")

    internal fun mergeDetectedHosts(
        current: Map<String, List<String>>,
        candidates: Map<String, List<String>>,
        selected: Set<String>,
    ): Map<String, List<String>> = current.filterKeys { it !in candidates || it in selected } +
        candidates.filterKeys { it in selected && it !in current }

    /** Records the original body of the latest successful single-document import into a basic group. */
    suspend fun rememberImportedConfig(
        groupId: Long,
        content: String,
        importedHosts: Map<String, List<String>> = emptyMap(),
        ownedProfileIds: List<Long> = emptyList(),
    ) {
        require(content.encodeToByteArray().size <= SubscriptionConfigFileStore.MAX_CONFIG_BYTES) {
            "Configuration exceeds 8 MiB"
        }
        update(groupId, notify = false) { group ->
            check(group.type == GroupType.BASIC)
            rememberHosts(group, importedHosts)
            SubscriptionConfigStore.save(groupId, content, SubscriptionConfigStore.IMPORT_USER_AGENT, ownedProfileIds)
        }
    }

    suspend fun rememberImportedHosts(groupId: Long, mappings: Map<String, List<String>>) {
        if (mappings.isEmpty()) return
        update(groupId) { group ->
            check(group.type == GroupType.BASIC)
            rememberHosts(group, mappings)
        }
    }

    private fun rememberHosts(group: ProxyGroup, mappings: Map<String, List<String>>) {
        val merged = inheritedHosts(group).toMutableMap().apply { putAll(mappings) }
        if (merged.isEmpty()) return
        val snapshot = GroupHosts.dump(mapOf("hosts" to GroupHosts.parseHosts(GroupHosts.dump(merged))))
        SubscriptionConfigStore.saveImportedHosts(group.id, snapshot)
    }

    fun inheritedHosts(group: ProxyGroup): Map<String, List<String>> {
        fun hosts(text: String?) = text?.let {
            runCatching { GroupHosts.fromSubscription(it) }.getOrDefault(emptyMap())
        }.orEmpty()
        val candidates = hosts(SubscriptionConfigStore.readImportedHosts(group.id)) +
            hosts(SubscriptionConfigStore.read(group.id)?.configurationText)
        if (candidates.isEmpty()) return emptyMap()
        return GroupHosts.nodeRelevantHosts(candidates, nodeAddresses(group.id))
    }

    internal fun nodeAddresses(groupId: Long): List<String> = SagerDatabase.proxyDao.getByGroup(groupId).flatMap {
        GroupHostMapping.entryAddresses(it.requireBean())
    }.distinct()

    internal fun draftHosts(source: String): Map<String, List<String>> = GroupHosts.fromDraft(source)

    /** Null leaves a field untouched; an empty override explicitly disables inheritance. */
    internal suspend fun save(groupId: Long, doh: String?, dohEnabled: Boolean?, hosts: String?) {
        if (doh == null && dohEnabled == null && hosts == null) return
        val parsed = withContext(Dispatchers.IO) {
            validateDoh(doh)
            hosts?.let {
                try {
                    GroupHosts.parseHosts(it)
                } catch (_: IllegalArgumentException) {
                    throw InvalidHosts()
                }
            }
        }
        update(groupId) { group ->
            if (doh != null) group.dohOverride = doh.trim()
            if (dohEnabled != null) group.dohEnabled = dohEnabled
            if (hosts != null && group.hostsOverride != hosts.trim()) {
                group.hostsOverride = hosts.trim()
                if (group.rewriteHosts) rewriteProfiles(group, checkNotNull(parsed))
            }
        }
    }

    suspend fun saveDetectedDoh(groupId: Long, doh: String) {
        update(groupId) { group ->
            validateDoh(doh)
            group.dohOverride = doh.trim()
            group.dohEnabled = true
        }
    }

    internal fun validateDoh(doh: String?) {
        if (doh != null && GroupDnsPolicy.isYaml(doh)) {
            try {
                GroupDnsPolicy.parse(doh)
            } catch (_: IllegalArgumentException) {
                throw InvalidDns(doh.lineSequence().indexOfFirst { it.isNotBlank() } + 1)
            }
            return
        }
        doh?.lineSequence()?.forEachIndexed { index, line ->
            val endpoint = line.trim()
            if (endpoint.isEmpty()) return@forEachIndexed
            try {
                SingBoxDnsServerParser.parseGroupNodeDns(endpoint, "dns-group-validate")
            } catch (_: IllegalArgumentException) {
                throw InvalidDns(index + 1)
            }
        }
    }

    suspend fun swapHosts(groupId: Long, hosts: String): Boolean {
        val parsed = withContext(Dispatchers.IO) { GroupHosts.parseHosts(hosts) }
        return update(groupId) { group ->
            val enabled = !group.rewriteHosts
            require(!enabled || parsed.isNotEmpty())
            group.hostsOverride = hosts.trim()
            group.rewriteHosts = enabled
            // The card representation is independent of the resolver policy.
            group.applyHosts = true
            rewriteProfiles(group, parsed)
            enabled
        }
    }

    private fun rewriteProfiles(group: ProxyGroup, hosts: Map<String, List<String>>) {
        val changed = SagerDatabase.proxyDao.getByGroup(group.id).filter { entity ->
            val bean = entity.requireBean()
            val before = bean.serverAddress
            if (!GroupHostMapping.rewrite(bean, hosts, group.rewriteHosts)) return@filter false
            entity.putBean(bean)
            if (before != bean.serverAddress) clearEndpointCache(entity)
            true
        }
        if (changed.isNotEmpty()) SagerDatabase.proxyDao.updateProxy(changed)
    }

    private suspend fun <T> update(groupId: Long, notify: Boolean = true, change: (ProxyGroup) -> T): T {
        val (group, result) = withContext(Dispatchers.IO) {
            check(GroupUpdater.updating.add(groupId)) { "Subscription update in progress" }
            try {
                SagerDatabase.instance.withTransaction {
                    val group = checkNotNull(SagerDatabase.groupDao.getById(groupId))
                    val result = change(group)
                    if (notify) SagerDatabase.groupDao.updateGroup(group)
                    group to result
                }
            } finally {
                GroupUpdater.updating.remove(groupId)
            }
        }
        if (notify) {
            GroupManager.postReload(groupId)
            GroupManager.postUpdate(group)
            if (DataStore.serviceState.connected) withContext(Dispatchers.Main.immediate) { SagerNet.reloadService() }
        }
        return result
    }

    internal fun clearEndpointCache(entity: ProxyEntity) {
        entity.entryIp = ""
        entity.entryProvider = ""
        entity.exitIp = ""
        entity.exitProvider = ""
        entity.ipInfoUpdatedAt = 0L
    }
}
