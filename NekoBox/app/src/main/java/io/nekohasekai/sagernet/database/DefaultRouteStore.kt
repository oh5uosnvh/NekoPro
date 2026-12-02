package io.nekohasekai.sagernet.database

/** Catalog operations share a transaction with field-level edits and remote cache publication. */
object DefaultRouteStore {
    // Saved names are localized at insertion, so today's locale cannot identify them.
    // These are the literal 4ca3b89 resource values (with %s = 中国), plus pre26 variants.
    private val legacyNames = mapOf(
        "block_quic" to setOf(
            "Block QUIC", "屏蔽 QUIC", "遮蔽 QUIC", "Блокировать QUIC", "Блокувати QUIC",
            "مسدود کردن QUIC", "QUIC をブロック", "QUIC 차단",
        ),
        "block_ads" to setOf(
            "Block ADs", "屏蔽广告", "封鎖廣告", "Блокировать рекламу", "Блокувати рекламу",
            "مسدود کردن تبلیغات", "إعلانات كتلة", "Bloquear anuncios", "Blokir ADs",
            "Blokker annonser", "Reklamları engelle", "広告をブロック", "광고 차단",
        ),
        "play_store_cn" to setOf(
            "Play store rule for 中国", "中国 Play 商店规则", "中国 Google Play商店規則",
            "Правило Play Store для 中国", "Regla de la Play Store para 中国",
            "دستورالعمل برای فروشگاه Play 中国", "中国 için Play Store kuralı",
            "中国 の Play ストアルール", "中国의 Play 스토어 규칙",
        ),
        "bypass_domain_cn" to setOf(
            "Domain rule for 中国", "中国 域名规则", "中国 網域規則", "Правило домена для 中国",
            "Правило домену для 中国", "قاعدة المجال ل 中国", "Regla de dominio para 中国",
            "دستورالعمل برای دامنه‌های 中国", "Règle de domaine pour 中国", "Aturan domain untuk 中国",
            "Domeneregel for 中国", "中国 için etki alanı kuralı", "中国 のドメインルール", "中国의 도메인 규칙",
        ),
        "bypass_ip_cn" to setOf(
            "IP rule for 中国", "中国 IP 规则", "中国 IP 規則", "Правило IP для 中国",
            "قاعدة IP ل 中国", "Regla de IP para 中国", "دستورالعمل برای IPهای 中国",
            "Règle IP pour 中国", "IP -regel for 中国", "中国 için IP kuralı",
            "中国 の IP ルール", "中国의 IP 규칙",
        ),
    )
    private val appendNames = mapOf(
        "block_quic" to legacyNames.getValue("block_quic") - setOf("遮蔽 QUIC", "QUIC をブロック", "QUIC 차단"),
        "block_ads" to legacyNames.getValue("block_ads") - setOf("広告をブロック", "광고 차단"),
        "play_store_cn" to setOf("Play Store rules", "Play 商店规则"),
        "bypass_domain_cn" to setOf("China domain rules", "中国域名规则"),
        "bypass_ip_cn" to setOf("China IP rules", "中国 IP 规则"),
    )

