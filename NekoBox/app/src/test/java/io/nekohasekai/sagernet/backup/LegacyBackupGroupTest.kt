package io.nekohasekai.sagernet.backup

import com.esotericsoftware.kryo.io.ByteBufferInput
import com.esotericsoftware.kryo.io.ByteBufferOutput
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SubscriptionBean
import org.junit.Assert.*
import org.junit.Test

class LegacyBackupGroupTest {
    private fun pre26(subscription: Boolean, privateDns: String = "", hosts: String = ""): ByteArray {
        val out = ByteBufferOutput(2048, -1)
        out.writeInt(2); out.writeLong(42); out.writeLong(1); out.writeBoolean(false)
        out.writeString("pre26"); out.writeInt(if (subscription) GroupType.SUBSCRIPTION else GroupType.BASIC)
        if (subscription) {
            out.writeInt(5); out.writeInt(0); out.writeString("https://fixture.example/sub?token=private")
            out.writeBoolean(false); out.writeBoolean(false); out.writeBoolean(false); out.writeString("agent")
            out.writeBoolean(true); out.writeInt(1440); out.writeInt(12); out.writeString("")
            out.writeInt(0); out.writeString("")
            out.writeString("https://dns.example/query?token=private")
            out.writeString(""); out.writeString(privateDns); out.writeString(hosts); out.writeString("")
            out.writeString(""); out.writeBoolean(false)
        }
        out.writeInt(0); out.writeBoolean(true); out.writeLong(-1); out.writeLong(-1)
        if (!subscription) out.writeBoolean(false)
        return out.toBytes()
    }

    @Test fun pre26BasicGroupV2IsNotMisreadAsCurrentGroupV2() {
        val parsed = LegacyBackupCodec.group(pre26(false))
        assertTrue(parsed.pre26)
        assertEquals(42L, parsed.value.id)
        assertNull(parsed.value.hostsOverride)
        assertTrue(parsed.value.applyHosts)
        assertTrue(parsed.value.isSelector)
    }

    @Test fun pre26SubscriptionMapsNodeResolverButNotAddressRewriteFlag() {
        val parsed = LegacyBackupCodec.group(pre26(true))
        assertTrue(parsed.pre26)
        assertEquals("https://dns.example/query?token=private", parsed.value.outboundDns)
        assertEquals("https://fixture.example/sub?token=private", parsed.value.subscription!!.link)
        assertTrue(parsed.value.subscription!!.autoUpdate!!)
        assertTrue(parsed.value.applyHosts)
    }

    @Test fun unsupportedPrivateDnsOrAddressRewritePoliciesFailWithoutDroppingThem() {
        assertThrows(IllegalArgumentException::class.java) { LegacyBackupCodec.group(pre26(true, privateDns = "private policy")) }
        assertThrows(IllegalArgumentException::class.java) { LegacyBackupCodec.group(pre26(true, hosts = "example.test: 192.0.2.1")) }
    }

    @Test fun currentGroupRoundTripPreservesHostsTriStateApplyHostsAndPrivateDns() {
        for (hosts in listOf(null, "", "private.example: 192.0.2.42")) {
            val group = ProxyGroup(id = 42, type = GroupType.SUBSCRIPTION, hostsOverride = hosts, applyHosts = false,
                outboundDns = "https://dns.example/query?secret=fixture", subscription = SubscriptionBean().apply {
                    initializeDefaultValues(); nodeDns = "tls://manual.example"; autoAdoptNodeDns = true
                    adoptedNodeDns = "https://adopted.example/query?secret=fixture"
                })
            val bytes = ByteBufferOutput(2048, -1).also(group::serializeToBuffer).toBytes()
            val parsed = LegacyBackupCodec.group(bytes)
            assertFalse(parsed.pre26)
            assertEquals(hosts, parsed.value.hostsOverride)
            assertFalse(parsed.value.applyHosts)
            assertEquals(group.outboundDns, parsed.value.outboundDns)
            assertEquals(group.subscription, parsed.value.subscription)
        }
    }

    @Test fun pre26JuicityAndSnellIdsAreRemappedOnlyForIdentifiedOldBranch() {
        for ((old, current) in listOf(23 to ProxyEntity.TYPE_JUICITY, 24 to ProxyEntity.TYPE_SNELL)) {
            val bytes = ByteBufferOutput(64, -1).apply { writeInt(0); writeLong(42); writeLong(7); writeInt(old) }.toBytes()
            assertArrayEquals(bytes, LegacyBackupCodec.profileBytes(bytes, false))
            val input = ByteBufferInput(LegacyBackupCodec.profileBytes(bytes, true))
            input.readInt(); assertEquals(42L, input.readLong()); assertEquals(7L, input.readLong())
            assertEquals(current, input.readInt())
        }
    }

    @Test fun truncationAndTrailingDataAreRejected() {
        val bytes = pre26(true)
        assertThrows(Exception::class.java) { LegacyBackupCodec.group(bytes.copyOf(bytes.size - 4)) }
        assertThrows(Exception::class.java) { LegacyBackupCodec.group(bytes + byteArrayOf(0)) }
    }
}
