package io.nekohasekai.sagernet.group

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.JsonParser
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.SubscriptionBean
import io.nekohasekai.sagernet.fmt.KryoConverters
import io.nekohasekai.sagernet.ktx.parseConfigNodeLinks
import moe.matsuri.nb4a.proxy.anytls.AnyTLSBean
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

    @Test fun mixedLinkGroupsMatchStoredCountsAfterSaving() {
        val fixture = "9a000002-0000-4000-8000-000000000002"
        verifyMixedGroup(listOf("ss://YWVzLTEyOC1nY206Zml4dHVyZQ@ss.example:8443#SS") +
            (1..91).map { "anytls://fixture@anytls-$it.example:443#AnyTLS-$it" })
        verifyMixedGroup((1..21).map { "hy2://fixture@hy2-$it.example:443#HY2-$it" } +
            (1..41).map { "vless://$fixture@vless-$it.example:443?type=xhttp&security=tls&path=%2Ftest&mode=auto&encryption=none&neko-ech=auto#VLESS-$it" })
    }

    private fun verifyMixedGroup(links: List<String>) = withGroup(GroupType.SUBSCRIPTION) { group ->
        val input = parseConfigNodeLinks(links.joinToString("\n"))
        assertEquals(links.size, input.size)
        val ids = input.mapIndexed { index, bean ->
            profiles.addProxy(ProxyEntity(groupId = group.id, userOrder = index + 1L).putBean(bean))
        }
        val draft = requireNotNull(RawUpdater.loadEditableGroupConfig(group.id))
        assertEquals(0, draft.excludedProfiles)
        assertEquals(ids.size, parseConfigNodeLinks(draft.draft.text).size)
        assertEquals(ids.size, RawUpdater.applyEditedSubscriptionConfig(group, draft.draft.text,
            expectedSnapshotAtMs = 0L, expectedRecoveredRevision = requireNotNull(draft.recoveredRevision)))
        assertEquals(ids, profiles.getIdsByGroup(group.id))
    }

    private fun withGroup(type: Int = GroupType.BASIC, block: suspend (ProxyGroup) -> Unit) = runBlocking(Dispatchers.IO) {
        val id = groups.createGroup(ProxyGroup(name = "Recovery fixture", type = type, subscription =
            if (type == GroupType.SUBSCRIPTION) SubscriptionBean().apply { link = "https://fixture.example/list" } else null))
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

    @Test fun recoversLocalEnvelopeAndRetainsUnownedChainOnSave() = withGroup { group ->
        val removed = add(group.id, "remove")
        val lossy = add(group.id, "udp", udpOverTcp = true)
        val kept = add(group.id, "keep")
        val chain = profiles.addProxy(ProxyEntity(groupId = group.id).putBean(ChainBean().apply {
            initializeDefaultValues()
            proxies = mutableListOf(kept)
        }))
        val draft = requireNotNull(RawUpdater.loadEditableGroupConfig(group.id))
        assertEquals(1, draft.excludedProfiles)
        val lines = draft.draft.text.lines().filter(String::isNotEmpty)
        assertEquals(3, lines.size)
        assertEquals("socks5://remove.example:1080/#remove", lines[0])
        assertTrue(lines[1].startsWith("sn://socks?"))
        assertEquals("socks5://keep.example:1080/#keep", lines[2])
        assertFalse(SubscriptionConfigStore.exists(group.id))

        val revision = requireNotNull(draft.recoveredRevision)
        val changed = lines[1] + "\n" + lines[2].replace("#keep", "#renamed") + "\n"
        // A reference blocks the whole save, preserving both the rows and the absence of a source.
        val rule = SagerDatabase.rulesDao.createRule(RuleEntity(outbound = removed))
        try {
            val failure = runCatching {
                RawUpdater.applyEditedSubscriptionConfig(group, changed, expectedSnapshotAtMs = 0L,
                    expectedRecoveredRevision = revision)
            }.exceptionOrNull()
            assertEquals("This edit would remove an active or referenced profile", failure?.message)
            assertEquals(setOf(removed, lossy, kept, chain), profiles.getIdsByGroup(group.id).toSet())
            assertEquals("keep", profiles.getById(kept)?.displayName())
            assertFalse(SubscriptionConfigStore.exists(group.id))
        } finally {
            SagerDatabase.rulesDao.deleteById(rule)
        }

        assertEquals(2, RawUpdater.applyEditedSubscriptionConfig(group, changed, expectedSnapshotAtMs = 0L,
            expectedRecoveredRevision = revision))
        assertEquals(setOf(lossy, kept, chain), profiles.getIdsByGroup(group.id).toSet())
        assertEquals("renamed", profiles.getById(kept)?.displayName())
        assertEquals(listOf(kept), profiles.getById(chain)?.chainBean?.proxies)
        assertTrue(profiles.getById(lossy)?.socksBean?.sUoT == true)
        val saved = requireNotNull(SubscriptionConfigStore.read(group.id))
        assertEquals(changed, saved.content)
        assertEquals(listOf(lossy, kept), saved.ownedProfileIds)
    }

    @Test fun rejectsStaleRecoveredAndStoredDrafts() = withGroup { group ->
        val original = add(group.id, "original")
        val draft = requireNotNull(RawUpdater.loadEditableGroupConfig(group.id))
        val edited = "socks5://original.example:1080#edited\n"
        val newRow = add(group.id, "added")
        assertTrue(runCatching {
            RawUpdater.applyEditedSubscriptionConfig(group, edited, expectedSnapshotAtMs = draft.stored?.updatedAtMs ?: 0L,
                expectedRecoveredRevision = draft.recoveredRevision)
        }.isFailure)
        assertFalse(SubscriptionConfigStore.exists(group.id))
        val secondDraft = requireNotNull(RawUpdater.loadEditableGroupConfig(group.id))
        GroupDnsManagement.rememberImportedConfig(group.id, draft.draft.text, ownedProfileIds = listOf(original))
        val stored = requireNotNull(SubscriptionConfigStore.read(group.id))
        assertTrue(runCatching {
            RawUpdater.applyEditedSubscriptionConfig(group, edited, expectedSnapshotAtMs = 0L, expectedRecoveredRevision = secondDraft.recoveredRevision)
        }.isFailure)
        GroupDnsManagement.rememberImportedConfig(group.id, edited, ownedProfileIds = listOf(original))
        assertTrue(runCatching {
            RawUpdater.applyEditedSubscriptionConfig(group, draft.draft.text, expectedSnapshotAtMs = stored.updatedAtMs)
        }.isFailure)
        assertEquals(edited, SubscriptionConfigStore.read(group.id)?.content)
        assertEquals(listOf(original, newRow), profiles.getIdsByGroup(group.id))
    }

    @Test fun recoversVerbatimNativeGraphOnlyWhenItReparsesAsOneConfig() = withGroup { group ->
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
        val draft = requireNotNull(RawUpdater.loadEditableGroupConfig(group.id))
        assertEquals(source, draft.sourceText)
        assertNativeGraph(draft, source)
        val edited = source.replace("upstream.example", "edited.example")
        assertEquals(1, RawUpdater.applyEditedSubscriptionConfig(group, edited, expectedSnapshotAtMs = 0L,
            expectedRecoveredRevision = requireNotNull(draft.recoveredRevision)))
        assertEquals(listOf(id), profiles.getIdsByGroup(group.id))
        val savedGraph = requireNotNull(profiles.getById(id)?.configBean)
        assertEquals(0, savedGraph.type)
        assertEquals(JsonParser.parseString(edited), JsonParser.parseString(requireNotNull(savedGraph.config)))
        val stored = requireNotNull(SubscriptionConfigStore.read(group.id))
        assertEquals(edited, stored.content)
        assertEquals(listOf(id), stored.ownedProfileIds)
        val reopened = requireNotNull(RawUpdater.loadEditableGroupConfig(group.id))
        assertEquals(edited, reopened.sourceText)
        assertNull(reopened.recoveredRevision)
        assertNativeGraph(reopened, edited)
    }

    private suspend fun assertNativeGraph(draft: RawUpdater.EditableGroupConfig, source: String) {
        assertEquals(SubscriptionEditorFormat.Format.LINKS, draft.draft.format)
        assertTrue(draft.draft.text.startsWith("sn://config?"))
        val graph = parseConfigNodeLinks(draft.draft.text).single() as ConfigBean
        assertEquals(0, graph.type)
        // The editor envelope serializes the parsed graph, not the original document's whitespace.
        assertEquals(JsonParser.parseString(source), JsonParser.parseString(requireNotNull(graph.config)))
    }

    @Test fun retainedYamlWinsOverLinksButLegacyFragmentIsReadOnly() = withGroup { group ->
        val id = add(group.id, "local")
        val links = "socks5://local.example:1080#local\n"
        val yaml = "# Original retained document\nproxies: [{type: socks5, name: local, server: local.example, port: 1080}]\n"
        SubscriptionConfigStore.save(group.id, links, SubscriptionConfigStore.LOCAL_EDIT_USER_AGENT,
            ownedProfileIds = listOf(id), editorYaml = yaml)
        val stored = requireNotNull(RawUpdater.loadEditableGroupConfig(group.id))
        assertEquals(SubscriptionEditorFormat.Format.YAML, stored.draft.format)
        assertEquals(yaml, stored.draft.text)
        assertEquals(yaml, stored.sourceText)
        assertEquals(links, stored.stored?.content)
        assertNull(stored.recoveredRevision)

        val fragment = "dns: {nameserver-policy: {local.example: tcp://192.0.2.53}}\n"
        SubscriptionConfigStore.save(group.id, fragment, SubscriptionConfigStore.IMPORT_USER_AGENT)
        val recovered = requireNotNull(RawUpdater.loadEditableGroupConfig(group.id))
        val canonical = "socks5://local.example:1080/#local\n"
        assertEquals(canonical, recovered.sourceText)
        assertEquals(canonical, recovered.draft.text)
        assertEquals(SubscriptionEditorFormat.Format.LINKS, recovered.draft.format)
        assertTrue(recovered.recovered)
        assertFalse(recovered.canSave)
        assertEquals(fragment, SubscriptionConfigStore.read(group.id)?.content)
    }

    @Test fun subscriptionLegacyLinkCacheUsesPersistedNodesAndPreservesLocalFieldsOnSave() =
        withGroup(GroupType.SUBSCRIPTION) { group ->
            val first = add(group.id, "local")
            val node = AnyTLSBean().apply {
                name = "Fixture AnyTLS"
                serverAddress = "anytls.example"
                serverPort = 443
                password = "fixture"
                idleSessionTimeout = "30s"
                certificateSha256 = "a".repeat(64)
                customOutboundJson = """{"udp_fragment":true}"""
                initializeDefaultValues()
            }
            val second = profiles.addProxy(ProxyEntity(groupId = group.id, userOrder = 2).putBean(node))
            val legacy = "socks5://local.example:1080#local\n"
            SubscriptionConfigStore.save(group.id, legacy, SubscriptionConfigStore.IMPORT_USER_AGENT)
            val recovered = requireNotNull(RawUpdater.loadEditableGroupConfig(group.id))
            assertTrue(recovered.canSave)
            assertEquals(2, parseConfigNodeLinks(recovered.draft.text).size)
            val edited = recovered.draft.text.replace("#local", "#renamed")
            assertEquals(2, RawUpdater.applyEditedSubscriptionConfig(group, edited,
                expectedSnapshotAtMs = recovered.stored?.updatedAtMs,
                expectedRecoveredRevision = recovered.recoveredRevision))
            assertEquals(listOf(first, second), profiles.getIdsByGroup(group.id))
            assertEquals("renamed", profiles.getById(first)?.displayName())
            assertTrue(KryoConverters.serialize(node).contentEquals(
                KryoConverters.serialize(profiles.getById(second)?.requireBean())))
            assertEquals(listOf(first, second), SubscriptionConfigStore.read(group.id)?.ownedProfileIds)
        }
}
