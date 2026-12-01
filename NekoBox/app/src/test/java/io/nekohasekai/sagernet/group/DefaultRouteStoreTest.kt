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
                "createRule" -> { val id = nextId++; rows[id] = (args!![0] as RuleEntity).copy(id = id); id }
                "updateRule" -> { val row = args!![0] as RuleEntity; rows[row.id] = row.copy(); Unit }
                else -> error("Unexpected destructive operation: ${method.name}")
            }
        } as RuleEntity.Dao
        fun ensure(reset: Boolean = false) = DefaultRouteStore.ensureWith(dao, reset, { it.key }) { work ->
            val snapshot = rows.toMap()
            try { work() } catch (error: Exception) { rows.clear(); rows.putAll(snapshot); throw error }
        }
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
}
