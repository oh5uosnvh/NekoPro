package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.v2ray.StandardV2RayBean
import moe.matsuri.nb4a.proxy.config.ConfigBean

/** The stored bean is the original-address metadata. Mapping only mutates a build-local clone.
 * Restore never guesses a reverse mapping or erases a user's later SNI/address edits.
 */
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
            if (values.size > 1) return Target(original, true) // keep the complete RRset in DNS
            name = values.single()
        }
        return Target(name, false)
    }

    fun forBuild(source: AbstractBean, hosts: Map<String, List<String>>, apply: Boolean): AbstractBean {
        if (!apply || hosts.isEmpty() || source is ConfigBean) return source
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

    /** null inherits the local subscription snapshot; explicit empty means delete all mappings. */
    fun effective(group: ProxyGroup, subscriptionSnapshot: () -> String): Map<String, List<String>> =
        group.hostsOverride?.let(GroupHosts::parseHosts)
            ?: runCatching { GroupHosts.fromSubscription(subscriptionSnapshot()) }.getOrDefault(emptyMap())
}
