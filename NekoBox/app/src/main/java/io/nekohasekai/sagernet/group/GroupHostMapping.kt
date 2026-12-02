package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.v2ray.StandardV2RayBean
import moe.matsuri.nb4a.proxy.config.ConfigBean

object GroupHostMapping {
    data class Target(val address: String, val multiple: Boolean)

    fun target(original: String, hosts: Map<String, List<String>>): Target {
        if (GroupHosts.isIp(original)) return Target(original, false)
        var name = original
        val seen = hashSetOf<String>()
        repeat(16) {
            if (GroupHosts.isIp(name) || !seen.add(name)) return Target(name, false)
            val key = GroupHosts.bestMatch(hosts, name) ?: return Target(name, false)
            val values = hosts.getValue(key)
            if (values.size > 1) return Target(name, true) // keep the complete RRset in DNS
            name = values.single()
        }
        return Target(name, false)
    }

    fun forBuild(source: AbstractBean, hosts: Map<String, List<String>>, apply: Boolean): AbstractBean {
        if (!apply || hosts.isEmpty() || source is ConfigBean) return source
        if (source.serverAddress == source.mappedTargetAddress && source.mappedOriginalAddress != null) return source
        val original = source.serverAddress.orEmpty()
        val target = target(original, hosts)
        if (target.multiple || target.address == original) return source
        return source.clone().apply {
            fun pin(fieldName: String) {
                val field = runCatching { javaClass.getField(fieldName) }.getOrNull() ?: return
                if ((field.get(this) as? String).isNullOrBlank()) field.set(this, original)
            }
            pin("sni")
            if (this is StandardV2RayBean && type in setOf("ws", "http", "httpupgrade", "xhttp", "splithttp")) pin("host")
            if (javaClass.simpleName == "TrojanGoBean") pin("host")
            serverAddress = target.address
        }
    }

    fun originalAddress(bean: AbstractBean): String? =
        bean.mappedOriginalAddress?.takeIf { bean.serverAddress == bean.mappedTargetAddress } ?: bean.serverAddress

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
        val mapped = target(original, hosts)
        val address = if (mapped.multiple) {
            val values = hosts[GroupHosts.bestMatch(hosts, mapped.address)].orEmpty()
            values.firstOrNull { GroupHosts.isIp(it) && ':' !in it } ?: values.firstOrNull()
        } else mapped.address
        if (address.isNullOrBlank() || address == original) return changed

        val inserted = mutableListOf<String>()
        fun pin(name: String) {
            val field = runCatching { bean.javaClass.getField(name) }.getOrNull() ?: return
            if ((field.get(bean) as? String).isNullOrBlank()) {
                field.set(bean, original)
                inserted.add(name)
            }
        }
        pin("sni")
        if ((bean is StandardV2RayBean && bean.type in setOf("ws", "http", "httpupgrade", "xhttp", "splithttp")) ||
            bean.javaClass.simpleName == "TrojanGoBean"
        ) pin("host")
        bean.mappedOriginalAddress = original
        bean.mappedTargetAddress = address
        bean.mappedIdentityFields = inserted.joinToString(",")
        bean.serverAddress = address
        return true
    }

    fun forPublicExport(bean: AbstractBean): AbstractBean =
        if (bean.mappedOriginalAddress == null) bean
        else bean.clone().also { rewrite(it, emptyMap(), false) }

    /** null inherits the local subscription snapshot; explicit empty means delete all mappings. */
    fun effective(group: ProxyGroup, subscriptionSnapshot: () -> String): Map<String, List<String>> =
        group.hostsOverride?.let(GroupHosts::parseHosts)
            ?: runCatching { GroupHosts.fromSubscription(subscriptionSnapshot()) }.getOrDefault(emptyMap())
}
