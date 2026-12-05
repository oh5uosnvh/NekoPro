package io.nekohasekai.sagernet.group

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Selects a whole response for a refresh; never borrows nodes, DNS or headers from another UA. */
internal object SubscriptionRefreshSelector {
    private const val FALLBACK_STAGGER_MS = 120L

    class Response(val body: String, val userInfo: String, val title: String, val disposition: String)
    class Parsed<N>(val nodes: List<N>, val clashRoot: Map<*, *>? = null)
    class Snapshot<N>(
        val userAgent: String, val response: Response, val nodes: List<N>, val adoptedDns: List<String>,
        val sidebands: GroupYamlSidebands,
    )
    class MissingRequiredDns : Exception()
    enum class Stage { DOWNLOAD, PARSE, EMPTY }

    suspend fun <N> select(
        userAgents: List<String>, autoAdoptDns: Boolean, requireAdoptedDns: Boolean,
        fetch: suspend (userAgent: String, remainingMillis: Long) -> Response,
        parse: suspend (String) -> Parsed<N>, addresses: (N) -> Iterable<String>,
        onFailure: (Stage) -> Unit, timeSource: TimeSource = TimeSource.Monotonic,
    ): Snapshot<N>? {
        val deadline = timeSource.markNow() + 10.seconds
        fun remainingMillis() = (-deadline.elapsedNow()).inWholeMilliseconds
        var fallback: Snapshot<N>? = null
        var fallbackRank = -1
        var validNodesWithoutDns = false
        val visitedBodies = hashSetOf<ByteBuffer>()
        val digest = MessageDigest.getInstance("SHA-256")

        suspend fun download(ua: String): Response? {
            currentCoroutineContext().ensureActive()
            val remaining = remainingMillis()
            if (remaining <= 0) return null
            return try {
                // Bound the whole fetch, including the response body, by the same deadline
                // for every UA. Only this timeout is a download failure; user cancellation
                // still escapes to GroupUpdater, without displaying a download error.
                withTimeoutOrNull(remaining) {
                    val requestBudget = remainingMillis()
                    if (requestBudget <= 0) null
                    else fetch(ua, requestBudget).takeUnless { deadline.hasPassedNow() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                null
            }
        }

        suspend fun consider(ua: String, response: Response?): Snapshot<N>? {
            currentCoroutineContext().ensureActive()
            if (response == null) {
                onFailure(Stage.DOWNLOAD)
                return null
            }
            // Only keep the fingerprint of discarded payloads, not up to 8 MiB per UA.
            if (!visitedBodies.add(ByteBuffer.wrap(digest.digest(response.body.encodeToByteArray())))) return null
            try {
                val parsed = parse(response.body)
                if (parsed.nodes.isEmpty()) {
                    onFailure(Stage.EMPTY)
                    return null
                }
                val policy = ClashDnsCandidates.snapshotPolicy(
                    response.body, parsed.nodes.flatMap(addresses).distinct(), parsed.clashRoot,
                )
                val dns = if (autoAdoptDns) policy.auto else emptyList()
                currentCoroutineContext().ensureActive()
                if (requireAdoptedDns && dns.isEmpty()) {
                    validNodesWithoutDns = true
                    return null
                }
                val snapshot = Snapshot(ua, response, parsed.nodes, dns, policy.sidebands)
                val rank = when {
                    policy.scopedDns && policy.nodeHosts -> 5
                    policy.scopedDns -> 4
                    policy.nodeHosts -> 3
                    policy.wholeClash -> 2
                    policy.hasSourceSidebands -> 1
                    else -> 0
                }
                if (rank > fallbackRank) {
                    fallback = snapshot
                    fallbackRank = rank
                }
                // A complete routing document or node-scoped private DNS ends the search.
                // An unscoped private suggestion or Hosts-only projection remains a fallback.
                return if (policy.wholeClash || policy.scopedDns) fallback else null
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                onFailure(Stage.PARSE)
                return null
            }
        }

        val primary = userAgents.firstOrNull() ?: return null
        // Fast path: never issue a second request before evaluating the primary payload.
        consider(primary, download(primary))?.let { return it }
        // Fallback only: at most two downloads in flight, and always consume in UA order.
        // Cancel a speculative request once its earlier sibling wins; the transport's
        // cancellation handler owns releasing the in-flight response body.
        for (pair in userAgents.drop(1).chunked(2)) {
            val remaining = remainingMillis()
            if (remaining <= 0) break
            val selected = coroutineScope {
                val first = async { download(pair[0]) }
                val second = pair.getOrNull(1)?.takeIf { remaining > FALLBACK_STAGGER_MS }?.let { ua ->
                    async { delay(FALLBACK_STAGGER_MS); download(ua) }
                }
                try {
                    consider(pair[0], first.await()) ?: second?.let { consider(pair[1], it.await()) }
                } finally {
                    second?.cancel()
                }
            }
            if (selected != null) return selected
        }
        currentCoroutineContext().ensureActive()
        if (validNodesWithoutDns && fallback == null) throw MissingRequiredDns()
        return fallback
    }
}
