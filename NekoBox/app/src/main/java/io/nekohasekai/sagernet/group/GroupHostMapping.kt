package io.nekohasekai.sagernet.group

import com.google.gson.JsonParser
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.fmt.AbstractBean
import moe.matsuri.nb4a.proxy.config.ConfigBean

object GroupHostMapping {
    private fun targets(original: String, hosts: Map<String, List<String>>): List<String> {
        if (hosts.isEmpty() || GroupHosts.isIp(original)) return emptyList()
        var name = runCatching { GroupHosts.domain(original) }.getOrNull() ?: return emptyList()
        val start = name
        val seen = hashSetOf<String>()
        while (seen.add(name)) {
            val key = GroupHosts.bestMatch(hosts, name) ?: return listOf(name).filter { it != start }
            if (seen.size > 16) return emptyList()
            val values = hosts.getValue(key)
            if (values.all(GroupHosts::isIp)) return values
            name = values.single()
        }
        return emptyList()
    }

    /** One target for the card's ⇆ display and raw sockets outside the core resolver. */
    internal fun dialAddress(original: String, hosts: Map<String, List<String>>): String? =
        targets(original, hosts).let { values ->
            values.firstOrNull { GroupHosts.isIp(it) && ':' !in it } ?: values.firstOrNull()
        }

    fun originalAddress(bean: AbstractBean): String? =
        bean.mappedOriginalAddress?.takeIf { bean.serverAddress == bean.mappedTargetAddress } ?: bean.serverAddress

    /** Raw single outbounds own their server; a WireGuard endpoint may have several peers. */
    internal fun entryAddresses(bean: AbstractBean): List<String> = if (bean !is ConfigBean) {
        listOfNotNull(originalAddress(bean)?.trim()?.takeIf(String::isNotEmpty))
    } else if (bean.type != 1) {
        emptyList()
    } else runCatching {
        val config = JsonParser.parseString(bean.config.orEmpty()).asJsonObject
        buildList {
            fun addAddress(value: com.google.gson.JsonElement?) {
                (value as? com.google.gson.JsonPrimitive)?.takeIf { it.isString }?.asString
                    ?.trim()?.takeIf(String::isNotEmpty)?.let(::add)
            }
            addAddress(config["server"])
            (config["peers"] as? com.google.gson.JsonArray)?.forEach { peer ->
                addAddress((peer as? com.google.gson.JsonObject)?.get("address"))
            }
        }.distinct()
    }.getOrDefault(emptyList())

    /** Restore only addresses and identity fields we set, leaving subsequent edits intact. */
    fun rewrite(bean: AbstractBean, hosts: Map<String, List<String>>, enabled: Boolean): Boolean {
        if (bean is ConfigBean) return false
        var changed = false
        val savedOriginal = bean.mappedOriginalAddress
        if (savedOriginal != null) {
            bean.mappedIdentityFields.orEmpty().split(',').filter { it in setOf("sni", "host") }.forEach { name ->
                val field = runCatching { bean.javaClass.getField(name) }.getOrNull()
                if (field?.get(bean) == savedOriginal) field?.set(bean, "")
            }
            if (bean.serverAddress == bean.mappedTargetAddress) bean.serverAddress = savedOriginal
            bean.mappedOriginalAddress = null
            bean.mappedTargetAddress = null
            bean.mappedIdentityFields = null
            changed = true
        }
        val original = bean.serverAddress?.takeIf { it.isNotBlank() } ?: return changed
        if (!enabled || !bean.canMapping() || GroupHosts.isIp(original)) return changed
        val address = dialAddress(original, hosts) ?: return changed
        bean.mappedOriginalAddress = original
        bean.mappedTargetAddress = address
        bean.serverAddress = address
        return true
    }

    /** Keep logical identity in protocol options; the group resolver supplies the socket target. */
    internal fun forBuild(bean: AbstractBean): AbstractBean =
        if (bean.mappedOriginalAddress == null) bean
        else bean.clone().also { rewrite(it, emptyMap(), false) }

    fun forPublicExport(bean: AbstractBean): AbstractBean = forBuild(bean)

    /** null inherits the local subscription snapshot; explicit empty means delete all mappings. */
    fun effective(group: ProxyGroup, subscriptionSnapshot: () -> String): Map<String, List<String>> =
        group.hostsOverride?.let(GroupHosts::parseHosts)
            ?: runCatching { GroupHosts.fromSubscription(subscriptionSnapshot()) }.getOrDefault(emptyMap())
}
