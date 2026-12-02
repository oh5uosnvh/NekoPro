package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SubscriptionBean
import com.esotericsoftware.kryo.io.ByteBufferInput
import com.esotericsoftware.kryo.io.ByteBufferOutput
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import org.junit.Assert.*
import org.junit.Test

class GroupHostRewriteTest {
    @Test
    fun legacyAdoptedResolversAreNotRestoredButManualDnsIs() {
        val bytes = ByteBufferOutput(256)
        bytes.writeInt(2); bytes.writeInt(0); bytes.writeString("fixture")
        bytes.writeBoolean(false); bytes.writeBoolean(false); bytes.writeBoolean(false); bytes.writeString("")
        bytes.writeBoolean(false); bytes.writeInt(1440); bytes.writeInt(1); bytes.writeString("")
        bytes.writeString("https://dns.google/dns-query"); bytes.writeBoolean(true)
        bytes.writeString("https://cloudflare-dns.com/dns-query")
        val bean = SubscriptionBean().apply {
            deserializeFromBuffer(ByteBufferInput(bytes.toBytes()))
        }
        assertEquals("https://dns.google/dns-query", bean.effectiveNodeDns())
        bean.nodeDns = ""
        assertTrue(bean.adoptedNodeDns.isNullOrEmpty())
        assertNull(bean.effectiveNodeDns())
        bean.adoptedNodeDns = "https://scoped.example/dns-query"
        val newBytes = ByteBufferOutput(256).also(bean::serializeToBuffer)
        val restored = SubscriptionBean().apply {
            deserializeFromBuffer(ByteBufferInput(newBytes.toBytes()))
        }
        assertEquals(bean.adoptedNodeDns, restored.effectiveNodeDns())
    }

    @Test fun hostsDetectKeepsOverridesAndUnrelatedEntries() {
        val current = mapOf("kept.example" to listOf("192.0.2.1"), "local.example" to listOf("192.0.2.3"))
        val candidates = mapOf("kept.example" to listOf("192.0.2.2"), "new.example" to listOf("192.0.2.4"))
        assertEquals(current + ("new.example" to listOf("192.0.2.4")),
            GroupDnsManagement.mergeDetectedHosts(current, candidates, candidates.keys))
        assertEquals(current - "kept.example", GroupDnsManagement.mergeDetectedHosts(current, candidates, emptySet()))
    }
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
