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
            hostsOverride = "private.example: 192.0.2.42", applyHosts = false, outboundDns = "https://dns.example?token=fixture")),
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
        assertEquals("fixture-only", plan.settings!!.first { it.key == "webdavPassword" }.string)
        BackupRepository.restore(plan)
        assertEquals(exported, BackupRepository.export(all))
    }

    @Test fun malformedSelectedSectionCannotClearAnyDatabase() {
        seed()
        val before = BackupRepository.export(all)
        val broken = envelope().put("profiles", JSONArray()).put("groups", JSONArray())
            .put("settings", JSONArray().put("!not-base64"))
        assertThrows(Exception::class.java) { BackupRepository.prepare(broken, all) }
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
}
