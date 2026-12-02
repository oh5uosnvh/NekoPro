package io.nekohasekai.sagernet.bg.proto

import android.os.SystemClock
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.ipinfo.IpInfoStore
import io.nekohasekai.sagernet.ktx.isIpAddress
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

internal class TcpLatencyTest(private val groupDns: List<String>, private val requireNodeDns: Boolean, private val timeoutMs: Int) {
    class NameNotResolved : Exception()

    suspend fun doTest(host: String, port: Int): Int {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        return withTimeoutOrNull(timeoutMs.toLong()) {
            val address = when {
                host.isIpAddress() -> host
                groupDns.isNotEmpty() || !requireNodeDns -> IpInfoStore.resolveEntry(host, groupDns, timeoutMs)
                else -> null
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
