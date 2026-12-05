package io.nekohasekai.sagernet.group

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Selects a whole response for a refresh; never borrows nodes, DNS or headers from another UA. */
internal object SubscriptionRefreshSelector {
    class Response(val body: String, val userInfo: String, val title: String, val disposition: String)
    class Snapshot<N>(val userAgent: String, val response: Response, val nodes: List<N>, val adoptedDns: List<String>)
    class MissingRequiredDns : Exception()
    enum class Stage { DOWNLOAD, PARSE, EMPTY }

    suspend fun <N> select(
        userAgents: List<String>, autoAdoptDns: Boolean, requireAdoptedDns: Boolean,
        fetch: suspend (String) -> Response, parse: suspend (String) -> List<N>,
        addresses: (N) -> Iterable<String>, onFailure: (Stage) -> Unit,
    ): Snapshot<N>? {
        var fallback: Snapshot<N>? = null
        var fallbackHasSidebands = false
        var validNodesWithoutDns = false
        for (ua in userAgents) {
            currentCoroutineContext().ensureActive()
            var stage = Stage.DOWNLOAD
            try {
                val response = fetch(ua)
                currentCoroutineContext().ensureActive()
                stage = Stage.PARSE
                val nodes = parse(response.body)
                if (nodes.isEmpty()) {
                    onFailure(Stage.EMPTY)
                    continue
                }
                val policy = ClashDnsCandidates.snapshotPolicy(response.body, nodes.flatMap(addresses).distinct())
                val dns = if (autoAdoptDns) policy.auto else emptyList()
                currentCoroutineContext().ensureActive()
                if (requireAdoptedDns && dns.isEmpty()) {
                    validNodesWithoutDns = true
                    continue
                }
                val snapshot = Snapshot(ua, response, nodes, dns)
                if (policy.preferred) return snapshot
                if (fallback == null || !fallbackHasSidebands && policy.hasSourceSidebands) {
                    fallback = snapshot
                    fallbackHasSidebands = policy.hasSourceSidebands
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                onFailure(stage)
            }
        }
        currentCoroutineContext().ensureActive()
        if (validNodesWithoutDns) throw MissingRequiredDns()
        return fallback
    }
}
