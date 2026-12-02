package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.database.*
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy

class DefaultRouteStoreTest {
    private class Store(initial: List<RuleEntity>) {
        val rows = initial.associateBy { it.id }.toMutableMap()
        var nextId = 100L
        val dao = Proxy.newProxyInstance(RuleEntity.Dao::class.java.classLoader,
            arrayOf(RuleEntity.Dao::class.java)) { _, method, args ->
            when (method.name) {
                "allRules" -> rows.values.sortedWith(compareBy({ it.userOrder }, { it.id })).map { it.copy() }
                "enabledRules" -> rows.values.filter { it.enabled == args!![0] }
                    .sortedBy { it.userOrder }.map { it.copy() }
                "createRule" -> { val id = nextId++; rows[id] = (args!![0] as RuleEntity).copy(id = id); id }
                "updateRule" -> { val row = args!![0] as RuleEntity; rows[row.id] = row.copy(); Unit }
                "deleteById" -> if (rows.remove(args!![0] as Long) != null) 1 else 0
                else -> error("Unexpected destructive operation: ${method.name}")
            }
        } as RuleEntity.Dao
        fun ensure(reset: Boolean = false, deleted: Set<String> = emptySet()) =
            DefaultRouteStore.ensureWith(dao, reset, { it.key }, { deleted }) { work ->
            val snapshot = rows.toMap()
            try { work() } catch (error: Exception) { rows.clear(); rows.putAll(snapshot); throw error }
        }
    }

    @Test fun deletedCatalogKeysStayAbsentDuringEnsure() {
        val store = Store(emptyList())
        val key = DefaultRouteCatalog.items.first().key
        assertFalse(store.ensure(deleted = setOf(key)).any { it.builtinKey == key })
        assertFalse(store.ensure(deleted = setOf(key)).any { it.builtinKey == key })
        assertTrue(store.ensure(reset = true).any { it.builtinKey == key })
    }

    private fun oldSeeds() = listOf(
        RuleEntity(id = 1, name = "屏蔽 QUIC", userOrder = 1, port = "443", network = "udp", outbound = -2),
        RuleEntity(id = 2, name = "屏蔽广告", userOrder = 2, domains = "geosite:category-ads-all", outbound = -2),
        RuleEntity(id = 3, name = "中国 Play 商店规则", userOrder = 3, domains = "googleapis.cn"),
        RuleEntity(id = 4, name = "中国 域名规则", userOrder = 4, domains = "geosite:cn", outbound = 73, enabled = true),
        RuleEntity(id = 5, name = "中国 IP 规则", userOrder = 5, ip = "geoip:cn", outbound = -1),
    )

    private fun appendedCatalog() = DefaultRouteCatalog.items.mapIndexed { index, item ->
        val name = when (item.key) {
            "block_quic" -> "屏蔽 QUIC"
            "block_ads" -> "屏蔽广告"
            "play_store_cn" -> "Play 商店规则"
            "bypass_domain_cn" -> "中国域名规则"
            "bypass_ip_cn" -> "中国 IP 规则"
            else -> item.key
        }
        DefaultRouteCatalog.defaults(index, item, name).copy(id = 100L + index, userOrder = 6L + index)
    }

    @Test fun oldDefaultBatchIsAdoptedOnFirstOpenOrAfterDuplicateCardsWereAdded() {
        val seeds = oldSeeds()
        for (duplicate in listOf(false, true)) {
            val newer = if (duplicate) appendedCatalog() else emptyList()
            val custom = RuleEntity(id = 55, name = "Other", domains = "geosite:cn", userOrder = 50)
            val store = Store(seeds + newer + custom)
            store.nextId = 300
            val result = store.ensure()
            assertEquals(20, result.size)
            seeds.forEach { old ->
                val row = store.rows.getValue(old.id)
                assertTrue(row.builtinKey.isNotBlank())
                assertEquals(old, row.copy(builtinKey = ""))
            }
            assertEquals(custom, store.rows.getValue(custom.id))
            assertEquals(result, store.ensure())
        }
    }