    private fun adoptLegacySeeds(dao: RuleEntity.Dao, existing: List<RuleEntity>): Boolean {
        // The original initializer inserted all five CN seeds consecutively. Require a unique,
        // exact candidate for every seed, even if some rows have since been reordered or toggled.
        val seeds = legacyNames.map { (key, names) ->
            // Freeze these criteria independently of future catalog changes.
            val template = when (key) {
                "block_quic" -> RuleEntity(port = "443", network = "udp")
                "block_ads" -> RuleEntity(domains = "geosite:category-ads-all")
                "play_store_cn" -> RuleEntity(domains = "googleapis.cn")
                "bypass_domain_cn" -> RuleEntity(domains = "geosite:cn")
                else -> RuleEntity(ip = "geoip:cn")
            }
            val old = existing.singleOrNull { row ->
                row.name in names && row == template.copy(
                    id = row.id, name = row.name, userOrder = row.userOrder,
                    enabled = row.enabled, outbound = row.outbound,
                )
            } ?: return false
            key to old
        }
        if (seeds.zipWithNext().any { (first, second) -> second.second.id != first.second.id + 1 }) return false

        val taggedByKey = existing.filter { it.builtinKey.isNotEmpty() }.groupBy { it.builtinKey }
        // The buggy ensure appended a full catalog in one transaction. Require its ID layout
        // and use the remote cards to recover its original order offset. A tag alone is not
        // evidence: a restored, re-created or reordered card can legitimately look like a default.
        val items = DefaultRouteCatalog.items
        val tagged = items.map { taggedByKey[it.key]?.singleOrNull() }
        val firstId = tagged.firstOrNull()?.id
        val orderOffsets = items.indices.filter { items[it].remoteUrl != null }
            .map { index -> tagged[index]?.let { it.userOrder - index } }
        val appendOrder = orderOffsets.firstOrNull()?.takeIf {
            firstId != null && firstId > seeds.last().second.id &&
                tagged.withIndex().all { (index, row) -> row?.id == firstId + index } &&
                orderOffsets.all { offset -> offset == it }
        }

        var changed = false
        for ((key, old) in seeds) {
            if (key in taggedByKey) {
                val index = items.indexOfFirst { it.key == key }
                val duplicate = tagged[index] ?: continue
                val order = appendOrder ?: continue
                if (duplicate.name !in appendNames.getValue(key) ||
                    duplicate != DefaultRouteCatalog.defaults(index, items[index], duplicate.name).copy(
                        id = duplicate.id, userOrder = order + index,
                    )
                ) continue
                dao.deleteById(duplicate.id)
            }
            dao.updateRule(old.copy(builtinKey = key))
            changed = true
        }
        return changed
    }

    /** Repair before compiling active routes, without seeding a catalog as a side effect. */
    fun enabledRules(db: SagerDatabase): List<RuleEntity> =
        enabledRulesWith(db.rulesDao()) { work -> db.runInTransaction { work() } }

    internal fun enabledRulesWith(dao: RuleEntity.Dao, transaction: (() -> Unit) -> Unit): List<RuleEntity> {
        var result = emptyList<RuleEntity>()
        transaction {
            adoptLegacySeeds(dao, dao.allRules())
            result = dao.enabledRules()
        }
        return result
    }
    fun ensure(db: SagerDatabase, reset: Boolean = false): List<RuleEntity> =
        ensureWith(db.rulesDao(), reset, deletedKeys = {
            val undo = DeleteUndoStore(db.openHelper.writableDatabase, System.currentTimeMillis())
            if (reset) undo.resetBuiltinDeletions()
            undo.deletedBuiltinKeys()
        }) { work -> db.runInTransaction { work() } }

    /** Fake DAO seam exercises the identical operation sequence without an Android database. */
    internal fun ensureWith(dao: RuleEntity.Dao, reset: Boolean = false,
        nameOf: (DefaultRouteCatalog.Item) -> String = { it.name },
        deletedKeys: () -> Set<String> = { emptySet() },
        transaction: (() -> Unit) -> Unit): List<RuleEntity> {
        var result = emptyList<RuleEntity>()
        transaction {
            val deleted = deletedKeys()
            val before = dao.allRules()
            val existing = if (adoptLegacySeeds(dao, before)) dao.allRules() else before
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
                    if (item.key in deleted) return@forEachIndexed
                    val rule = DefaultRouteCatalog.defaults(index, item, nameOf(item))
                    rule.userOrder = if (reset) resetStart + index else nextOrder++
                    dao.createRule(rule)
                } else if (reset) {
                    val restored = DefaultRouteCatalog.defaults(index, item, nameOf(item)).copy(
                        id = old.id, userOrder = resetStart + index,
                    )
                    // A cache from an overridden source does not belong to the restored default.
                    if (item.remoteUrl != null && old.sourceUrl.ifBlank { item.remoteUrl } == item.remoteUrl) {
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
