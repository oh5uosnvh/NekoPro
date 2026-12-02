package io.nekohasekai.sagernet.backup

import android.os.Parcel
import android.os.Parcelable
import com.esotericsoftware.kryo.io.ByteBufferInput
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.database.*
import io.nekohasekai.sagernet.database.preference.KeyValuePair
import io.nekohasekai.sagernet.database.preference.PublicDatabase
import io.nekohasekai.sagernet.fmt.KryoConverters
import io.nekohasekai.sagernet.ktx.app
import moe.matsuri.nb4a.utils.Util
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer

/** Keeps the pre26 Parcel/base64 envelope, using CURRENT entity codecs (hosts, DNS, native beans). */
object BackupRepository {
    data class Selection(val profiles: Boolean, val rules: Boolean, val settings: Boolean)
    data class RestorePlan(
        val profiles: List<ProxyEntity>?, val groups: List<ProxyGroup>?,
        val rules: List<RuleEntity>?, val settings: List<KeyValuePair>?,
    )

    fun encodeParcel(value: Parcelable): String {
        val parcel = Parcel.obtain()
        return try {
            value.writeToParcel(parcel, 0)
            Util.b64EncodeUrlSafe(parcel.marshall())
        } finally { parcel.recycle() }
    }

    @Synchronized
    fun export(selection: Selection): String {
        require(selection.profiles || selection.rules || selection.settings) { "Select at least one backup section" }
        val out = JSONObject().put("version", 1)
        fun array(values: List<Parcelable>) = JSONArray().apply { values.forEach { put(encodeParcel(it)) } }
        // Read each database in a consistent snapshot without rewriting any entity or setting.
        SagerDatabase.instance.runInTransaction {
            if (selection.profiles) {
                out.put("profiles", array(SagerDatabase.proxyDao.getAll()))
                out.put("groups", array(SagerDatabase.groupDao.allGroups()))
            }
            if (selection.rules) out.put("rules", array(SagerDatabase.rulesDao.allRules()))
        }
        if (selection.settings) PublicDatabase.instance.runInTransaction {
            out.put("settings", array(PublicDatabase.kvPairDao.all().filterNot { RetiredBandwidthSettings.contains(it.key) }))
        }
        return out.toString(2).also { require(it.toByteArray().size <= BackupArchive.MAX_BYTES) { "Backup exceeds size limit" } }
    }

    fun parse(bytes: ByteArray): JSONObject = JSONObject(BackupArchive.decode(bytes)).also(::validateEnvelope)

    fun validateEnvelope(content: JSONObject) {
        val version = content.opt("version")
        require(version is Number && version.toDouble() == 1.0) { "Unsupported backup format version" }
        require(listOf("profiles", "rules", "settings").any(content::has)) { "No backup sections" }
        if (content.has("profiles")) require(content.has("groups")) { "Missing groups section" }
        if (content.has("groups")) require(content.has("profiles")) { "Missing profiles section" }
        for (key in listOf("profiles", "groups", "rules", "settings")) if (content.has(key)) {
            require(content.get(key) is JSONArray) { "Invalid $key section" }
            require(content.getJSONArray(key).length() <= 100000) { "Too many backup entries" }
        }
    }

    private fun <T> decode(array: JSONArray, creator: (Parcel) -> T): List<T> = (0 until array.length()).map { i ->
        val entry = array.get(i)
        require(entry is String && entry.isNotEmpty() && entry.length <= BackupArchive.MAX_BYTES) { "Invalid backup entry $i" }
        require(entry.matches(Regex("[A-Za-z0-9_+/=\\-\\r\\n]+"))) { "Invalid base64 entry $i" }
        val bytes = Util.b64Decode(entry)
        require(bytes.isNotEmpty()) { "Empty parcel" }
        val parcel = Parcel.obtain()
        try {
            parcel.unmarshall(bytes, 0, bytes.size)
            parcel.setDataPosition(0)
            creator(parcel).also { require(parcel.dataAvail() == 0) { "Unexpected trailing parcel data" } }
        } finally { parcel.recycle() }
    }

