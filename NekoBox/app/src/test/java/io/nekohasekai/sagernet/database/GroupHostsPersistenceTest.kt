package io.nekohasekai.sagernet.database

import androidx.sqlite.db.SupportSQLiteDatabase
import com.esotericsoftware.kryo.io.ByteBufferInput
import com.esotericsoftware.kryo.io.ByteBufferOutput
import io.nekohasekai.sagernet.GroupType
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy

class GroupHostsPersistenceTest {
    @Test fun privateBackupRoundTripsButPublicSubscriptionShareOmitsHosts() {
        val group = ProxyGroup(id = 42, type = GroupType.SUBSCRIPTION,
            subscription = SubscriptionBean().apply { initializeDefaultValues(); link = "https://subscription.example/fixture" },
            hostsOverride = "private.example: 192.0.2.42", applyHosts = false)
        val bytes = ByteBufferOutput(2048, -1).also(group::serializeToBuffer).toBytes()
        val local = ProxyGroup().apply { deserializeFromBuffer(ByteBufferInput(bytes)) }
        assertEquals(group.hostsOverride, local.hostsOverride)
        assertFalse(local.applyHosts)
        group.export = true
        val share = ByteBufferOutput(2048, -1).also(group::serializeToBuffer).toBytes()
        assertFalse(String(share, Charsets.ISO_8859_1).contains("private.example"))
        val imported = ProxyGroup(hostsOverride = "stale: 192.0.2.1", applyHosts = false).apply {
            export = true; deserializeFromBuffer(ByteBufferInput(share))
        }
        assertNull(imported.hostsOverride)
        assertTrue(imported.applyHosts)
    }
    @Test fun legacyVersionTwoGetsSafeDefaultsWithoutReadingNextRecord() {
        val output = ByteBufferOutput(2048, -1)
        output.writeInt(2); output.writeLong(7); output.writeLong(8); output.writeBoolean(false)
        output.writeString("legacy"); output.writeInt(GroupType.BASIC); output.writeInt(0)
        output.writeBoolean(false); output.writeLong(-1); output.writeLong(-1); output.writeString("https://dns.example/dns-query")
        output.writeInt(123456)
        val input = ByteBufferInput(output.toBytes())
        val group = ProxyGroup().apply { deserializeFromBuffer(input) }
        assertNull(group.hostsOverride); assertTrue(group.applyHosts)
        assertEquals(123456, input.readInt())
        assertEquals("https://dns.example/dns-query", group.outboundDns)
    }
    @Test fun migrationOnlyAddsColumnsAndNeverRewritesNodeCredentialsOrAddresses() {
        val sql = mutableListOf<String>()
        val database = Proxy.newProxyInstance(SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java)) { _, method, args ->
            check(method.name == "execSQL")
            sql += args!![0] as String
            null
        } as SupportSQLiteDatabase
        SagerDatabase.MIGRATION_12_13.migrate(database)
        assertEquals(listOf(
            "ALTER TABLE `proxy_groups` ADD COLUMN `hostsOverride` TEXT",
            "ALTER TABLE `proxy_groups` ADD COLUMN `applyHosts` INTEGER NOT NULL DEFAULT 1",
        ), sql)
    }
}
