package io.nekohasekai.sagernet.database

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Shared Clash importer and atomic cache updates for catalog routes. */
object RemoteRouteUpdater {
    data class Result(
        val count: Int,
        val skipped: Int,
        val skippedReason: String,
        val domains: List<String>,
        val ips: List<String>,
    )

    data class BatchResult(
        val succeeded: List<Pair<String, Int>>,
        val failed: List<Pair<String, String>>,
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .followSslRedirects(false)
        .build()
    private val inFlight = HashSet<String>()

    private fun begin(key: String): Boolean = synchronized(inFlight) { inFlight.add(key) }
    private fun end(key: String) = synchronized(inFlight) { inFlight.remove(key) }

    suspend fun update(key: String): Result = updateWith(key, SagerDatabase.rulesDao, client)

    internal fun isValidSourceUrl(url: String): Boolean = parseSourceUrl(url) != null

    private fun parseSourceUrl(url: String) = url.trim().takeIf {
        it.startsWith("https://", ignoreCase = true) && it.none { ch -> ch.isWhitespace() || ch == '\\' }
    }?.toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() && it.fragment == null }

    internal suspend fun download(url: String): Result = downloadWith(url, client)

    internal suspend fun downloadWith(url: String, httpClient: OkHttpClient): Result {
        val sourceUrl = requireNotNull(parseSourceUrl(url)) { "Invalid rule URL" }
        val request = Request.Builder().url(sourceUrl).build()
        return suspendCancellableCoroutine { continuation ->
            val call = httpClient.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, error: IOException) {
                    continuation.resumeWithException(error)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = try {
                        response.use {
                            continuation.context.ensureActive()
                            readRules(it)
                        }
                    } catch (error: Exception) {
                        continuation.resumeWithException(error)
                        return
                    }
                    continuation.resume(result)
                }
            })
        }
    }

    private fun readRules(response: Response): Result {
        check(response.isSuccessful) { "HTTP ${response.code}" }
        val body = response.body ?: error("Empty response body")
        require(body.contentLength() <= RemoteRuleParser.MAX_BYTES) { "rule file too large" }
        val source = body.source()
        val buffer = okio.Buffer()
        while (true) {
            val read = source.read(buffer, minOf(8192L, RemoteRuleParser.MAX_BYTES + 1L - buffer.size))
            if (read == -1L) break
            require(buffer.size <= RemoteRuleParser.MAX_BYTES) { "rule file too large" }
        }
        return RemoteRuleParser.parse(buffer.readUtf8())
    }

    /** Merge a validated download into the same editor record, leaving other criteria and identity intact. */
    internal fun applyResult(rule: RuleEntity, sourceUrl: String, result: Result) {
        rule.sourceUrl = sourceUrl
        rule.domains = result.domains.joinToString("\n")
        rule.ip = result.ips.joinToString("\n")
        rule.cachedRuleCount = result.count
        rule.skippedRuleCount = result.skipped
        rule.subscriptionState = "ready"
        rule.lastUpdateError = result.skippedReason.take(240)
    }

    /** Test seam retains the catalog key check and the actual HTTP/parse/update path. */
    internal suspend fun updateWith(key: String, dao: RuleEntity.Dao, httpClient: OkHttpClient): Result = withContext(Dispatchers.IO) {
        check(begin(key)) { "update already in progress" }
        try {
            val item = DefaultRouteCatalog.items.firstOrNull { it.key == key }
                ?: error("Unknown built-in route")
            val rule = dao.builtin(key) ?: error("Missing built-in route")
            val sourceUrl = rule.sourceUrl.ifBlank { item.remoteUrl.orEmpty() }
            check(sourceUrl.isNotBlank()) { "Built-in route has no source" }
            try {
                val parsed = downloadWith(sourceUrl, httpClient)
                coroutineContext.ensureActive()
                // Check the source at publication, so an in-flight update cannot replace a newer source's cache.
                check(dao.updateRemoteCache(rule.id, key, rule.sourceUrl,
                    parsed.domains.joinToString("\n"), parsed.ips.joinToString("\n"),
                    parsed.count, parsed.skipped, parsed.skippedReason.take(240)) == 1) {
                    "Built-in route source changed or was removed during update"
                }
                parsed
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                coroutineContext.ensureActive()
                // Keep domains/IPs and the source URL intact; only diagnostics change.
                val diagnostic = when {
                    error.message?.startsWith("HTTP ") == true -> "remote update failed: HTTP error"
                    error.message?.contains("too large") == true -> "remote update failed: file too large"
                    error.message?.contains("no usable") == true -> "remote update failed: no usable rules"
                    error.message?.contains("not YAML") == true || error.message?.contains("no payload") == true ->
                        "remote update failed: invalid rule document"
                    else -> "remote update failed"
                }
                dao.updateRemoteError(rule.id, key, rule.sourceUrl, diagnostic)
                throw error
            }
        } finally {
            end(key)
        }
    }

    /** Updates all built-ins sequentially so each result can be reported visibly. */
    suspend fun updateAllDetailed(): BatchResult = withContext(Dispatchers.IO) {
        val succeeded = ArrayList<Pair<String, Int>>()
        val failed = ArrayList<Pair<String, String>>()
        DefaultRouteCatalog.items.forEach { item ->
            if (item.remoteUrl == null && SagerDatabase.rulesDao.builtin(item.key)?.sourceUrl.isNullOrBlank()) {
                return@forEach
            }
            try {
                succeeded += item.name to update(item.key).count
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                failed += item.name to "update failed"
            }
        }
        BatchResult(succeeded, failed)
    }

    /** Compatibility helper for callers that only need the failed names. */
    suspend fun updateAll(): List<Pair<String, String>> = updateAllDetailed().failed
}
