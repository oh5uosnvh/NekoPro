package io.nekohasekai.sagernet.database

import androidx.sqlite.db.SupportSQLiteDatabase
import io.nekohasekai.sagernet.fmt.KryoConverters

enum class DeleteUndoScope { NODES, GROUPS, ROUTES }

data class DeleteUndoBatch(val id: Long, val scope: DeleteUndoScope, val groupId: Long, val count: Int)

internal enum class DeleteKind(val scope: DeleteUndoScope) {
    NODES(DeleteUndoScope.NODES), CLEAR_GROUP(DeleteUndoScope.GROUPS),
    GROUP(DeleteUndoScope.GROUPS), ROUTES(DeleteUndoScope.ROUTES),
}

/** Call mutators inside a Room transaction. Snapshot copy and removal commit together. */
internal class DeleteUndoStore(private val db: SupportSQLiteDatabase, private val now: Long) {
    companion object {
        const val CHUNK = 400
        const val WINDOW_MS = 24 * 60 * 60 * 1000L
        private val activeTables = listOf("proxy_entities", "proxy_groups", "rules")
    }

    private fun query(sql: String, vararg args: Any) = db.query(sql, args)

    fun ids(sql: String, vararg args: Any): List<Long> = query(sql, *args).use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.getLong(0)) }
    }

    private fun batch(sql: String, vararg args: Any): Pair<DeleteUndoBatch, DeleteKind>? =
        query(sql, *args).use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val kind = DeleteKind.valueOf(cursor.getString(1))
            DeleteUndoBatch(cursor.getLong(0), kind.scope, cursor.getLong(2), cursor.getInt(3)) to kind
        }

    fun get(id: Long): Pair<DeleteUndoBatch, DeleteKind>? = batch(
        "SELECT id, kind, groupId, count FROM delete_undo_batches WHERE id = ? AND expiresAt > ?",
        id, now,
    )

    fun latest(scope: DeleteUndoScope, groupId: Long?): DeleteUndoBatch? {
        val kinds = DeleteKind.entries.filter { it.scope == scope }.map { it.name }
        val args: List<Any> = kinds + listOfNotNull(now, groupId)
        val group = if (groupId == null) "" else "AND groupId = ?"
        return batch(
            "SELECT id, kind, groupId, count FROM delete_undo_batches " +
                "WHERE kind IN (${placeholders(kinds.size)}) AND expiresAt > ? $group ORDER BY id DESC LIMIT 1",
            *args.toTypedArray(),
        )?.first
    }

    private fun create(kind: DeleteKind, groupId: Long, count: Int): DeleteUndoBatch {
        val id = db.compileStatement(
            "INSERT INTO delete_undo_batches (kind, groupId, count, expiresAt) VALUES (?, ?, ?, ?)"
        ).use { statement ->
            statement.bindString(1, kind.name)
            statement.bindLong(2, groupId)
            statement.bindLong(3, count.toLong())
            statement.bindLong(4, now + WINDOW_MS)
            statement.executeInsert()
        }
        return DeleteUndoBatch(id, kind.scope, groupId, count)
    }

    private val columns = HashMap<String, String>()

    // Use explicit column names: SQLite's physical column order differs on migrated installs.
    private fun columns(table: String): String = columns.getOrPut(table) {
        query("PRAGMA table_info(`$table`)").use { cursor ->
            val index = cursor.getColumnIndexOrThrow("name")
            buildList { while (cursor.moveToNext()) add("`${cursor.getString(index)}`") }.joinToString()
        }
    }

    private fun placeholders(size: Int) = List(size) { "?" }.joinToString()

    private fun archive(table: String, batchId: Long, where: String, args: List<Long>) {
        val fields = columns(table)
        db.execSQL(
            "INSERT INTO undo_$table (batchId, $fields) SELECT ?, $fields FROM $table WHERE $where",
            (listOf(batchId) + args).toTypedArray(),
        )
        db.execSQL("DELETE FROM $table WHERE $where", args.toTypedArray())
    }

    fun removeNodes(kind: DeleteKind, groupId: Long, rowIds: Collection<Long>): DeleteUndoBatch? {
        if (rowIds.isEmpty()) return null
        return create(kind, groupId, rowIds.size).also { batch ->
            rowIds.chunked(CHUNK).forEach { chunk ->
                archive("proxy_entities", batch.id, "groupId = ? AND id IN (${placeholders(chunk.size)})",
                    listOf(groupId) + chunk)
            }
        }
    }

    fun removeGroup(groupId: Long): DeleteUndoBatch = create(DeleteKind.GROUP, groupId, 1).also { batch ->
        archive("proxy_entities", batch.id, "groupId = ?", listOf(groupId))
        archive("proxy_groups", batch.id, "id = ?", listOf(groupId))
    }

    fun removeRule(rule: RuleEntity): DeleteUndoBatch = create(DeleteKind.ROUTES, 0, 1).also { batch ->
        if (rule.builtinKey.isNotBlank()) {
            db.execSQL("INSERT OR REPLACE INTO deleted_builtin_routes (builtinKey, batchId) VALUES (?, ?)",
                arrayOf<Any>(rule.builtinKey, batch.id))
        }
        archive("rules", batch.id, "id = ?", listOf(rule.id))
    }

    fun deletedBuiltinKeys(): Set<String> = query("SELECT builtinKey FROM deleted_builtin_routes").use { cursor ->
        buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
    }

    fun resetBuiltinDeletions() {
        ids("SELECT DISTINCT batchId FROM deleted_builtin_routes").forEach(::discard)
        db.execSQL("DELETE FROM deleted_builtin_routes")
    }

    fun expiredGroups(): List<Long> = ids(
        "SELECT groupId FROM delete_undo_batches WHERE kind = ? AND expiresAt <= ?",
        DeleteKind.GROUP.name, now,
    )

    fun prune() {
        val expired = "SELECT id FROM delete_undo_batches WHERE expiresAt <= ?"
        activeTables.forEach { db.execSQL("DELETE FROM undo_$it WHERE batchId IN ($expired)", arrayOf(now)) }
        db.execSQL("DELETE FROM delete_undo_batches WHERE expiresAt <= ?", arrayOf(now))
    }

    fun clearForImport(profiles: Boolean, rules: Boolean) {
        if (profiles) {
            db.execSQL("DELETE FROM undo_proxy_entities")
            db.execSQL("DELETE FROM undo_proxy_groups")
            db.execSQL("DELETE FROM delete_undo_batches WHERE kind != 'ROUTES'")
        }
        if (rules) {
            db.execSQL("DELETE FROM undo_rules")
            db.execSQL("DELETE FROM deleted_builtin_routes")
            db.execSQL("DELETE FROM delete_undo_batches WHERE kind = 'ROUTES'")
        }
    }

    private fun discard(id: Long) {
        activeTables.forEach { db.execSQL("DELETE FROM undo_$it WHERE batchId = ?", arrayOf(id)) }
        db.execSQL("DELETE FROM delete_undo_batches WHERE id = ?", arrayOf(id))
    }

    private fun exists(sql: String, vararg args: Any) = query(sql, *args).use { it.moveToFirst() }

    private fun hasMissingChainTargets(batchId: Long): Boolean {
        val targets = query("SELECT chainBean FROM undo_proxy_entities WHERE batchId = ? AND chainBean IS NOT NULL", batchId).use { cursor ->
            buildSet {
                while (cursor.moveToNext()) {
                    addAll(KryoConverters.chainDeserialize(cursor.getBlob(0))?.proxies.orEmpty())
                }
            }
        }
        return targets.chunked(CHUNK).any { chunk ->
            // Count distinct target IDs that are still live or will be restored with the chain.
            val placeholders = placeholders(chunk.size)
            val args = chunk.toTypedArray()
            val rows = ids(
                "SELECT id FROM proxy_entities WHERE id IN ($placeholders) UNION " +
                    "SELECT id FROM undo_proxy_entities WHERE batchId = ? AND id IN ($placeholders)",
                *args, batchId, *args,
            )
            rows.size != chunk.size
        }
    }

    fun restore(batch: DeleteUndoBatch, kind: DeleteKind): Boolean {
        if (kind == DeleteKind.NODES || kind == DeleteKind.CLEAR_GROUP) {
            if (!exists("SELECT 1 FROM proxy_groups WHERE id = ?", batch.groupId)) return false
        }
        for (table in activeTables) {
            if (exists("SELECT 1 FROM undo_$table AS old JOIN $table AS live ON live.id = old.id WHERE old.batchId = ? LIMIT 1", batch.id)) {
                return false
            }
        }
        if (kind == DeleteKind.ROUTES && exists(
                "SELECT 1 FROM undo_rules AS old JOIN rules AS live ON live.builtinKey = old.builtinKey " +
                    "WHERE old.batchId = ? AND old.builtinKey != '' LIMIT 1", batch.id,
            )) return false
        if (exists(
                "SELECT 1 FROM undo_rules AS old WHERE old.batchId = ? AND old.outbound > 0 " +
                    "AND NOT EXISTS (SELECT 1 FROM proxy_entities WHERE id = old.outbound) LIMIT 1", batch.id,
            )) return false
        if (exists(
                "SELECT 1 FROM undo_proxy_groups AS old WHERE old.batchId = ? AND (" +
                    "(old.frontProxy > 0 AND NOT EXISTS (SELECT 1 FROM proxy_entities WHERE id = old.frontProxy) " +
                    "AND NOT EXISTS (SELECT 1 FROM undo_proxy_entities WHERE batchId = old.batchId AND id = old.frontProxy)) OR " +
                    "(old.landingProxy > 0 AND NOT EXISTS (SELECT 1 FROM proxy_entities WHERE id = old.landingProxy) " +
                    "AND NOT EXISTS (SELECT 1 FROM undo_proxy_entities WHERE batchId = old.batchId AND id = old.landingProxy))) LIMIT 1",
                batch.id,
            )) return false
        if (hasMissingChainTargets(batch.id)) return false

        for (table in listOf("proxy_groups", "proxy_entities", "rules")) {
            val fields = columns(table)
            db.execSQL("INSERT INTO $table ($fields) SELECT $fields FROM undo_$table WHERE batchId = ?", arrayOf(batch.id))
        }
        db.execSQL("DELETE FROM deleted_builtin_routes WHERE batchId = ?", arrayOf(batch.id))
        discard(batch.id)
        return true
    }
}
