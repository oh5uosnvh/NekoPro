package io.nekohasekai.sagernet.backup

import android.os.Parcel
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.nekohasekai.sagernet.database.*
import io.nekohasekai.sagernet.database.preference.KeyValuePair
import io.nekohasekai.sagernet.database.preference.PublicDatabase
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Run only on a disposable emulator: these tests intentionally replace fixture database rows. */
@RunWith(AndroidJUnit4::class)
class BackupRestoreInstrumentedTest {
    private val all = BackupRepository.Selection(true, true, true)
    private fun setting(value: String) = KeyValuePair("backup_fixture_setting").put(value)
    private fun envelope() = JSONObject().put("version", 1)
    private fun array(vararg entries: android.os.Parcelable) = JSONArray().apply {
        entries.forEach { put(BackupRepository.encodeParcel(it)) }
    }

    private fun seed() {
        BackupRepository.restore(BackupRepository.RestorePlan(emptyList(), listOf(ProxyGroup(id = 42, name = "before",
            hostsOverride = "private.example: 192.0.2.42", applyHosts = false,
            outboundDns = "https://dns.example?token=fixture", dohOverride = "",
            importedDnsYaml = "nameserver: [https://resolver.example/dns-query]",
            importedHostsYaml = "source.example: 192.0.2.43")),
            listOf(RuleEntity(id = 41, name = "before", domains = "example.test")), listOf(setting("before"))))
    }

    @Test fun parcelEnvelopeAndZipRoundTripKeepCurrentPrivateFieldsAndCredentials() {
        seed()
        PublicDatabase.kvPairDao.put(KeyValuePair("webdavPassword").put("fixture-only"))
        val exported = BackupRepository.export(all)
        val plan = BackupRepository.prepare(BackupRepository.parse(BackupArchive.zip(exported)), all)
        assertEquals("private.example: 192.0.2.42", plan.groups!!.single().hostsOverride)
        assertFalse(plan.groups.single().applyHosts)
        assertEquals("https://dns.example?token=fixture", plan.groups.single().outboundDns)
        assertEquals("", plan.groups.single().dohOverride)
        assertEquals("nameserver: [https://resolver.example/dns-query]", plan.groups.single().importedDnsYaml)
        assertEquals("source.example: 192.0.2.43", plan.groups.single().importedHostsYaml)
        assertEquals("fixture-only", plan.settings!!.first { it.key == "webdavPassword" }.string)
        BackupRepository.restore(plan)
        assertEquals(exported, BackupRepository.export(all))
    }

    @Test fun malformedSelectedSectionCannotClearAnyDatabase() {
        seed()
        val before = BackupRepository.export(all)
        val broken = envelope().put("profiles", JSONArray()).put("groups", JSONArray())
            .put("settings", JSONArray().put("!not-base64"))
        val failure = assertThrows(LegacyBackupException::class.java) { BackupRepository.prepare(broken, all) }
        assertTrue(failure.message!!.startsWith("settings #1:"))
        assertFalse(failure.message!!.contains("!not-base64"))
        assertEquals(before, BackupRepository.export(all))
        // Unselected payloads are not decoded and cannot prevent a profiles-only restore.
        val selected = BackupRepository.prepare(broken, BackupRepository.Selection(true, false, false))
        assertTrue(selected.profiles!!.isEmpty())
        assertNull(selected.settings)
    }

    @Test fun duplicateMissingAndInvalidSettingValuesFailBeforeMutation() {
        seed()
        val before = BackupRepository.export(all)
        val badSetting = setting("fixture").apply { valueType = KeyValuePair.TYPE_LONG; value = byteArrayOf(1) }
        for (json in listOf(
            envelope().put("profiles", JSONArray()),
            envelope().put("settings", array(setting("one"), setting("two"))),
            envelope().put("settings", array(badSetting)),
            envelope().put("rules", array(RuleEntity(id = 1), RuleEntity(id = 1))),
            JSONObject().put("version", 2).put("settings", JSONArray()),
        )) assertThrows(Exception::class.java) { BackupRepository.prepare(json, all) }
        assertEquals(before, BackupRepository.export(all))
    }

