package io.nekohasekai.sagernet.backup

import com.esotericsoftware.kryo.io.ByteBufferInput
import com.esotericsoftware.kryo.io.ByteBufferOutput
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyEntity.Companion.TYPE_ANYTLS
import io.nekohasekai.sagernet.database.ProxyEntity.Companion.TYPE_JUICITY
import io.nekohasekai.sagernet.database.ProxyEntity.Companion.TYPE_SNELL
import io.nekohasekai.sagernet.database.ProxyEntity.Companion.TYPE_SS
import io.nekohasekai.sagernet.database.ProxyEntity.Companion.TYPE_TROJAN
import io.nekohasekai.sagernet.database.ProxyEntity.Companion.TYPE_VMESS
import io.nekohasekai.sagernet.group.GroupHosts

/** Official 1.4.2, Starifly 1.4.2-rev-24 and Neko-UI 1.4.2-mg-pre26 write profile v0. */
internal object LegacyProfileBackup {
    private fun unsupported(feature: String): Nothing =
        throw LegacyBackupException("Unsupported legacy $feature; no data was changed")

    fun decode(bytes: ByteArray, groups: Map<Long, LegacyBackupCodec.Group>): ProxyEntity {
        val input = ByteBufferInput(bytes)
        val version = input.readInt()
        val id = input.readLong()
        val groupId = input.readLong()
        val group = requireNotNull(groups[groupId]) { "Backup profile references missing group" }
        if (group.format == LegacyBackupCodec.Format.CURRENT) {
            input.setPosition(0)
            return ProxyEntity().apply {
                deserializeFromBufferStrict(input)
                require(input.position() == bytes.size) { "Trailing profile payload" }
            }
        }
        require(version == 0) { "Unexpected legacy profile version" }
        val oldType = input.readInt()
        val type = when (oldType) {
            23 -> TYPE_JUICITY
            24 -> TYPE_SNELL
            27 -> unsupported("Oppa profile")
            else -> oldType
        }
        val profile = ProxyEntity(id = id, groupId = groupId, type = type, userOrder = input.readLong(),
            tx = input.readLong(), rx = input.readLong(), status = input.readInt(), ping = input.readInt(),
            uuid = input.readString().orEmpty(), error = input.readString())
        val size = input.readVarInt(true)
        require(size > 0 && size == bytes.size - input.position() - 1) { "Invalid legacy profile payload size" }
        val payload = adaptBean(type, input.readBytes(size))
        profile.dirty = input.readBoolean()
        profile.putByteArrayForBackup(payload) { extraVersion, snapshot ->
            if (extraVersion >= 2 && !snapshot.isNullOrBlank()) {
                val sameAsGroup = try {
                    GroupHosts.loadDocument(snapshot) == GroupHosts.loadDocument(group.dnsSnapshot.orEmpty())
                } catch (_: IllegalArgumentException) { false }
                if (!sameAsGroup) unsupported("per-profile DNS policy")
            }
        }
        return profile
    }

