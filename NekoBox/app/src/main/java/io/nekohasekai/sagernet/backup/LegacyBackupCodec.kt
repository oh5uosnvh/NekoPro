package io.nekohasekai.sagernet.backup

import android.os.Parcel
import com.esotericsoftware.kryo.io.ByteBufferInput
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.*

/** pre26 and baseline reuse group v2 with different layouts: only accept a fully consumed parse. */
internal object LegacyBackupCodec {
    data class Group(val value: ProxyGroup, val pre26: Boolean)

    fun group(bytes: ByteArray): Group {
        require(bytes.isNotEmpty()) { "Empty group payload" }
        val current = runCatching {
            val input = ByteBufferInput(bytes)
            ProxyGroup().apply {
                deserializeFromBuffer(input)
                require(input.position() == bytes.size) { "Trailing group payload" }
                initializeDefaultValues()
            }
        }
        if (current.isSuccess) return Group(current.getOrThrow(), false)
        val input = ByteBufferInput(bytes)
        val version = input.readInt()
        require(version in 0..2) { "Unsupported group version" }
        val group = ProxyGroup(id = input.readLong(), userOrder = input.readLong(),
            ungrouped = input.readBoolean(), name = input.readString(), type = input.readInt())
        require(group.type in GroupType.BASIC..GroupType.SUBSCRIPTION) { "Unsupported group type" }
        if (group.type == GroupType.SUBSCRIPTION) group.subscription = subscription(input, group)
        group.order = input.readInt()
        if (version >= 1) {
            group.isSelector = input.readBoolean()
            group.frontProxy = input.readLong()
            group.landingProxy = input.readLong()
        }
        if (version >= 2 && group.type != GroupType.SUBSCRIPTION && input.readBoolean()) {
            group.subscription = subscription(input, group)
        }
        require(input.position() == bytes.size) { "Invalid legacy group payload" }
        group.initializeDefaultValues()
        return Group(group, true)
    }

    private fun subscription(input: ByteBufferInput, group: ProxyGroup): SubscriptionBean {
        val version = input.readInt()
        require(version in 0..5) { "Unsupported pre26 subscription version" }
        val sub = SubscriptionBean().apply {
            type = input.readInt(); link = input.readString()
            forceResolve = input.readBoolean(); deduplication = input.readBoolean()
            updateWhenConnectedOnly = input.readBoolean(); customUserAgent = input.readString()
            autoUpdate = input.readBoolean(); autoUpdateDelay = input.readInt(); lastUpdated = input.readInt()
            subscriptionUserinfo = input.readString()
        }
        if (version >= 2) {
            val mode = input.readInt()
            val regex = input.readString().orEmpty()
            require(mode == 0 && regex.isEmpty()) { "Legacy subscription filters are not supported by this build; deselect profiles" }
        }
        if (version >= 3) group.outboundDns = input.readString()?.takeIf { it.isNotBlank() }
        if (version >= 4) {
            val direct = input.readString().orEmpty()
            val privateDns = input.readString().orEmpty()
            val hosts = input.readString().orEmpty()
            val importedDns = input.readString().orEmpty()
            // These are different policies, not aliases for current node DNS. Never silently drop
            // tokens/overrides or import pre26's address-rewrite applyHosts as current DNS applyHosts.
            require(direct.isEmpty() && privateDns.isEmpty() && importedDns.isEmpty()) {
                "Legacy private DNS policy requires migration; deselect profiles rather than lose DNS settings"
            }
            group.hostsOverride = hosts.takeIf { it.isNotEmpty() }
        }
        if (version >= 5) {
            input.readString() // origin label, not an active policy
            val rewriteAddress = input.readBoolean()
            require(group.hostsOverride.isNullOrEmpty()) {
                "Legacy hosts address-rewrite policy requires migration; deselect profiles"
            }
            // rewriteAddress intentionally NOT assigned to current group.applyHosts.
        }
        return sub.apply { initializeDefaultValues() }
    }

    /** Convert numeric IDs only when the backup's group layout positively identifies pre26. */
    fun profileBytes(bytes: ByteArray, pre26: Boolean): ByteArray {
        if (!pre26) return bytes
        val input = ByteBufferInput(bytes)
        require(input.readInt() == 0) { "Unexpected pre26 profile version" }
        input.readLong(); input.readLong()
        val position = input.position()
        val oldType = input.readInt()
        require(oldType != 3 && oldType != 27) { "Legacy SSR/Oppa profile is not supported by this build" }
        val newType = when (oldType) { 23 -> ProxyEntity.TYPE_JUICITY; 24 -> ProxyEntity.TYPE_SNELL; else -> oldType }
        if (oldType == newType) return bytes
        val copy = bytes.copyOf()
        // Kryo ByteBufferInput/Output fixed integers are little-endian.
        for (offset in 0..3) copy[position + offset] = (newType ushr (offset * 8)).toByte()
        return copy
    }

    /**
     * RuleEntity is unversioned @Parcelize. Baseline, pre26 and route-port layouts differ.
     * Read known layouts fully, retain new fields by setters when present, otherwise fail closed
     * on non-empty metadata rather than silently removing a route policy.
     */
    fun rule(parcel: Parcel): RuleEntity {
        val start = parcel.dataPosition()
        for (extraCount in listOf(0, 7, 6)) {
            parcel.setDataPosition(start)
            val decoded = runCatching {
                val rule = RuleEntity(id = parcel.readLong(), name = requireNotNull(parcel.readString()),
                    config = requireNotNull(parcel.readString()), userOrder = parcel.readLong(),
                    enabled = parcel.readInt().also { require(it in 0..1) } == 1,
                    domains = requireNotNull(parcel.readString()), ip = requireNotNull(parcel.readString()),
                    port = requireNotNull(parcel.readString()), sourcePort = requireNotNull(parcel.readString()),
                    network = requireNotNull(parcel.readString()), source = requireNotNull(parcel.readString()),
                    protocol = requireNotNull(parcel.readString()))
                val fields = linkedMapOf<String, Any>()
                if (extraCount == 7) fields["ruleset"] = requireNotNull(parcel.readString())
                if (extraCount != 0) {
                    for (key in listOf("builtinKey", "sourceUrl", "subscriptionState", "lastUpdateError")) fields[key] = requireNotNull(parcel.readString())
                    fields["cachedRuleCount"] = parcel.readInt()
                    fields["skippedRuleCount"] = parcel.readInt()
                }
                rule.outbound = parcel.readLong()
                val size = parcel.readInt()
                require(size in 0..100000 && size <= parcel.dataAvail() / 4) { "Invalid package count" }
                rule.packages = (0 until size).map { requireNotNull(parcel.readString()) }.toSet()
                require(parcel.dataAvail() == 0) { "Trailing rule payload" }
                for ((key, value) in fields) {
                    val setter = rule.javaClass.methods.firstOrNull { it.name == "set" + key.replaceFirstChar(Char::uppercaseChar) }
                    if (setter != null) setter.invoke(rule, value)
                    else require(value == "" || value == 0) { "Unsupported legacy rule field $key; deselect rules" }
                }
                rule
            }
            if (decoded.isSuccess) return decoded.getOrThrow()
        }
        throw IllegalArgumentException("Unsupported or corrupt rule parcel; no data was changed")
    }
}
