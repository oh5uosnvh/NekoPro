package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import org.junit.Assert.*
import org.junit.Test

class GroupHostRewriteTest {
    @Test fun rewritingPersistsAcrossCloneAndExportRestoresTheSourceAddress() {
        val bean = TrojanBean().apply {
            initializeDefaultValues()
            serverAddress = "node.example"
        }
        val hosts = GroupHosts.parseHosts("node.example:alias.example\nalias.example: ['2001:db8::1', 192.0.2.5]")
        assertTrue(GroupHostMapping.rewrite(bean, hosts, true))
        val mapped = bean.clone()
        assertEquals("192.0.2.5", mapped.serverAddress)
        assertEquals("node.example", mapped.sni)
        assertEquals("node.example", GroupHostMapping.originalAddress(mapped))
        assertEquals("node.example", GroupHostMapping.forPublicExport(mapped).serverAddress)
        assertEquals("192.0.2.5", mapped.serverAddress)

        mapped.sni = "manual.example"
        assertTrue(GroupHostMapping.rewrite(mapped, hosts, false))
        assertEquals("node.example", mapped.serverAddress)
        assertEquals("manual.example", mapped.sni)
        assertNull(mapped.mappedOriginalAddress)
    }

    @Test fun managedDohSwitchDoesNotDisableIndependentManualDns() {
        val group = ProxyGroup(dohOverride = "https://managed.example/dns-query")
        assertEquals(listOf("https://managed.example/dns-query"), group.effectiveNodeDnsList())
        group.dohEnabled = false
        assertTrue(group.effectiveNodeDnsList().isEmpty())
        group.saveManualNodeDns("https://manual.example/dns-query")
        assertEquals(listOf("https://manual.example/dns-query"), group.effectiveNodeDnsList())
    }
}