    // Fork beans have incompatible layouts even though the outer profile framing matches.
    internal fun adaptBean(type: Int, bytes: ByteArray): ByteArray {
        val input = ByteBufferInput(bytes)
        val version = input.readInt()
        val out = ByteBufferOutput(128, -1)
        fun string() { out.writeString(input.readString()) }
        fun int() { out.writeInt(input.readInt()) }
        fun bool() { out.writeBoolean(input.readBoolean()) }
        fun address() { string(); int() }
        fun muxExtras(hasMode: Boolean, hasBrutal: Boolean) {
            if (hasMode) {
                val mode = input.readInt(); input.readInt(); input.readInt()
                if (mode != 0) unsupported("Mux connection limits")
            }
            if (hasBrutal) {
                val enabled = input.readBoolean(); input.readInt(); input.readInt()
                if (enabled) unsupported("Brutal Mux")
            }
        }
        when {
            type == TYPE_SNELL && version in 1..4 -> {
                out.writeInt(3); address(); string(); int()
                val obfsMode = input.readString()
                string() // obfs host precedes obfs mode in the current layout
                out.writeString(obfsMode)
                val reuse = input.readBoolean()
                val network = if (version >= 2) input.readString().orEmpty() else ""
                val userKey = if (version >= 3) input.readString() else ""
                val mode = if (version >= 3) input.readString() else ""
                val quicProxy = version >= 4 && input.readBoolean()
                if (reuse || network.isNotEmpty() || quicProxy) unsupported("Snell reuse, network or QUIC mode")
                out.writeString(""); out.writeString(mode); out.writeString(userKey)
            }
            type == TYPE_ANYTLS && version in 1..2 -> {
                out.writeInt(3); address(); repeat(5) { string() }; bool(); string()
                val publicKey = input.readString()
                val shortId = input.readString()
                fun idleValue(): Int {
                    val raw = input.readString().orEmpty()
                    return if (raw.isEmpty()) 0 else raw.toIntOrNull()?.takeIf { it >= 0 } ?: unsupported("AnyTLS session value")
                }
                val minIdle = if (version >= 2) idleValue() else 0
                val checkInterval = if (version >= 2) idleValue() else 0
                val timeout = if (version >= 2) idleValue() else 0
                out.writeString(if (checkInterval > 0) "${checkInterval}s" else "")
                out.writeString(if (timeout > 0) "${timeout}s" else "")
                out.writeInt(minIdle); out.writeString(""); out.writeString("")
                out.writeString(publicKey); out.writeString(shortId)
            }
            type == TYPE_SS && version in 3..5 -> {
                out.writeInt(2); address(); repeat(3) { string() }; bool()
                val enabled = input.readBoolean(); input.readBoolean(); input.readInt(); input.readInt()
                if (enabled) unsupported("Shadowsocks Mux")
                muxExtras(version >= 4, version >= 5)
            }
            (type == TYPE_VMESS || type == TYPE_TROJAN) && (if (type == TYPE_TROJAN) version == 2 else version in 5..10) -> {
                if (type == TYPE_TROJAN) {
                    out.writeInt(2)
                    val inner = input.readInt()
                    if (inner !in 5..10) return bytes // Official Trojan v2 embeds StandardV2Ray v4.
                    writeV2Ray(input, out, inner, false)
                    string() // Trojan password
                } else writeV2Ray(input, out, version, true)
            }
            else -> return bytes
        }
        out.writeBytes(input.readBytes(bytes.size - input.position())) // abstract bean trailer
        return out.toBytes()
    }

    private fun writeV2Ray(input: ByteBufferInput, out: ByteBufferOutput, version: Int, vmess: Boolean) {
        fun string() { out.writeString(input.readString()) }
        fun int() { out.writeInt(input.readInt()) }
        fun bool() { out.writeBoolean(input.readBoolean()) }
        out.writeInt(8)
        string(); int() // server address and port
        string(); string() // UUID and VMess encryption / VLESS flow
        val encryption = input.readString()
        if (vmess) int() // alter ID
        val transport = input.readString()
        out.writeString(transport)
        var xhttpMode: String? = null
        var xhttpExtra: String? = null
        when (transport) {
            "tcp", "quic" -> Unit
            "ws" -> { string(); string(); int(); string() }
            "http", "httpupgrade" -> { string(); string() }
            "grpc" -> string()
            "xhttp" -> {
                string(); string()
                xhttpMode = input.readString()
                xhttpExtra = input.readString()
            }
            else -> unsupported("V2Ray transport")
        }
        val security = input.readString()
        out.writeString(security)
        if (security == "tls") {
            repeat(3) { string() }; bool(); repeat(3) { string() }
        }
        bool(); string(); int() // ECH and packet encoding
        bool(); bool(); int(); int() // standard mux
        if (version >= 7) {
            val mode = input.readInt(); input.readInt(); input.readInt()
            if (mode != 0) unsupported("Mux connection limits")
        }
        if (version >= 8) {
            val brutal = input.readBoolean(); input.readInt(); input.readInt()
            if (brutal) unsupported("Brutal Mux")
        }
        out.writeString(xhttpMode)
        out.writeString(xhttpExtra)
        out.writeString(encryption)
    }
}
