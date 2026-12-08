package io.nekohasekai.sagernet.ipinfo

import android.os.Build
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.bg.proto.awaitLatencyCallback
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.coroutines.EmptyCoroutineContext

internal interface QuerySource : ProbeTransport {
    val selfTitle: String
    // Unkeyed (e.g. injected) sources are sheet-local by default.
    val route: QueryRoute? get() = null
    val hasEntry: Boolean get() = route?.let { it.profileId != null } ?: true
    suspend fun server(): String?
    suspend fun addresses(host: String): List<String>
    suspend fun report(ip: String?): AddressReport?
}

/** Per-query route snapshot. Never silently retry a connected probe over direct. */
internal class QueryNetwork : QuerySource {
    private val connected = DataStore.serviceState.connected
    private val profileId = if (connected) DataStore.currentProfile else 0L
    private val network = SagerNet.underlyingNetwork ?: if (!connected && Build.VERSION.SDK_INT >= 23)
        SagerNet.connectivity.activeNetwork else null
    override val route = QueryRoute(profileId.takeIf { connected }, network?.let {
        if (Build.VERSION.SDK_INT >= 23) it.networkHandle else it.hashCode().toLong()
    }, QueryRouteChanges.revisions.value)
    override val hasEntry = connected
    override val selfTitle = if (connected) "落地 IP" else "当前网络出口 IP（未连接）"
    private val port = if (connected) DataStore.mixedPort else 0
    private val client = if (connected && port !in 1..65535) null else {
        base.newBuilder().proxy(if (connected) Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", port)) else Proxy.NO_PROXY).build()
    }

    override suspend fun server(): String? = withContext(Dispatchers.IO) {
        if (profileId <= 0) return@withContext null
        val profile = SagerDatabase.proxyDao.getById(profileId) ?: return@withContext null
        if (profile.type == ProxyEntity.TYPE_CHAIN || (profile.type == ProxyEntity.TYPE_CONFIG && profile.configBean?.type != 1)) return@withContext null
        val bean = profile.requireBean()
        val server = if (bean is moe.matsuri.nb4a.proxy.config.ConfigBean) {
            // Raw single-outbound configs store the endpoint inside JSON, not in the bean placeholder.
            io.nekohasekai.sagernet.group.GroupHostMapping.entryAddresses(bean).singleOrNull()
        } else io.nekohasekai.sagernet.group.GroupHostMapping.effectiveServerAddress(bean)
        server?.let(ReportAddress::host)
    }

    override suspend fun addresses(host: String): List<String> {
        ReportAddress.literal(host)?.let { return listOf(it) }
        val name = ReportAddress.host(host) ?: return emptyList()
        val addresses = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) IpInfoStore.lookupEntryAsync(name) else {
            // Legacy system DNS has no cancellation handle. Drop late answers without holding the UI deadline.
            awaitLatencyCallback<List<InetAddress>>({}) { done ->
                Dispatchers.IO.dispatch(EmptyCoroutineContext, Runnable {
                    done(runCatching { (SagerNet.underlyingNetwork?.getAllByName(name) ?: InetAddress.getAllByName(name)).toList() }.getOrNull())
                })
            }
        }
        return addresses.orEmpty().mapNotNull { it.hostAddress?.let(ReportAddress::literal) }.filter(IpInfoStore::isUsableEntryIp).distinct()
    }

    override suspend fun report(ip: String?): AddressReport? {
        val expected = ip?.let(ReportAddress::literal)
        if ((ip != null && expected == null) || (expected != null && !IpInfoStore.isPublicRoutableIp(expected))) return null
        val url = ReportAddress.url(expected) ?: return null
        val response = fetch(url, limit = 256 * 1024L)
        if (response?.code == 200) {
            AddressReport.parsePublic(response.body, expected)?.let { return it }
        }

        // Use the same routed client: connected attribution never silently falls back to direct.
        if (expected == null) return null
        val providers = listOf(
            "https://api.ipapi.is/?q=$expected" to { body: String -> IpInfoStore.parseIpApiIsOwner(body.encodeToByteArray(), expected) },
            "https://ipwho.is/$expected" to { body: String -> IpInfoStore.parseIpWhoisOwner(body.encodeToByteArray(), expected) },
        )
        for ((providerUrl, parse) in providers) {
            val reply = fetch(providerUrl, limit = 64 * 1024L) ?: continue
            if (reply.code != 200) continue
            val owner = parse(reply.body) ?: continue
            if (!IpInfoStore.isPublicRoutableIp(owner.ip) || !IpInfoStore.sameIp(owner.ip, expected)) continue
            return AddressReport(owner.ip, owner.countryCode.uppercase(), "", owner.asn,
                owner.organization, "", "", "", null, "")
        }
        return null
    }

    override suspend fun fetch(url: String, follow: Boolean, head: Boolean, limit: Long): ProbeReply? =
        request(url, follow, head, limit, null)
    override suspend fun postJson(url: String, payload: String, limit: Long): ProbeReply? =
        request(url, false, false, limit, payload)
    private suspend fun request(url: String, follow: Boolean, head: Boolean, limit: Long, payload: String?): ProbeReply? {
        val http = client ?: return null
        val request = Request.Builder().url(url).header("User-Agent", IpInfoStore.PROBE_USER_AGENT)
            .header("Accept-Language", "en-US,en;q=0.9").apply { if (payload != null) post(payload.toRequestBody("application/json".toMediaType())) else if (head) head() }.build()
        val call = (if (follow) http else http.newBuilder().followRedirects(false).build()).newCall(request)
        return awaitLatencyCallback(call::cancel) { done -> call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = done(null)
            override fun onResponse(call: Call, response: Response) = response.use {
                done(runCatching { ProbeReply(it.code, it.request.url, it.headers, if (limit > 0) it.peekBody(limit).string() else "") }.getOrNull())
            }
        }) }
    }

    companion object {
        private val base = OkHttpClient.Builder().callTimeout(10, TimeUnit.SECONDS).followSslRedirects(false).build()
    }
}
