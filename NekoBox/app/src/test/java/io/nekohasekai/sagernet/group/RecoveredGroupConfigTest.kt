package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.KryoConverters
import io.nekohasekai.sagernet.ktx.parseConfigNodeLinks
import kotlinx.coroutines.runBlocking
import moe.matsuri.nb4a.proxy.anytls.AnyTLSBean
import org.junit.Assert.*
import org.junit.Test

class RecoveredGroupConfigTest {
    @Test fun recoversAll92ShadowsocksAndAnyTlsNodesWithTheirTlsAndSessionSettings() = runBlocking {
        val rows = anyTlsGroup()
        val lines = verifyRoundTrip(rows)
        assertEquals(92, lines.size)
        assertEquals(rows.first().toStdLink(compact = true), lines.first())
        assertTrue(lines.first().startsWith("ss://"))
        // The existing native TXT conversion already emits `sn://anytls?` for these options.
        // Recovery must not reject that output just because it isn't a standard AnyTLS URI.
        assertEquals(rows.drop(1).map { it.toStdLink(compact = true) }, lines.drop(1))
        assertTrue(lines.drop(1).all { it.startsWith("sn://anytls?") })
    }

    @Test fun recoversAll62Hy2AndVlessNodesEvenWhenNativeTxtOmitsVless() = runBlocking {
        val rows = vlessGroup()
        val lines = verifyRoundTrip(rows)
        assertEquals(62, lines.size)
        assertEquals(rows.take(21).map { it.toStdLink(compact = true) }, lines.take(21))
        assertTrue(lines.take(21).all { it.startsWith("hy2://") })
        assertTrue(rows.drop(21).all { it.toStdLink(compact = true).isEmpty() })
        assertTrue(lines.drop(21).all { it.startsWith("sn://vmess?") })
    }

    private suspend fun verifyRoundTrip(rows: List<ProxyEntity>): List<String> {
        val recovered = requireNotNull(RecoveredGroupConfig.from(rows.reversed()))
        assertEquals(rows.map { it.id }, recovered.profileIds)
        val links = SubscriptionEditorFormat.open(recovered.content)
        assertEquals(SubscriptionEditorFormat.Format.LINKS, links.format)
        assertNull(links.yamlContext)
        val parsed = parseConfigNodeLinks(SubscriptionEditorFormat.prepare(links).text)
        assertEquals(rows.size, parsed.size)
        rows.zip(parsed).forEach { (row, node) ->
            assertEquals(row.requireBean().javaClass, node.javaClass)
            assertTrue("persisted node ${row.id} changed", KryoConverters.serialize(row.requireBean())
                .contentEquals(KryoConverters.serialize(node)))
        }
        return recovered.content.lineSequence().filter(String::isNotBlank).toList()
    }

    private fun row(index: Int, node: AbstractBean) = ProxyEntity(id = index.toLong(), userOrder = index.toLong()).putBean(node)

    private suspend fun anyTlsGroup(): List<ProxyEntity> = buildList {
        add(row(1, parseConfigNodeLinks("ss://YWVzLTEyOC1nY206Zml4dHVyZQ@ss.example:8443#SS").single()))
        repeat(91) { index ->
            add(row(index + 2, AnyTLSBean().apply {
                serverAddress = "anytls-$index.example"
                serverPort = 443
                name = "AnyTLS $index"
                password = "fixture"
                sni = "tls.example"
                certificateSha256 = "a".repeat(64)
                idleSessionTimeout = "45s"
                minIdleSession = 2
                customConfigJson = """{"route":{"final":"direct"}}"""
                initializeDefaultValues()
            }))
        }
    }

    private suspend fun vlessGroup(): List<ProxyEntity> = buildList {
        repeat(21) { index ->
            add(row(index + 1, parseConfigNodeLinks("hy2://fixture@hy2-$index.example:443#HY2-$index").single()))
        }
        repeat(41) { index ->
            val link = "vless://9a000002-0000-4000-8000-000000000002@vless-$index.example:443" +
                "?type=xhttp&security=tls&path=%2Fsynthetic&mode=auto&encryption=none&neko-ech=auto#VLESS-$index"
            add(row(index + 22, parseConfigNodeLinks(link).single().apply {
                customOutboundJson = """{"udp_fragment":true}"""
            }))
        }
    }
}