    /** Decode and validate every selected record BEFORE stopping service or writing anything. */
    fun prepare(content: JSONObject, selection: Selection): RestorePlan {
        validateEnvelope(content)
        val decodedGroups = if (selection.profiles && content.has("profiles")) decode(content.getJSONArray("groups")) { parcel ->
            LegacyBackupCodec.group(requireNotNull(parcel.createByteArray()) { "Missing group payload" })
        } else null
        val groups = decodedGroups?.map { it.value }
        val pre26 = decodedGroups?.any { it.pre26 } == true
        val profiles = if (groups != null) decode(content.getJSONArray("profiles")) { parcel ->
            val bytes = LegacyBackupCodec.profileBytes(requireNotNull(parcel.createByteArray()) { "Missing profile payload" }, pre26)
            require(bytes.isNotEmpty()) { "Empty profile payload" }
            val input = ByteBufferInput(bytes)
            ProxyEntity().apply {
                deserializeFromBufferStrict(input)
                require(input.position() == bytes.size) { "Trailing profile payload" }
                initializeDefaultValues()
                requireBean()
            }
        } else null
        val rules = if (selection.rules && content.has("rules")) decode(content.getJSONArray("rules"), LegacyBackupCodec::rule) else null
        val settings = if (selection.settings && content.has("settings")) decode(content.getJSONArray("settings"), KeyValuePair.CREATOR::createFromParcel) else null
        fun validateIds(ids: List<Long>) {
            require(ids.all { it > 0 } && ids.toSet().size == ids.size) { "Invalid or duplicate backup IDs" }
        }
        profiles?.let { validateIds(it.map(ProxyEntity::id)) }
        groups?.let { validateIds(it.map(ProxyGroup::id)) }
        rules?.let { validateIds(it.map(RuleEntity::id)) }
        if (profiles != null && groups != null) {
            val ids = groups.map { it.id }.toSet()
            require(profiles.all { it.groupId in ids }) { "Backup profile references missing group" }
        }
        settings?.let {
            require(it.map(KeyValuePair::key).toSet().size == it.size) { "Duplicate setting keys" }
            it.forEach(::validateSetting)
        }
        require(profiles != null || rules != null || settings != null) { "Select at least one available section" }
        return RestorePlan(profiles, groups, rules, settings?.filterNot { RetiredBandwidthSettings.contains(it.key) })
    }

    @Suppress("DEPRECATION")
    private fun validateSetting(pair: KeyValuePair) {
        require(pair.key.isNotBlank()) { "Empty setting key" }
        val size = pair.value.size
        when (pair.valueType) {
            KeyValuePair.TYPE_BOOLEAN -> require(size == 1 && pair.value[0].toInt() in 0..1)
            KeyValuePair.TYPE_FLOAT, KeyValuePair.TYPE_INT -> require(size == 4)
            KeyValuePair.TYPE_LONG -> require(size == 8)
            KeyValuePair.TYPE_STRING -> Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(pair.value))
            KeyValuePair.TYPE_STRING_SET -> {
                val buffer = ByteBuffer.wrap(pair.value)
                while (buffer.hasRemaining()) {
                    require(buffer.remaining() >= 4) { "Truncated string set" }
                    val length = buffer.int
                    require(length >= 0 && length <= buffer.remaining()) { "Invalid string set length" }
                    buffer.position(buffer.position() + length)
                }
            }
            else -> error("Unsupported setting value type")
        }
    }

    /**
     * One SQLite transaction across profile DB + ATTACHed configuration DB, not two independent
     * Room commits. Both production DBs use TRUNCATE journals (SQLite super-journal atomicity).
     * Settings are inserted through bound parameters; Room's entity codecs remain untouched.
     */
    @Synchronized
    fun restore(plan: RestorePlan) {
        val room = SagerDatabase.instance
        val database = room.openHelper.writableDatabase
        val quarantine = if (plan.profiles != null) SnapshotQuarantine(
            File(app.noBackupFilesDir, "subscription_configs")
        ) else null
        var attached = false
        var committed = false
        try {
            if (plan.settings != null) {
                // Force schema creation/migration before ATTACH, outside the restore transaction.
                PublicDatabase.instance.openHelper.writableDatabase
                database.execSQL("ATTACH DATABASE ? AS backup_settings", arrayOf(app.getDatabasePath(Key.DB_PUBLIC).absolutePath))
                attached = true
                for (schema in listOf("main", "backup_settings")) {
                    database.query("PRAGMA $schema.journal_mode").use { cursor ->
                        check(cursor.moveToFirst() && cursor.getString(0).lowercase() in setOf("delete", "truncate", "persist")) {
                            "Restore requires rollback-journal databases"
                        }
                    }
                }
            }
            quarantine?.stage()
            room.runInTransaction {
                io.nekohasekai.sagernet.database.DeleteUndoStore(database, System.currentTimeMillis())
                    .clearForImport(profiles = plan.profiles != null && plan.groups != null, rules = plan.rules != null)
                if (plan.profiles != null && plan.groups != null) {
                    SagerDatabase.proxyDao.reset()
                    SagerDatabase.groupDao.reset()
                    SagerDatabase.groupDao.insert(plan.groups)
                    SagerDatabase.proxyDao.insert(plan.profiles)
                }
                if (plan.rules != null) {
                    SagerDatabase.rulesDao.reset()
                    SagerDatabase.rulesDao.insert(plan.rules)
                }
                if (plan.settings != null) {
                    database.execSQL("DELETE FROM backup_settings.KeyValuePair")
                    plan.settings.forEach {
                        database.execSQL("INSERT INTO backup_settings.KeyValuePair (`key`, valueType, value) VALUES (?, ?, ?)",
                            arrayOf(it.key, it.valueType, it.value))
                    }
                }
            }
            committed = true
        } catch (error: Throwable) {
            try { quarantine?.rollback() } catch (rollback: Throwable) { error.addSuppressed(rollback) }
            throw error
        } finally {
            // Never report a committed import as failed merely because private cache cleanup failed.
            if (attached) runCatching { database.execSQL("DETACH DATABASE backup_settings") }
            if (committed) quarantine?.discard()
        }
    }
}
