package io.nekohasekai.sagernet.group

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.internal.ChainBean
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import moe.matsuri.nb4a.proxy.config.ConfigBean
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RecoveredGroupConfigInstrumentedTest {
    private val groups get() = SagerDatabase.groupDao
    private val profiles get() = SagerDatabase.proxyDao

    private fun withBasicGroup(block: suspend (ProxyGroup) -> Unit) = runBlocking(Dispatchers.IO) {
        val id = groups.createGroup(ProxyGroup(name = "Recovery fixture"))
        try {
            block(requireNotNull(groups.getById(id)))
        } finally {
            profiles.deleteByGroup(id)
            groups.deleteById(id)
            SubscriptionConfigStore.delete(id)
        }
    }

    private fun add(groupId: Long, name: String, udpOverTcp: Boolean = false): Long = profiles.addProxy(
        ProxyEntity(groupId = groupId, userOrder = profiles.nextOrder(groupId) ?: 1L).putBean(SOCKSBean().apply {
            name.also { this.name = it }
            serverAddress = "$name.example"
            serverPort = 1080
            sUoT = udpOverTcp
            initializeDefaultValues()
        }),
    )

    @Test fun recoversOnlyLosslessLinksAndRetainsUnownedRowsOnSave() = withBasicGroup { group ->
        val removed = add(group.id, "remove")
        val lossy = add(group.id, "udp", udpOverTcp = true)
        val kept = add(group.id, "keep")
        val chain = profiles.addProxy(ProxyEntity(groupId = group.id).putBean(ChainBean().apply {
            initializeDefaultValues()
            proxies = mutableListOf(kept)
        }))
        val draft = requireNotNull(RawUpdater.loadEditableGroupConfig(group.id).second)
        assertEquals(listOf(removed, kept), draft.ownedProfileIds)
        assertEquals("socks5://remove.example:1080#remove\nsocks5://keep.example:1080#keep\n", draft.content)
        assertFalse(SubscriptionConfigStore.exists(group.id))

        // A reference blocks the whole save, preserving both the rows and the absence of a source.
        val rule = SagerDatabase.rulesDao.createRule(RuleEntity(outbound = removed))
        val changed = "socks5://keep.example:1080#renamed\n"
        try {
            assertTrue(runCatching {
                RawUpdater.applyEditedSubscriptionConfig(group, changed, expectedSnapshotAtMs = draft.updatedAtMs)
            }.isFailure)
            assertNotNull(profiles.getById(removed))
            assertEquals("keep", profiles.getById(kept)?.displayName())
            assertFalse(SubscriptionConfigStore.exists(group.id))
        } finally {
            SagerDatabase.rulesDao.deleteById(rule)
        }

        assertEquals(1, RawUpdater.applyEditedSubscriptionConfig(group, changed, expectedSnapshotAtMs = draft.updatedAtMs))
        assertEquals(setOf(lossy, kept, chain), profiles.getIdsByGroup(group.id).toSet())
        assertEquals("renamed", profiles.getById(kept)?.displayName())
        assertTrue(profiles.getById(lossy)?.socksBean?.sUoT == true)
        assertEquals(listOf(kept), SubscriptionConfigStore.read(group.id)?.ownedProfileIds)
    }

    @Test fun rejectsStaleRecoveredAndStoredDrafts() = withBasicGroup { group ->
        val original = add(group.id, "original")
        val draft = requireNotNull(RawUpdater.loadEditableGroupConfig(group.id).second)
        val edited = "socks5://original.example:1080#edited\n"
        val newRow = add(group.id, "added")
        assertTrue(runCatching {
            RawUpdater.applyEditedSubscriptionConfig(group, edited, expectedSnapshotAtMs = draft.updatedAtMs)
        }.isFailure)
        assertFalse(SubscriptionConfigStore.exists(group.id))
        val secondDraft = requireNotNull(RawUpdater.loadEditableGroupConfig(group.id).second)
        GroupDnsManagement.rememberImportedConfig(group.id, draft.content, ownedProfileIds = listOf(original))
        val stored = requireNotNull(SubscriptionConfigStore.read(group.id))
        assertTrue(runCatching {
            RawUpdater.applyEditedSubscriptionConfig(group, edited, expectedSnapshotAtMs = secondDraft.updatedAtMs)
        }.isFailure)
        GroupDnsManagement.rememberImportedConfig(group.id, edited, ownedProfileIds = listOf(original))
        assertTrue(runCatching {
            RawUpdater.applyEditedSubscriptionConfig(group, draft.content, expectedSnapshotAtMs = stored.updatedAtMs)
        }.isFailure)
        assertEquals(edited, SubscriptionConfigStore.read(group.id)?.content)
        assertEquals(listOf(original, newRow), profiles.getIdsByGroup(group.id))
    }

    @Test fun recoversVerbatimNativeGraphOnlyWhenItReparsesAsOneConfig() = withBasicGroup { group ->
        val source = """{
              "outbounds": [
                {"type":"socks","tag":"upstream","server":"upstream.example","server_port":1080,"detour":"hop"},
                {"type":"direct","tag":"hop"}
              ]
            }
        """.trimIndent()
        val id = profiles.addProxy(ProxyEntity(groupId = group.id).putBean(ConfigBean().apply {
            type = 0
            config = source
            initializeDefaultValues()
        }))
        val draft = requireNotNull(RawUpdater.loadEditableGroupConfig(group.id).second)
        assertEquals(source, draft.content)
        assertEquals(listOf(id), draft.ownedProfileIds)
        val edited = source.replace("upstream.example", "edited.example")
        assertEquals(1, RawUpdater.applyEditedSubscriptionConfig(group, edited, expectedSnapshotAtMs = draft.updatedAtMs))
        assertTrue(profiles.getById(id)?.configBean?.config.orEmpty().contains("edited.example"))
        assertEquals(edited, SubscriptionConfigStore.read(group.id)?.content)
    }
}
