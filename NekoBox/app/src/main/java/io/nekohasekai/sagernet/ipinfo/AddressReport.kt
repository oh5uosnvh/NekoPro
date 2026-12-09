package io.nekohasekai.sagernet.ipinfo

import com.google.common.net.InetAddresses
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import java.net.IDN
import java.util.Locale

/** Null is the self route; never convert an invalid target into a self lookup. */
internal object ReportAddress {
    fun literal(raw: String): String? {
        val text = raw.trim()
        val ip = if (text.startsWith('[') && text.endsWith(']') && ':' in text) text.substring(1, text.lastIndex) else text
        if ('%' in ip || !InetAddresses.isInetAddress(ip)) return null
        return InetAddresses.toAddrString(InetAddresses.forString(ip))
    }

    fun host(raw: String): String? {
        literal(raw)?.let { return it }
        val name = runCatching { IDN.toASCII(raw.trim().removeSuffix("."), IDN.USE_STD3_ASCII_RULES) }.getOrNull() ?: return null
        return name.lowercase(Locale.ROOT).takeIf { it.length in 1..253 && it.split('.').all { part -> part.isNotBlank() } &&
            !it.substringAfterLast('.').all(Char::isDigit) }
    }

    fun url(ip: String?): String? = if (ip == null) "https://ipx.al/json" else literal(ip)?.let { "https://ipx.al/$it/json" }
}

internal data class AddressReport(
    val ip: String, val country: String, val city: String, val asn: String, val org: String,
    val registered: String, val native: String, val type: String, val listed: Boolean?, val localLabel: String,
) {
    val hasAttribution get() = country.isNotBlank() || city.isNotBlank() || asn.isNotBlank() || org.isNotBlank() || localLabel.isNotBlank()

    companion object {
        private fun JsonObject.text(key: String) = get(key)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
        private fun JsonObject.obj(key: String) = get(key)?.takeIf { it.isJsonObject }?.asJsonObject
        private fun JsonObject.array(key: String) = get(key)?.takeIf { it.isJsonArray }?.asJsonArray
        private fun country(code: String) = code.uppercase(Locale.ROOT).takeIf { it in Locale.getISOCountries() }.orEmpty()
        fun parseGeoJs(json: String, expected: String): AddressReport? = runCatching {
            val obj = JsonParser.parseString(json).asJsonObject
            val ip = ReportAddress.literal(obj.text("ip")) ?: return null
            if (ip != expected || !IpInfoStore.isPublicRoutableIp(ip)) return null
            val asn = obj.text("asn").toLongOrNull()?.takeIf { it in 1..4294967295L }?.let { "AS$it" }.orEmpty()
            AddressReport(ip, country(obj.text("country_code")), obj.text("city"), asn, obj.text("organization_name"),
                "", "", "", null, "").takeIf { it.hasAttribution }
        }.getOrNull()

        fun parsePublic(json: String, expectedIp: String?): AddressReport? = parse(json, expectedIp)
            ?.takeIf { IpInfoStore.isPublicRoutableIp(it.ip) && (expectedIp == null || IpInfoStore.sameIp(it.ip, expectedIp)) }
        fun parse(json: String, expectedIp: String?): AddressReport? = runCatching {
            val obj = JsonParser.parseString(json).asJsonObject
            val ip = ReportAddress.literal(obj.text("ip")) ?: return null
            if (expectedIp != null && ip != ReportAddress.literal(expectedIp)) return null
            val loc = obj.obj("location")
            val nat = obj.obj("native")
            val dnsbl = obj.obj("dnsbl")
            val checks = dnsbl?.array("list")?.map { if (it.isJsonObject) it.asJsonObject.text("status") else "" }.orEmpty()
            val listed = when {
                dnsbl?.text("supported") != "true" -> null
                "listed" in checks -> true
                checks.isNotEmpty() && checks.all { it == "clean" } -> false
                else -> null
            }
            AddressReport(ip, country(loc?.text("country").orEmpty()), loc?.text("city").orEmpty(),
                obj.text("asn").removePrefix("AS").toLongOrNull()?.takeIf { it in 1..4294967295L }?.let { "AS$it" }.orEmpty(),
                obj.text("org"), country(nat?.text("regCountry").orEmpty()), nat?.text("verdict").orEmpty(),
                obj.obj("type")?.text("verdict").orEmpty(), listed,
                obj.array("cn")?.firstOrNull { it.isJsonObject && it.asJsonObject.text("name") == "纯真 (zxinc)" }?.asJsonObject?.text("text").orEmpty())
        }.getOrNull()
    }
}

/** Only a verified exit observation can supply a self IP. Entry lookups use target-specific APIs. */
internal suspend fun lookupAddressReport(ip: String?, compact: Boolean = false,
    get: suspend (String, Long) -> String?): AddressReport? {
    val expected = ip?.let(ReportAddress::literal)
    if (ip != null && (expected == null || !IpInfoStore.isPublicRoutableIp(expected))) return null
    val ipxUrl = ReportAddress.url(expected) ?: return null
    if (expected == null) return get(ipxUrl, 256 * 1024L)?.let { AddressReport.parsePublic(it, null) }

    suspend fun read(url: String, limit: Long, timeout: Long): String? = try {
        withTimeoutOrNull(timeout) { get(url, limit) }
    } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { null }

    suspend fun geoJs() = read("https://get.geojs.io/v1/ip/geo/$expected.json", 16 * 1024L, 6_000L)
        ?.let { AddressReport.parseGeoJs(it, expected) }
    if (compact) geoJs()?.let { return it }
    read(ipxUrl, 256 * 1024L, 9_000L)?.let { AddressReport.parsePublic(it, expected) }
        ?.takeIf { it.hasAttribution }?.let { return it }
    if (!compact) geoJs()?.let { return it }
    val body = read("https://ipwho.is/$expected", 64 * 1024L, 6_000L) ?: return null
    val owner = IpInfoStore.parseIpWhoisOwner(body.encodeToByteArray(), expected) ?: return null
    return AddressReport(expected, owner.countryCode.uppercase(Locale.ROOT), "", owner.asn, owner.organization,
        "", "", "", null, "").takeIf { it.hasAttribution }
}