    @Test fun activeRulesRepairDuplicatesWithoutAddingMissingCatalogEntries() {
        val seeds = oldSeeds()
        val oldOnly = Store(seeds)
        val active = DefaultRouteStore.enabledRulesWith(oldOnly.dao) { it() }
        assertEquals(seeds.map { it.id }.toSet(), oldOnly.rows.keys)
        assertEquals(listOf(4L), active.map { it.id })
        val upgraded = Store(seeds + appendedCatalog())
        val repaired = DefaultRouteStore.enabledRulesWith(upgraded.dao) { it() }
        assertEquals(15, repaired.size)
        assertEquals(repaired, DefaultRouteStore.enabledRulesWith(upgraded.dao) { it() })
    }

    @Test fun editedTaggedRuleIsKeptAlongsideAmbiguousOldRow() {
        val alreadyUpgraded = appendedCatalog()
        val modified = alreadyUpgraded.first { it.builtinKey == "block_ads" }.apply { enabled = false }
        val store = Store(oldSeeds() + alreadyUpgraded)
        assertEquals(20, store.ensure().size)
        assertEquals(modified, store.rows.getValue(modified.id))
        assertEquals(oldSeeds()[1], store.rows.getValue(2L))
        assertEquals(20, store.ensure().size)
    }

    @Test fun upgradeDoesNotGuessUserOwnershipAndRepeatedEnsureIsIdempotent() {
        val custom = RuleEntity(id = 9, name = "custom", domains = "geosite:cn", outbound = 73,
            enabled = false, config = "{\"port\":443}", userOrder = 8)
        val store = Store(listOf(custom))
        assertEquals(20, store.ensure().size)
        assertEquals(custom, store.rows[9])
        assertEquals(custom, store.ensure().first())
        assertEquals(20, store.ensure().size)
        assertEquals(14, DefaultRouteCatalog.remoteItems.size)
        assertTrue(DefaultRouteCatalog.remoteItems.all { it.remoteUrl!!.startsWith("https://fastly.jsdelivr.net/") })
    }

    @Test fun resetRestoresOnlyCatalogActionsAndKeepsRemoteCacheAndCustomRules() {
        val custom = RuleEntity(id = 9, domains = "full:private.example", userOrder = 0, outbound = -2)
        val store = Store(listOf(custom)); store.ensure()
        val remote = store.rows.values.single { it.builtinKey == "remote_google" }
        remote.outbound = 123; remote.enabled = false; remote.name = "edited"
        remote.domains = "full:cached.example"; remote.ip = "192.0.2.0/24"
        remote.cachedRuleCount = 2; remote.port = "42"; remote.config = "{\"action\":\"reject\"}"
        val result = store.ensure(true)
        val reset = result.single { it.builtinKey == "remote_google" }
        assertEquals(0L, reset.outbound); assertTrue(reset.enabled)
        assertEquals("full:cached.example", reset.domains); assertEquals(2, reset.cachedRuleCount)
        assertEquals("", reset.config); assertEquals("", reset.port)
        assertEquals("stale", reset.subscriptionState)
        assertEquals(custom, store.rows[9])
        assertEquals(DefaultRouteCatalog.items.map { it.key }, result.take(19).map { it.builtinKey })
        assertEquals(remote.id, reset.id)
    }

    @Test fun normalReloadPreservesChangedActionAndConditions() {
        val store = Store(emptyList()); store.ensure()
        val ads = store.rows.values.single { it.builtinKey == "block_ads" }
        ads.outbound = -1; ads.domains = "full:my.example"; ads.enabled = false
        val expected = ads.copy()
        store.ensure()
        assertEquals(expected, store.rows[ads.id])
    }

    @Test fun resetRestoresCatalogUrlWithoutAssigningOverrideCacheToIt() {
        val store = Store(emptyList()); store.ensure()
        val remote = store.rows.values.single { it.builtinKey == "remote_google" }
        val originalUrl = remote.sourceUrl
        remote.sourceUrl = "https://rules.example/google.yaml"
        remote.domains = "full:override.example"
        remote.cachedRuleCount = 1
        assertEquals(remote, store.ensure().single { it.id == remote.id })
        val reset = store.ensure(reset = true).single { it.id == remote.id }
        assertEquals(originalUrl, reset.sourceUrl)
        assertEquals("remote_google", reset.builtinKey)
        assertEquals(0, reset.cachedRuleCount)
        assertFalse(reset.shouldCompile())
    }
}