    @Test fun lateSettingsConstraintFailureRollsBackProfilesRulesAndSettingsTogether() {
        seed()
        val before = BackupRepository.export(all)
        // Bypass prepare only to inject a DB-time failure after profile/rule writes.
        val invalidPlan = BackupRepository.RestorePlan(emptyList(), listOf(ProxyGroup(id = 99, name = "after")),
            emptyList(), listOf(setting("one"), setting("two")))
        assertThrows(Exception::class.java) { BackupRepository.restore(invalidPlan) }
        assertEquals(before, BackupRepository.export(all))
    }

    @Test fun appendKeepsExistingRowsAndSettingsAndRemapsConflictingReferences() {
        val existingNode = node(7, 42, "existing")
        val existingGroup = ProxyGroup(id = 42, userOrder = 320, ungrouped = true, name = "existing")
        val existingRule = RuleEntity(id = 41, userOrder = 450, enabled = true,
            domains = "before.example", outbound = 7, builtinKey = "block_ads")
        BackupRepository.restore(BackupRepository.RestorePlan(listOf(existingNode), listOf(existingGroup),
            listOf(existingRule), listOf(setting("before"))))
        DataStore.selectedGroup = 42
        DataStore.selectedProxy = 7
        val settingsBefore = BackupRepository.export(BackupRepository.Selection(false, false, true))
        val first = node(7, 42, "imported")
        val second = node(8, 43, "landing")
        val chain = ProxyEntity(id = 9, groupId = 43).putBean(io.nekohasekai.sagernet.fmt.internal.ChainBean().apply {
            initializeDefaultValues(); proxies = mutableListOf(7L, 8L)
        })
        val json = envelope().put("profiles", array(first, second, chain))
            .put("groups", array(ProxyGroup(id = 42, userOrder = 80, ungrouped = true, name = "imported", frontProxy = 7, landingProxy = 8),
                ProxyGroup(id = 43, userOrder = 90, name = "second")))
            .put("rules", array(RuleEntity(id = 41, userOrder = 1, enabled = true, domains = "after.example", outbound = 9, builtinKey = "block_ads"),
                RuleEntity(id = 42, userOrder = 2, domains = "direct.example", outbound = -1)))
            .put("settings", array(setting("do not overwrite")))
        val plan = BackupRepository.prepare(json, BackupRepository.Selection(true, true, false))
        val added = BackupRepository.append(plan)

        val groups = SagerDatabase.groupDao.allGroups()
        val profiles = SagerDatabase.proxyDao.getAll()
        val importedNode = profiles.single { it.requireBean().name == "imported" }
        val landing = profiles.single { it.requireBean().name == "landing" }
        val importedChain = profiles.single { it.type == ProxyEntity.TYPE_CHAIN }
        assertEquals(existingGroup, groups[0])
        assertEquals("existing", profiles.single { it.id == 7L }.requireBean().name)
        assertEquals(42L, DataStore.selectedGroup)
        assertEquals(7L, DataStore.selectedProxy)
        assertEquals(settingsBefore, BackupRepository.export(BackupRepository.Selection(false, false, true)))
        assertEquals(groups.drop(1), added)
        assertFalse(added[0].ungrouped)
        assertNotEquals(42L, added[0].id)
        assertNotEquals(7L, importedNode.id)
        assertEquals(added[0].id, importedNode.groupId)
        assertEquals(added[1].id, landing.groupId)
        assertEquals(added[1].id, importedChain.groupId)
        assertEquals(importedNode.id, added[0].frontProxy)
        assertEquals(landing.id, added[0].landingProxy)
        assertEquals(listOf(importedNode.id, landing.id), importedChain.chainBean!!.proxies)
        assertEquals(listOf(7L, 8L), plan.profiles!!.last().chainBean!!.proxies)
        val rules = SagerDatabase.rulesDao.allRules()
        assertEquals(existingRule, rules[0])
        assertEquals(importedChain.id, rules[1].outbound)
        assertEquals("", rules[1].builtinKey)
        assertEquals(-1L, rules[2].outbound)
        assertEquals(listOf(450L, 451L, 452L), rules.map { it.userOrder })
    }

