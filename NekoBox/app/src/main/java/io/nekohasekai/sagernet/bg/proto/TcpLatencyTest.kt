package io.nekohasekai.sagernet.bg.proto

import android.os.SystemClock
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.AndroidConfigBuildEnvironment
import io.nekohasekai.sagernet.fmt.TcpEntryDnsConfig
import io.nekohasekai.sagernet.ipinfo.IpInfoStore
import io.nekohasekai.sagernet.group.GroupHostMapping
import io.nekohasekai.sagernet.ktx.isIpAddress
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

internal class TcpLatencyTest(group: ProxyGroup, private val timeoutMs: Int) {
    private val dns = TcpEntryDnsConfig.load(group, AndroidConfigBuildEnvironment)
    private val requireNodeDns = group.requiresNodeDnsAdoption() && !dns.hasScopedPolicy

    class NameNotResolved : Exception()

    suspend fun doTest(bean: AbstractBean): Int {
        val original = GroupHostMapping.originalAddress(bean).orEmpty()
        val mapped = dns.dialTarget(original)
        // Legacy persisted mappings may still provide a literal TCP target. Never
        // resolve a mapped textual A through the physical network's system DNS.
        val host = mapped ?: bean.serverAddress.orEmpty()
        val port = bean.serverPort!!
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        return withTimeoutOrNull(timeoutMs.toLong()) {
            val address = if (host.isIpAddress()) host else {
                val scoped = dns.forHost(host, mapped = mapped != null)
                val remaining = deadline - SystemClock.elapsedRealtime()
                if (remaining <= 0) throw SocketTimeoutException()
                when {
                    scoped != null -> IpInfoStore.resolveScopedEntry(host, scoped, dns.resolverTag, remaining.toInt())
                    dns.legacyResolvers.isNotEmpty() || !requireNodeDns ->
                        IpInfoStore.resolveEntry(host, dns.legacyResolvers, remaining.toInt())
                    else -> null
                }
            } ?: throw NameNotResolved()

            val socket = SagerNet.underlyingNetwork?.socketFactory?.createSocket() ?: Socket()
            socket.use {
                latencyBlocking({ runCatching { socket.close() } }) {
                    val start = SystemClock.elapsedRealtime()
                    val remaining = deadline - start
                    if (remaining <= 0) throw SocketTimeoutException()
                    socket.connect(InetSocketAddress(address, port), remaining.toInt())
                    (SystemClock.elapsedRealtime() - start).toInt()
                }
            }
        } ?: throw SocketTimeoutException()
    }
}
