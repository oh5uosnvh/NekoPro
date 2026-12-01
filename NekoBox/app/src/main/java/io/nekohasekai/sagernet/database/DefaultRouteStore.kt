package io.nekohasekai.sagernet.database

/** Catalog operations share a transaction with field-level edits and remote cache publication.
 * Untagged pre-v14 rules are deliberately NEVER guessed from their text/name: they may be
 * user rules. They retain their IDs, criteria, enabled state, outbound and relative order.
 */
object DefaultRouteStore {
    fun ensure(db: SagerDatabase, reset: Boolean = false): List<RuleEntity> =
        ensureWith(db.rulesDao(), reset) { work -> db.runInTransaction { work() } }

    /** Fake DAO seam exercises the identical operation sequence without an Android database. */
    internal fun ensureWith(dao: RuleEntity.Dao, reset: Boolean = false,
        nameOf: (DefaultRouteCatalog.Item) -> String = { it.name },
        transaction: (() -> Unit) -> Unit): List<RuleEntity> {
        var result = emptyList<RuleEntity>()
        transaction {
            val existing = dao.allRules()
            val byKey = existing.filter { it.builtinKey.isNotBlank() }.associateBy { it.builtinKey }
            val knownKeys = DefaultRouteCatalog.items.map { it.key }.toSet()
            val custom = existing.filter { it.builtinKey !in knownKeys }
            // Initial upgrade appends defaults so existing user policy keeps precedence.
            // Explicit reset orders the catalog before custom rows without rewriting them.
            var nextOrder = (existing.maxOfOrNull { it.userOrder } ?: -1L) + 1L
            val resetStart = (custom.minOfOrNull { it.userOrder } ?: 0L) - DefaultRouteCatalog.items.size
            DefaultRouteCatalog.items.forEachIndexed { index, item ->
                val old = byKey[item.key]
                if (old == null) {
                    val rule = DefaultRouteCatalog.defaults(index, item, nameOf(item))
                    rule.userOrder = if (reset) resetStart + index else nextOrder++
                    dao.createRule(rule)
                } else if (reset) {
                    val restored = DefaultRouteCatalog.defaults(index, item, nameOf(item)).copy(
                        id = old.id, userOrder = resetStart + index,
                    )
                    if (item.remoteUrl != null) {
                        restored.domains = old.domains
                        restored.ip = old.ip
                        restored.cachedRuleCount = old.cachedRuleCount
                        restored.skippedRuleCount = old.skippedRuleCount
                        restored.subscriptionState = if (old.cachedRuleCount > 0) "stale" else "waiting"
                    }
                    dao.updateRule(restored)
                }
            }
            result = dao.allRules()
        }
        return result
    }
}
