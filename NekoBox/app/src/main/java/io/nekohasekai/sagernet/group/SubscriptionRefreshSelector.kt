package io.nekohasekai.sagernet.group

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Selects a whole response for a refresh; never borrows nodes, DNS or headers from another UA. */
internal object SubscriptionRefreshSelector {
    class Response(val body: String, val userInfo: String, val title: String, val disposition: String)
    class Snapshot<N>(val userAgent: String, val response: Response, val nodes: List<N>, val adoptedDns: List<String>)
    class MissingRequiredDns : Exception()

    suspend fun <N> select(
        userAgents: List<String>, autoAdoptDns: Boolean, requireAdoptedDns: Boolean,
        fetch: suspend (String) -> Response, parse: suspend (String) -> List<N>,
        addresses: (N) -> Iterable<String>, onFailure: () -> Unit,
    ): Snapshot<N>? {
        var fallback: Snapshot<N>? = null
        var validNodesWithoutDns = false
        for (ua in userAgents) {
            currentCoroutineContext().ensureActive()
            try {
                val response = fetch(ua)
                currentCoroutineContext().ensureActive()
                val nodes = parse(response.body)
                if (nodes.isEmpty()) continue
                val policy = ClashDnsCandidates.snapshotPolicy(response.body, nodes.flatMap(addresses).distinct())
                val dns = if (autoAdoptDns) policy.auto else emptyList()
                currentCoroutineContext().ensureActive()
                if (requireAdoptedDns && dns.isEmpty()) {
                    validNodesWithoutDns = true
                    continue
                }
                val snapshot = Snapshot(ua, response, nodes, dns)
                if (policy.preferred) return snapshot
                if (fallback == null) fallback = snapshot
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                onFailure()
            }
        }
        currentCoroutineContext().ensureActive()
        if (validNodesWithoutDns) throw MissingRequiredDns()
        return fallback
    }
}