    @Test fun appendRejectsExternalIdsAndRollsBackAfterLateOrderFailure() {
        BackupRepository.restore(BackupRepository.RestorePlan(listOf(node(7, 42, "existing")),
            listOf(ProxyGroup(id = 42)), listOf(RuleEntity(id = 9, userOrder = Long.MAX_VALUE)), listOf(setting("before"))))
        val before = BackupRepository.export(all)
        val missing = BackupRepository.RestorePlan(null, null, listOf(RuleEntity(id = 19, outbound = 7)), null)
        assertThrows(IllegalArgumentException::class.java) { BackupRepository.append(missing) }
        assertThrows(IllegalArgumentException::class.java) {
            BackupRepository.append(BackupRepository.RestorePlan(null, null, null, listOf(setting("overwrite"))))
        }
        val late = BackupRepository.RestorePlan(listOf(node(7, 42, "rollback")), listOf(ProxyGroup(id = 42)),
            listOf(RuleEntity(id = 19, outbound = 7)), null)
        assertThrows(IllegalArgumentException::class.java) { BackupRepository.append(late) }
        assertEquals(before, BackupRepository.export(all))
    }

    private fun node(id: Long, groupId: Long, label: String): ProxyEntity = ProxyEntity(id = id, groupId = groupId)
        .putBean(io.nekohasekai.sagernet.fmt.socks.SOCKSBean().apply {
            initializeDefaultValues(); name = label; serverAddress = "proxy.example"
        })

    @Test fun baselineAndPre26RuleLayoutsDecodeWithoutChangingRuleEntity() {
        val baseline = RuleEntity(id = 7, name = "fixture", domains = "example.test", outbound = -1, packages = setOf("test.app"))
        fun decode(write: (Parcel) -> Unit): RuleEntity {
            val parcel = Parcel.obtain()
            return try { write(parcel); parcel.setDataPosition(0); LegacyBackupCodec.rule(parcel) } finally { parcel.recycle() }
        }
        assertEquals(baseline, decode { baseline.writeToParcel(it, 0) })
        val old = decode { parcel ->
            parcel.writeLong(7); parcel.writeString("fixture"); parcel.writeString(""); parcel.writeLong(0); parcel.writeInt(0)
            parcel.writeString("example.test"); repeat(6) { parcel.writeString("") }
            repeat(5) { parcel.writeString("") }; parcel.writeInt(0); parcel.writeInt(0)
            parcel.writeLong(-1); parcel.writeInt(1); parcel.writeString("test.app")
        }
        assertEquals(baseline, old)
    }

    @Test fun stariflyRemoteRuleSetsAreRestoredAndReexportedInCurrentLayout() {
        val source = "rssite:https://rules.example/app.json\nrsip:https://rules.example/cn.srs"
        val legacy = Parcel.obtain()
        val rule = try {
            legacy.writeLong(77); legacy.writeString("External rule"); legacy.writeString("")
            legacy.writeLong(3); legacy.writeInt(1)
            repeat(7) { legacy.writeString("") }
            legacy.writeString(source)
            legacy.writeLong(-1); legacy.writeInt(0)
            legacy.setDataPosition(0)
            LegacyBackupCodec.rule(legacy)
        } finally { legacy.recycle() }
        assertEquals(-1L, rule.outbound)
        assertEquals(source, rule.legacyRuleSets)
        assertTrue(rule.hasEffectiveCriteria())
        val json = envelope().put("rules", array(rule))
        val plan = BackupRepository.prepare(json, BackupRepository.Selection(false, true, false))
        assertEquals(rule, plan.rules!!.single())
    }
}
