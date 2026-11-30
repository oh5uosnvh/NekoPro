package moe.matsuri.nb4a.proxy.config

import moe.matsuri.nb4a.utils.JavaUtil.gson
import java.net.URI
import java.net.URLDecoder

/** Heysocks' private encrypted TCP protocol, NOT the VLESS HTTP transport. */
object HeysocksImport {
    fun fromClash(proxy: Map<*, *>): ConfigBean {
        fun str(key: String) = proxy[key]?.toString().orEmpty()
        var server = ""
        var port = 443
        val gateway = str("gateway")
        if (gateway.isNotBlank()) {
            val colon = gateway.lastIndexOf(':')
            require(colon > 0) { "Invalid XHTTP gateway" }
            server = gateway.substring(0, colon).trim(' ', '[', ']')
            port = gateway.substring(colon + 1).trim().toIntOrNull() ?: error("Invalid XHTTP gateway port")
        }
        if (server.isBlank()) {
            server = str("gateway-server")
            port = str("gateway-port").toIntOrNull() ?: 443
        }
        if (server.isBlank()) {
            server = str("server")
            port = str("port").toIntOrNull() ?: 443
        }
        require(server.isNotBlank() && port in 1..65535) { "Invalid XHTTP server" }
        val password = str("password")
        val sess = str("sess").ifBlank { (proxy["fake-net"] as? Map<*, *>)?.get("tcp")?.toString().orEmpty() }
        val auth = str("auth").ifEmpty {
            val key2 = password.substringAfter(':', "")
            if (key2.length == 100 && key2.startsWith("31")) key2.substring(2) else key2
        }
        val outbound = linkedMapOf<String, Any>("type" to "xhttp", "server" to server, "server_port" to port)
        for ((key, value) in mapOf("password" to password, "sess" to sess, "auth" to auth, "uuid" to str("uuid"))) {
            if (value.isNotBlank()) outbound[key] = value
        }
        // As in pre26, fake TLS, landing address, padding-len and xhttp-opts are NOT core options.
        return ConfigBean().apply {
            type = 1
            name = str("name")
            config = gson.toJson(outbound)
            initializeDefaultValues()
        }
    }

    fun parseLink(link: String): ConfigBean {
        val uri = try { URI(link) } catch (_: Exception) { error("Invalid XHTTP node link") }
        require(uri.scheme.lowercase() in setOf("xhttp", "heysocks") && !uri.host.isNullOrBlank()) {
            "Invalid XHTTP node link"
        }
        fun decode(value: String) = URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
        val query = uri.rawQuery.orEmpty().split('&').filter { it.isNotEmpty() }.associate {
            val pair = it.split('=', limit = 2)
            decode(pair[0]) to decode(pair.getOrElse(1) { "" })
        }
        return fromClash(mapOf(
            "server" to uri.host.trim('[', ']'), "port" to if (uri.port < 0) 443 else uri.port,
            "name" to decode(uri.rawFragment.orEmpty()), "password" to query["password"].orEmpty(),
            "sess" to (query["sess"] ?: query["fake_net_tcp"]).orEmpty(),
            "auth" to (query["auth"] ?: query["token"]).orEmpty(),
        ))
    }
}
