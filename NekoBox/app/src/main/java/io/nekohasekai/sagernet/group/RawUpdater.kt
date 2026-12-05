package io.nekohasekai.sagernet.group

import android.os.CancellationSignal
import io.nekohasekai.sagernet.GroupOrder
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.*
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.http.HttpBean
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.fmt.hysteria.parseHysteria1Json
import io.nekohasekai.sagernet.fmt.shadowsocks.ShadowsocksBean
import io.nekohasekai.sagernet.fmt.shadowsocks.parseShadowsocks
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.trojan_go.parseTrojanGo
import io.nekohasekai.sagernet.fmt.tuic.TuicBean
import io.nekohasekai.sagernet.fmt.v2ray.StandardV2RayBean
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import io.nekohasekai.sagernet.fmt.v2ray.isTLS
import io.nekohasekai.sagernet.fmt.v2ray.setTLS
import io.nekohasekai.sagernet.fmt.v2ray.usesVlessXhttpEch
import io.nekohasekai.sagernet.fmt.wireguard.WireGuardBean
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.template.BuiltInTemplates
import libcore.Libcore
import moe.matsuri.nb4a.Protocols
import moe.matsuri.nb4a.proxy.anytls.AnyTLSBean
import moe.matsuri.nb4a.proxy.anytls.readClashRealityOptions
import moe.matsuri.nb4a.proxy.anytls.validateTlsSettings
import io.nekohasekai.sagernet.fmt.shadowsocksr.parseClashShadowsocksR
import moe.matsuri.nb4a.proxy.config.ConfigBean
import moe.matsuri.nb4a.utils.Util
import org.ini4j.Ini
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.error.YAMLException
import java.io.StringReader
import androidx.core.net.toUri
import androidx.room.withTransaction
import com.google.gson.JsonParser
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resumeWithException

@Suppress("EXPERIMENTAL_API_USAGE")
object RawUpdater : GroupUpdater() {

    private const val CLASH_META_USER_AGENT = "clash-meta"
    private const val MAX_SUBSCRIPTION_BYTES = 8L * 1024 * 1024
    private const val MAX_YAML_ALIASES = 8
    private const val MAX_YAML_NESTING_DEPTH = 20
    private val KNOWN_UNSUPPORTED_CLASH_TYPES = setOf(
        "ssh", "shadowtls", "naive", "direct", "reject", "reject-drop", "pass", "dns",
    )
    private val HTML_DOCUMENT_PREFIX = Regex("""(?is)^\s*(?:<!doctype\s+html|<html\b|<head\b|<body\b|<script\b)""")

    /**
     * Default DNS-inspection clients, most reliable first. FlClash and Clash Verge are
     * commonly served the complete profile, while plain `clash-meta` is often answered
     * with a nodes-only payload.
     */
    internal val DNS_CANDIDATE_USER_AGENTS = ClashDnsCandidates.CLIENT_USER_AGENTS

    /** Reads a subscription HTTP response body capped at [MAX_SUBSCRIPTION_BYTES] (8 MiB). */
    private fun readBoundedResponseText(response: libcore.HTTPResponse): String =
        response.getContentWithLimit(MAX_SUBSCRIPTION_BYTES).decodeToString(throwOnInvalidSequence = true)

    /** Detects HTML error/maintenance/challenge pages that must not be parsed as subscriptions. */
    private fun isLikelyHtmlDocument(text: String): Boolean =
        HTML_DOCUMENT_PREFIX.containsMatchIn(text.take(512))

    private suspend fun readSubscriptionFile(link: String): String {
        val signal = CancellationSignal()
        val activeStream = java.util.concurrent.atomic.AtomicReference<java.io.InputStream?>()
        return awaitRead({
            signal.cancel()
            runCatching { activeStream.getAndSet(null)?.close() }
        }) { checkpoint ->
            val asset = app.contentResolver.openAssetFileDescriptor(link.toUri(), "r", signal)
                ?: error(app.getString(R.string.no_proxies_found_in_subscription))
            asset.use {
                it.createInputStream().use { stream ->
                    activeStream.set(stream)
                    val bytes = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        checkpoint()
                        val count = stream.read(buffer)
                        if (count == -1) break
                        require(bytes.size() + count <= MAX_SUBSCRIPTION_BYTES) { "Configuration exceeds 8 MiB" }
                        bytes.write(buffer, 0, count)
                    }
                    bytes.toByteArray().decodeToString(throwOnInvalidSequence = true)
                }
            }
        }
    }

    // Keep the cancellation handler installed through the entire body read, and do not
    // release the group lock until the I/O child has disposed of its resources.
    private suspend fun <T> awaitRead(cancel: () -> Unit, read: (() -> Unit) -> T): T = coroutineScope {
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { cancel() }
            launch(Dispatchers.IO) {
                try {
                    ensureActive()
                    val result = read { ensureActive() }
                    ensureActive()
                    continuation.resumeWith(Result.success(result))
                } catch (e: Exception) {
                    continuation.resumeWithException(e)
                }
            }
        }
    }

    private suspend fun <T> withSubscriptionResponse(
        link: String, userAgent: String, forceProxy: Boolean, block: (libcore.HTTPResponse) -> T,
    ): T {
        val client = Libcore.newHttpClient()
        try {
            if (forceProxy) {
                client.forceSocks5(DataStore.mixedPort)
            } else {
                // Only attempt local mixedPort if NekoPro's service actually owns the port.
                if (DataStore.serviceState.started) {
                    client.trySocks5(DataStore.mixedPort)
                }
                client.tryH3Direct()
            }
            if (DataStore.appTLSVersion == "1.3") client.restrictedTLS()
            val request = client.newRequest().apply {
                if (DataStore.allowInsecureOnRequest) allowInsecure()
                setURL(link)
                setUserAgent(userAgent)
            }
            return awaitRead(request::cancel) { checkpoint ->
                val result = block(request.execute())
                checkpoint()
                result
            }
        } finally {
            client.close()
        }
    }

    /** Read-only, on demand: same source/transport as refresh, without committing a node snapshot. */
    internal suspend fun inspectSubscriptionDns(link: String): ClashDnsCandidates.Profile =
        inspectSubscriptionDns(link, DNS_CANDIDATE_USER_AGENTS)

    /**
     * Read the DNS section using a caller-supplied UA order.
     *
     * Providers gate full profiles behind specific clients: `clash-meta` may return a
     * nodes-only body while FlClash/Clash Verge receive the complete YAML. Try each UA in
     * turn and keep the first response that actually carries a DNS section; a nodes-only
     * answer from one client must not hide a complete one from the next.
     *
     * @param link Subscription URL (`http://`, `https://`, or `content://`).
     * @param userAgents Ordered client identifiers; the first usable answer wins.
     * @param forceProxy Locked proxy requirement across all UA attempts so mid-loop VPN drops fail closed.
     * @param customUserAgent Optional group custom UA tried first when non-blank.
     * @param groupId Optional group ID whose committed source can be inspected first.
     * @param preferCached When `true`, returns selectable DNS candidates from the locally cached
     * subscription file first before performing any network request.
     * @throws Exception if every HTTP attempt failed with a network/TLS/HTTP error.
     */
    internal suspend fun inspectSubscriptionDns(
        link: String,
        userAgents: List<String>,
        forceProxy: Boolean = DataStore.serviceState.connected,
        customUserAgent: String? = null,
        groupId: Long = 0L,
        preferCached: Boolean = false,
    ): ClashDnsCandidates.Profile {
        currentCoroutineContext().ensureActive()
        if (preferCached && groupId > 0L) {
            SubscriptionConfigStore.read(groupId)?.let { cached ->
                val parsedCached = ClashDnsCandidates.parseOrScanInteractive(cached.configurationText)
                if (cached.userAgent == SubscriptionConfigStore.LOCAL_EDIT_USER_AGENT ||
                    parsedCached.hasDns && parsedCached.rows.any { it.selectable != null }
                ) {
                    return parsedCached
                }
            }
        }
        if (link.startsWith("content://")) {
            val content = readSubscriptionFile(link)
            return ClashDnsCandidates.parseOrScanInteractive(content)
        }
        require(link.startsWith("http://", true) || link.startsWith("https://", true))
        val effectiveUserAgents = buildList {
            customUserAgent?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
            addAll(userAgents.ifEmpty { DNS_CANDIDATE_USER_AGENTS })
        }.distinct()
        var lastProfile: ClashDnsCandidates.Profile? = null
        var lastError: Exception? = null
        for (userAgent in effectiveUserAgents) {
            currentCoroutineContext().ensureActive()
            val profile = try {
                val body = withSubscriptionResponse(link, userAgent, forceProxy, ::readBoundedResponseText)
                ClashDnsCandidates.parseOrScanInteractive(body).also { currentCoroutineContext().ensureActive() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                lastError = e
                continue
            }
            if (profile.hasDns && profile.rows.any { it.selectable != null }) {
                return profile
            }
            if (lastProfile == null || (profile.hasDns && !lastProfile.hasDns)) {
                lastProfile = profile
            }
        }
        currentCoroutineContext().ensureActive()
        if (lastProfile == null && lastError != null) {
            throw lastError
        }
        return lastProfile ?: ClashDnsCandidates.Profile(
            emptyList(), emptyList(), false, false,
        )
    }

    /**
     * Downloads the raw subscription text using modern Clash/FlClash User-Agents first so
     * providers return the full YAML configuration (including `dns:` and protocol extensions).
     *
     * @return Pair of `(rawConfigText, winningUserAgent)`.
     */
    internal suspend fun fetchSubscriptionConfigText(
        link: String,
        userAgents: List<String> = DNS_CANDIDATE_USER_AGENTS,
        forceProxy: Boolean = DataStore.serviceState.connected,
        customUserAgent: String? = null,
        preferDocument: ((String) -> Boolean)? = null,
    ): Pair<String, String> {
        currentCoroutineContext().ensureActive()
        if (link.startsWith("content://")) {
            return readSubscriptionFile(link) to "content-uri"
        }
        require(link.startsWith("http://", true) || link.startsWith("https://", true))
        val effectiveUserAgents = buildList {
            customUserAgent?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
            addAll(userAgents.ifEmpty { DNS_CANDIDATE_USER_AGENTS })
            add(USER_AGENT)
            add("v2rayN/7.8.2")
            add("sing-box/1.14.0")
        }.distinct()

        var fallbackBody: Pair<String, String>? = null
        var lastError: Exception? = null
        for (userAgent in effectiveUserAgents) {
            currentCoroutineContext().ensureActive()
            try {
                val candidateBody = withSubscriptionResponse(link, userAgent, forceProxy) { response ->
                    readBoundedResponseText(response)
                }
                if (candidateBody.isBlank() || isLikelyHtmlDocument(candidateBody)) continue
                val preferred = preferDocument?.invoke(candidateBody) == true
                currentCoroutineContext().ensureActive()
                if (preferred) return candidateBody to userAgent
                val nodes = parseSubscription(candidateBody).orEmpty()
                if (nodes.isEmpty()) continue
                if (preferDocument == null) {
                    val addresses = nodes.flatMap(GroupHostMapping::entryAddresses).distinct()
                    val policy = ClashDnsCandidates.snapshotPolicy(candidateBody, addresses)
                    currentCoroutineContext().ensureActive()
                    if (policy.preferred) return candidateBody to userAgent
                }
                if (fallbackBody == null) fallbackBody = candidateBody to userAgent
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                lastError = e
            }
        }
        currentCoroutineContext().ensureActive()
        fallbackBody?.let { return it }
        if (lastError != null) throw lastError
        error(app.getString(R.string.group_dns_candidates_failed))
    }

    internal suspend fun loadEditableGroupConfig(groupId: Long): Pair<ProxyGroup?, StoredSubscriptionConfig?> =
        SagerDatabase.instance.withTransaction {
            val group = SagerDatabase.groupDao.getById(groupId) ?: return@withTransaction null to null
            val stored = SubscriptionConfigStore.read(groupId)
            if (stored != null || group.type != GroupType.BASIC || SubscriptionConfigStore.hasSourceFiles(groupId)) {
                return@withTransaction group to stored
            }
            val profiles = SagerDatabase.proxyDao.getByGroup(groupId)
            val draft = RecoveredGroupConfig.from(profiles) ?: return@withTransaction group to null
            group to StoredSubscriptionConfig(
                groupId, draft.content, "", RecoveredGroupConfig.revision(group, profiles), draft.profileIds,
            )
        }

    /**
     * Validates and persists an editor draft with its node updates. For basic groups, the snapshot
     * owns only the rows created by the last import.
     *
     * @return Number of nodes committed into [proxyGroup], or zero for an unowned legacy source.
     */
    suspend fun applyEditedSubscriptionConfig(
        proxyGroup: ProxyGroup,
        editedText: String,
        byUser: Boolean = true,
        expectedSnapshotAtMs: Long? = null,
        editorYaml: String? = null,
    ): Int {
        currentCoroutineContext().ensureActive()
        val parsedProxies = validateEditableConfig(editedText, preserveJsonGraph = proxyGroup.type == GroupType.BASIC)
        check(updating.add(proxyGroup.id)) { "Group update in progress" }
        val (group, count) = try {
            val current = checkNotNull(SagerDatabase.groupDao.getById(proxyGroup.id))
            check(current.type == proxyGroup.type)
            if (current.type == GroupType.BASIC) {
                current to commitImportedSnapshot(current.id, editedText, parsedProxies, expectedSnapshotAtMs, editorYaml)
            } else {
                check(current.type == GroupType.SUBSCRIPTION)
                checkSnapshotRevision(current.id, SubscriptionConfigStore.read(current.id), expectedSnapshotAtMs)
                val subscription = checkNotNull(current.subscription)
                val adopted = if (subscription.autoAdoptNodeDns == true && current.dohOverride == null &&
                    current.manualNodeDns() == null
                ) {
                    extractClashProxyServerNameservers(editorYaml ?: editedText, parsedProxies)
                } else emptyList()
                current to commitSubscriptionSnapshot(
                    proxyGroup = current,
                    subscription = subscription,
                    initialProxies = parsedProxies,
                    adoptedNodeDnsCandidate = adopted,
                    userInterface = null,
                    byUser = byUser,
                    rawSource = editedText to SubscriptionConfigStore.LOCAL_EDIT_USER_AGENT,
                    editorYaml = editorYaml,
                )
            }
        } finally {
            updating.remove(proxyGroup.id)
        }
        GroupManager.postReload(group.id)
        GroupManager.postUpdate(group)
        return count
    }

    private fun checkSnapshotRevision(groupId: Long, stored: StoredSubscriptionConfig?, expected: Long?) {
        check(stored != null || !SubscriptionConfigStore.hasSourceFiles(groupId)) { "Unreadable configuration source" }
        check(expected == null || (stored?.updatedAtMs ?: 0L) == expected) {
            "The group configuration changed while this draft was open"
        }
    }

    private suspend fun commitImportedSnapshot(
        groupId: Long, source: String, nodes: List<AbstractBean>, expectedSnapshotAtMs: Long?, editorYaml: String?,
    ): Int {
        BuiltInTemplates.formatImported(app, nodes)
        var previous: StoredSubscriptionConfig? = null
        var storedSource = false
        return try {
            SagerDatabase.instance.withTransaction {
                val group = checkNotNull(SagerDatabase.groupDao.getById(groupId))
                check(group.type == GroupType.BASIC)
                val stored = SubscriptionConfigStore.read(groupId)
                previous = stored
                val profiles = SagerDatabase.proxyDao.getByGroup(groupId)
                val ownedIds = if (expectedSnapshotAtMs != null && expectedSnapshotAtMs < 0L) {
                    checkSnapshotRevision(groupId, stored, 0L)
                    check(RecoveredGroupConfig.revision(group, profiles) == expectedSnapshotAtMs) {
                        "The group profiles changed while this draft was open"
                    }
                    checkNotNull(RecoveredGroupConfig.from(profiles)).profileIds
                } else {
                    checkSnapshotRevision(groupId, stored, expectedSnapshotAtMs)
                    checkNotNull(stored).ownedProfileIds
                }
                val sidebands = GroupYamlSidebands.read(editorYaml ?: source)
                GroupDnsManagement.rememberSidebands(group, sidebands, stored, editor = true)
                SagerDatabase.groupDao.updateGroup(group)
                if (ownedIds.isEmpty()) {
                    // Legacy saved sources carry no ownership. Do not infer ownership from card contents.
                    SubscriptionConfigStore.save(groupId, source, SubscriptionConfigStore.LOCAL_EDIT_USER_AGENT, editorYaml = editorYaml)
                    storedSource = true
                    return@withTransaction 0
                }
                val hosts = if (group.rewriteHosts) GroupDnsManagement.effectiveHosts(group, stored, sidebands) else emptyMap()
                val byId = profiles.associateBy { it.id }
                val existing = ownedIds.distinct().mapNotNull(byId::get)
                fun identity(bean: AbstractBean) = ImportedConfigProfiles.Identity(
                    bean.displayName(), GroupHostMapping.originalAddress(bean) to bean.serverPort, bean.javaClass,
                )
                val matches = ImportedConfigProfiles.matches(existing.map { identity(it.requireBean()) }, nodes.map(::identity))
                var nextOrder = SagerDatabase.proxyDao.nextOrder(group.id) ?: 1L
                val newIds = nodes.mapIndexed { index, bean ->
                    if (group.rewriteHosts) GroupHostMapping.rewrite(bean, hosts, true)
                    val entity = matches[index]?.let(existing::get)
                    if (entity == null) {
                        SagerDatabase.proxyDao.addProxy(ProxyEntity(groupId = group.id, userOrder = nextOrder++).apply {
                            putBean(bean)
                        })
                    } else {
                        val old = entity.requireBean()
                        bean.customOutboundJson = old.customOutboundJson
                        bean.customConfigJson = old.customConfigJson
                        if (old.serverAddress != bean.serverAddress || old.serverPort != bean.serverPort) {
                            GroupDnsManagement.clearEndpointCache(entity)
                        }
                        entity.putBean(bean)
                        SagerDatabase.proxyDao.updateProxy(entity)
                        entity.id
                    }
                }
                val kept = newIds.toHashSet()
                val removed = existing.filter { it.id !in kept }
                if (removed.isNotEmpty()) {
                    val removedIds = removed.map { it.id }
                    check(DurableDeleteManager.canDeleteProfiles(SagerDatabase.instance, removedIds)) {
                        "This edit would remove an active or referenced profile"
                    }
                    SagerDatabase.proxyDao.deleteProxy(removed)
                }
                SubscriptionConfigStore.save(group.id, source, SubscriptionConfigStore.LOCAL_EDIT_USER_AGENT, newIds, editorYaml)
                storedSource = true
                nodes.size
            }
        } catch (e: Throwable) {
            if (storedSource) runCatching { SubscriptionConfigStore.restore(groupId, previous) }
            throw e
        }
    }

    override suspend fun doUpdate(
        proxyGroup: ProxyGroup,
        subscription: SubscriptionBean,
        userInterface: GroupManager.Interface?,
        byUser: Boolean,
        forceProxy: Boolean,
    ) {
        currentCoroutineContext().ensureActive()
        if (proxyGroup.id > 0L && SubscriptionConfigStore.isLocalEdit(proxyGroup.id)) {
            if (!byUser) {
                Logs.d("Skipping background auto-update for locally edited subscription group ${proxyGroup.id}")
                return
            }
            if (userInterface != null &&
                !userInterface.confirm(app.getString(R.string.subscription_config_overwrite_message))
            ) {
                return
            }
        }
        val link = subscription.link.orEmpty().trim()
        // Missing DNS does not invalidate a usable feed. Commit backfills the old snapshot
        // before replacing it, independently of the group’s runtime/auto-adopt switches.
        val adoptDns = subscription.autoAdoptNodeDns == true && proxyGroup.dohOverride == null &&
            proxyGroup.manualNodeDns() == null
        var adoptedNodeDnsCandidate: List<String> = emptyList()
        var proxies: List<AbstractBean>
        var downloadedRawText: String? = null
        var downloadedSidebands: GroupYamlSidebands? = null
        var winningUserAgent = ""
        var suggestedTitle: String? = null

        if (link.startsWith("content://")) {
            val contentText = try {
                readSubscriptionFile(link)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error(app.getString(R.string.group_dns_candidates_failed))
            }
            proxies = try {
                parseSubscription(contentText).orEmpty()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error(app.getString(R.string.group_dns_candidates_refresh_failed))
            }
            if (proxies.isEmpty()) error(app.getString(R.string.no_proxies_found_in_subscription))
            if (adoptDns) adoptedNodeDnsCandidate = extractClashProxyServerNameservers(contentText, proxies)
            downloadedRawText = contentText
            winningUserAgent = "content-uri"
        } else {
            // WHY: Always prioritize FlClash / Clash Verge / clash-meta User-Agents ahead of bare
            // `NekoPro/Android/...` when no custom UA is configured. Otherwise commercial panels
            // fall back to stripped Base64 node links without `dns:` or Clash protocol metadata.
            val candidateUserAgents = buildList {
                subscription.customUserAgent?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
                addAll(DNS_CANDIDATE_USER_AGENTS)
                add(USER_AGENT)
                add("v2rayN/7.8.2")
                add("sing-box/1.14.0")
            }.distinct()

            val failedStages = mutableSetOf<SubscriptionRefreshSelector.Stage>()
            val selected = SubscriptionRefreshSelector.select(
                candidateUserAgents, adoptDns, requireAdoptedDns = false,
                fetch = { ua ->
                    withSubscriptionResponse(link, ua, forceProxy) { response ->
                        SubscriptionRefreshSelector.Response(
                            readBoundedResponseText(response),
                            Util.getStringBox(response.getHeader("Subscription-Userinfo")),
                            Util.getStringBox(response.getHeader("profile-title")),
                            Util.getStringBox(response.getHeader("content-disposition")),
                        )
                    }
                },
                parse = ::parseRefreshResponse,
                addresses = GroupHostMapping::entryAddresses,
                onFailure = { stage ->
                    failedStages.add(stage)
                    Logs.d("Subscription refresh failed at ${stage.name.lowercase()} (proxy required: $forceProxy)")
                },
            ) ?: error(app.getString(when {
                SubscriptionRefreshSelector.Stage.PARSE in failedStages -> R.string.subscription_refresh_parse_failed
                SubscriptionRefreshSelector.Stage.EMPTY in failedStages -> R.string.no_proxies_found_in_subscription
                forceProxy -> R.string.subscription_refresh_proxy_download_failed
                else -> R.string.subscription_refresh_download_failed
            }))

            proxies = selected.nodes
            adoptedNodeDnsCandidate = selected.adoptedDns
            downloadedRawText = selected.response.body
            downloadedSidebands = selected.sidebands
            winningUserAgent = selected.userAgent
            if (SubscriptionNames.needsTitle(proxyGroup.name)) {
                suggestedTitle = SubscriptionNames.fromResponse(
                    selected.response.body, selected.response.title, selected.response.disposition,
                )
            }
            subscription.subscriptionUserinfo = selected.response.userInfo
        }

        commitSubscriptionSnapshot(
            proxyGroup = proxyGroup,
            subscription = subscription,
            initialProxies = proxies,
            adoptedNodeDnsCandidate = adoptedNodeDnsCandidate,
            userInterface = userInterface,
            byUser = byUser,
            suggestedTitle = suggestedTitle ?: SubscriptionNames.fromUrl(link),
            rawSource = downloadedRawText?.let { it to winningUserAgent },
            restoreSubscriptionOrder = true,
            downloadedSidebands = downloadedSidebands,
        )
    }

    private suspend fun commitSubscriptionSnapshot(
        proxyGroup: ProxyGroup,
        subscription: SubscriptionBean,
        initialProxies: List<AbstractBean>,
        adoptedNodeDnsCandidate: List<String>,
        userInterface: GroupManager.Interface?,
        byUser: Boolean,
        suggestedTitle: String? = null,
        rawSource: Pair<String, String>? = null,
        restoreSubscriptionOrder: Boolean = false,
        editorYaml: String? = null,
        downloadedSidebands: GroupYamlSidebands? = null,
    ): Int {
        val updateContext = currentCoroutineContext()
        updateContext.ensureActive()
        val savedManualDns = proxyGroup.manualNodeDns()
        val previousSource = SubscriptionConfigStore.read(proxyGroup.id)
        val parsedSidebands = downloadedSidebands ?: GroupYamlSidebands.read(editorYaml ?: rawSource?.first)
        val sidebands = if (rawSource?.second == SubscriptionConfigStore.LOCAL_EDIT_USER_AGENT)
            parsedSidebands.withoutOverrides(proxyGroup.dohOverride ?: savedManualDns, proxyGroup.hostsOverride)
        else parsedSidebands
        val effectiveHosts = GroupDnsManagement.effectiveHosts(proxyGroup, previousSource, sidebands)
        val templateRules = BuiltInTemplates.rules(app)
        val proxiesMap = LinkedHashMap<String, AbstractBean>()
        for (proxy in initialProxies) {
            updateContext.ensureActive()
            proxy.name?.let { proxy.name = templateRules.name(it) }
            var index = 0
            var name = proxy.displayName()
            while (proxiesMap.containsKey(name)) {
                updateContext.ensureActive()
                index++
                name = name.replace(" (${index - 1})", "")
                name = "$name ($index)"
                proxy.name = name
            }
            proxiesMap[proxy.displayName()] = proxy
        }
        var proxies = proxiesMap.values.toList()

        // A group resolver or Hosts mapping must see the original node hostname.
        if (subscription.forceResolve == true && !proxyGroup.rewriteHosts && savedManualDns == null &&
            adoptedNodeDnsCandidate.isEmpty() && proxyGroup.effectiveNodeDnsList().isEmpty()
        ) {
            val addresses = proxies.flatMap(GroupHostMapping::entryAddresses)
            val importedPolicy = if (proxyGroup.dohEnabled && proxyGroup.dohOverride == null && subscription.autoAdoptNodeDns == true) {
                GroupDnsManagement.importedDoh(proxyGroup, addresses, sidebands)?.privateCandidates()?.privatePolicy
            } else null
            val manualPolicy = proxyGroup.effectiveDohPolicy()
            val unconfigured = proxies.filter { bean ->
                updateContext.ensureActive()
                val entries = GroupHostMapping.entryAddresses(bean)
                entries.none { manualPolicy.matchesNode(it) || importedPolicy?.matchesNode(it) == true } &&
                    GroupHosts.nodeRelevantHosts(effectiveHosts, entries).isEmpty()
            }
            if (unconfigured.isNotEmpty()) forceResolve(unconfigured, proxyGroup.id)
        }

        proxies = LegacySubscriptionFilter.select(
            proxies, subscription.legacyFilterMode, subscription.legacyFilterRegex,
        ) { it.displayName() }
        require(proxies.isNotEmpty()) { app.getString(R.string.no_proxies_found) }
        val exists = SagerDatabase.proxyDao.getByGroup(proxyGroup.id)
        val duplicate = ArrayList<String>()
        if (subscription.deduplication == true) {
            Logs.d("Before deduplication: ${proxies.size}")
            val uniqueProxies = LinkedHashSet<Protocols.Deduplication>()
            val uniqueNames = HashMap<Protocols.Deduplication, String>()
            for (_proxy in proxies) {
                updateContext.ensureActive()
                val proxy = Protocols.Deduplication(_proxy, _proxy.javaClass.toString())
                if (!uniqueProxies.add(proxy)) {
                    val index = uniqueProxies.indexOf(proxy)
                    if (uniqueNames.containsKey(proxy)) {
                        val name = uniqueNames[proxy]!!.replace(" ($index)", "")
                        if (name.isNotBlank()) {
                            duplicate.add("$name ($index)")
                            uniqueNames[proxy] = ""
                        }
                    }
                    duplicate.add(_proxy.displayName() + " ($index)")
                } else {
                    uniqueNames[proxy] = _proxy.displayName()
                }
            }
            uniqueProxies.retainAll(uniqueNames.keys)
            proxies = uniqueProxies.toList().map { it.bean }
        }

        Logs.d("New profiles: ${proxies.size}")
        val nameMap = proxies.associateBy { bean -> bean.displayName() }
        if (proxyGroup.rewriteHosts) {
            nameMap.values.forEach { GroupHostMapping.rewrite(it, effectiveHosts, true) }
        }
        Logs.d("Unique profiles: ${nameMap.size}")

        val toDelete = ArrayList<ProxyEntity>()
        val toReplace = HashMap<String, ProxyEntity>()
        val unmatched = ArrayList<Pair<String, ProxyEntity>>()
        for (entity in exists) {
            updateContext.ensureActive()
            val bean = entity.requireBean()
            val name = if (bean.name.isNullOrBlank() && bean.mappedOriginalAddress != null) {
                bean.clone().also { GroupHostMapping.rewrite(it, emptyMap(), false) }.displayName()
            } else entity.displayName()
            if (nameMap.contains(name) && !toReplace.containsKey(name)) {
                toReplace[name] = entity
            } else {
                unmatched.add(name to entity)
            }
        }
        // Reuse legacy rows when the only name change is the newly added flag.
        for ((name, entity) in unmatched) {
            updateContext.ensureActive()
            val oldBean = entity.requireBean()
            val formatted = if (oldBean.name.isNullOrBlank()) name else templateRules.name(name)
            val newBean = nameMap[formatted]
            if (formatted != name && newBean != null && newBean.javaClass == oldBean.javaClass && formatted !in toReplace &&
                GroupHostMapping.originalAddress(newBean) == GroupHostMapping.originalAddress(oldBean) &&
                newBean.serverPort == oldBean.serverPort
            ) {
                toReplace[formatted] = entity
            } else {
                toDelete.add(entity)
            }
        }

        val toUpdate = ArrayList<ProxyEntity>()
        val toAdd = ArrayList<ProxyEntity>()
        val added = mutableListOf<String>()
        val updated = mutableMapOf<String, String>()
        val deleted = toDelete.map { it.displayName() }

        var changed = toDelete.size
        for ((name, bean) in nameMap.entries) {
            updateContext.ensureActive()
            if (toReplace.contains(name)) {
                val entity = toReplace[name]!!
                val existsBean = entity.requireBean()
                bean.customOutboundJson = existsBean.customOutboundJson
                bean.customConfigJson = existsBean.customConfigJson
                when {
                    existsBean != bean || existsBean.name != bean.name -> {
                        changed++
                        val endpointChanged =
                            existsBean.serverAddress?.trim() != bean.serverAddress?.trim() ||
                                existsBean.serverPort != bean.serverPort
                        entity.putBean(bean)
                        if (endpointChanged) {
                            entity.entryIp = ""
                            entity.entryProvider = ""
                            entity.exitIp = ""
                            entity.exitProvider = ""
                            entity.ipInfoUpdatedAt = 0L
                        }
                        toUpdate.add(entity)
                        updated[entity.displayName()] = name
                    }
                }
            } else {
                changed++
                toAdd.add(
                    ProxyEntity(
                        groupId = proxyGroup.id,
                    ).apply {
                        putBean(bean)
                    }
                )
                added.add(name)
            }
        }

        var storedSource = false
        try {
            // Keep the Room result observable even when the caller is cancelled concurrently
            // with commit. Explicit checkpoints inside still roll back all cancellable work.
            withContext(NonCancellable) {
                SagerDatabase.instance.withTransaction {
                    updateContext.ensureActive()
                    val currentGroup = checkNotNull(SagerDatabase.groupDao.getById(proxyGroup.id))
                    check(currentGroup.type == proxyGroup.type && currentGroup.subscription?.link == subscription.link)
                    val dao = SagerDatabase.proxyDao
                    val insertedIdsByName = HashMap<String, Long>(toAdd.size)
                    updateContext.ensureActive()
                    if (toAdd.isNotEmpty()) {
                        var rank = dao.nextOrder(proxyGroup.id) ?: 1L
                        toAdd.forEach {
                            updateContext.ensureActive()
                            it.userOrder = rank++
                        }
                        val ids = dao.insertAndGetIds(toAdd)
                        added.forEachIndexed { index, name -> insertedIdsByName[name] = ids[index] }
                    }
                    updateContext.ensureActive()
                    // Ranks may have changed since we read the profiles before parsing.
                    if (toUpdate.isNotEmpty()) {
                        val ranks = dao.getUserOrders(proxyGroup.id).associate { it.id to it.userOrder }
                        toUpdate.forEach { profile -> ranks[profile.id]?.let { profile.userOrder = it } }
                        dao.updateProxy(toUpdate)
                    }
                    updateContext.ensureActive()
                    dao.deleteProxy(toDelete)

                    if (restoreSubscriptionOrder) {
                        for ((index, name) in nameMap.keys.withIndex()) {
                            updateContext.ensureActive()
                            val id = toReplace[name]?.id ?: checkNotNull(insertedIdsByName[name])
                            dao.updateUserOrder(proxyGroup.id, id, index + 1L)
                        }
                        if (currentGroup.order == GroupOrder.CUSTOM || currentGroup.order == GroupOrder.CUSTOM_MANUAL) {
                            currentGroup.order = GroupOrder.ORIGIN
                        }
                    }

                    updateContext.ensureActive()
                    if (rawSource != null) GroupDnsManagement.rememberSidebands(currentGroup, parsedSidebands, previousSource,
                        editor = rawSource.second == SubscriptionConfigStore.LOCAL_EDIT_USER_AGENT)
                    subscription.adoptedNodeDns = adoptedNodeDnsCandidate.takeIf { it.isNotEmpty() }?.joinToString("\n")
                        ?: currentGroup.subscription?.adoptedNodeDns
                    subscription.lastUpdated = (System.currentTimeMillis() / 1000).toInt()
                    proxyGroup.name = SubscriptionNames.afterRefresh(currentGroup.name, suggestedTitle)
                    proxyGroup.order = currentGroup.order
                    // Keep group settings changed while the download was in flight.
                    currentGroup.name = proxyGroup.name
                    currentGroup.subscription?.apply {
                        subscriptionUserinfo = subscription.subscriptionUserinfo
                        lastUpdated = subscription.lastUpdated
                        adoptedNodeDns = subscription.adoptedNodeDns
                    }
                    SagerDatabase.groupDao.updateGroup(currentGroup)
                    if (rawSource != null) {
                        updateContext.ensureActive()
                        SubscriptionConfigStore.save(proxyGroup.id, rawSource.first, rawSource.second, editorYaml = editorYaml)
                        storedSource = true
                    }
                    // Last rollback point: if cancel won after saving the raw source, Room rolls
                    // back and the catch below restores the previous source before release.
                    sealUpdate(proxyGroup.id, updateContext)
                }
            }
        } catch (e: Throwable) {
            if (storedSource) {
                runCatching { SubscriptionConfigStore.restore(proxyGroup.id, previousSource) }
                    .onFailure { Logs.w(it) }
            }
            throw e
        }
        val currentSelected = DataStore.selectedProxy
        if (currentSelected != 0L && toDelete.any { it.id == currentSelected }) {
            DataStore.selectedProxy = 0L
        }

        try {
            userInterface?.onUpdateSuccess(proxyGroup, changed, added, updated, deleted, duplicate, byUser)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // UI callback errors must not be presented as a failed refresh after commit.
            Logs.w(e)
        }
        return proxies.size
    }

    suspend fun parseRaw(text: String, fileName: String = ""): List<AbstractBean>? =
        parseRaw(text, fileName, forSubscription = false)

    internal suspend fun validateEditableConfig(text: String, preserveJsonGraph: Boolean = false): List<AbstractBean> {
        require(text.encodeToByteArray().size <= SubscriptionConfigFileStore.MAX_CONFIG_BYTES) {
            "Configuration exceeds 8 MiB"
        }
        val nodes = parseRaw(text, "", forSubscription = true, forConfigEditor = true, preserveJsonGraph = preserveJsonGraph).orEmpty()
        check(nodes.isNotEmpty()) { "No usable node entries in configuration" }
        return nodes
    }

    /** Only a portable DoH policy covering the accepted node domains is eligible. */
    internal fun extractClashProxyServerNameservers(text: String, proxies: List<AbstractBean>? = null): List<String> =
        ClashDnsCandidates.parse(text, proxies?.flatMap(GroupHostMapping::entryAddresses)).auto

    internal suspend fun parseSubscription(text: String): List<AbstractBean>? {
        currentCoroutineContext().ensureActive()
        return parseRaw(text, "", forSubscription = true).also {
            currentCoroutineContext().ensureActive()
        }
    }

    private suspend fun parseRefreshResponse(text: String): SubscriptionRefreshSelector.Parsed<AbstractBean> {
        var root: Map<*, *>? = null
        val nodes = parseRaw(text, "", forSubscription = true, onClashDocument = { root = it }).orEmpty()
        currentCoroutineContext().ensureActive()
        return SubscriptionRefreshSelector.Parsed(nodes, root)
    }

    // Recognize YAML-looking declarations without treating URI substrings as malformed YAML.
    private val clashProxiesKey = Regex("""(?m)^[\t ]*(?:\{[\t ]*)?(?:proxies|"proxies"|'proxies')[\t ]*:""")

    private fun importClashWebSocketOptions(bean: StandardV2RayBean, proxy: Map<*, *>) {
        fun readHost(headers: Any?) {
            (headers as? Map<*, *>)?.forEach { (key, value) ->
                if (key?.toString().equals("host", ignoreCase = true)) {
                    bean.host = value?.toString()
                }
            }
        }

        if (bean.type == "ws") {
            bean.path = proxy["ws-path"]?.toString() ?: proxy["path"]?.toString()
            readHost(proxy["ws-headers"])
        }

        val options = proxy["ws-opts"] as? Map<*, *> ?: return
        // Exact modern spelling wins over a mixed-case alias and the outer fallback.
        if (options.containsKey("path")) {
            bean.path = options["path"]?.toString()
        } else {
            options.entries.firstOrNull { it.key?.toString().equals("path", ignoreCase = true) }?.let {
                bean.path = it.value?.toString()
            }
        }

        for ((key, value) in options) {
            when (key?.toString()?.lowercase()) {
                "headers" -> readHost(value)
                "max-early-data" -> bean.wsMaxEarlyData = value?.toString()?.toIntOrNull()
                "early-data-header-name" -> bean.earlyDataHeaderName = value?.toString()
                "v2ray-http-upgrade" -> if (value?.toString().equals("true", ignoreCase = true)) {
                    bean.type = "httpupgrade"
                }
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private suspend fun parseRaw(
        rawText: String,
        fileName: String,
        forSubscription: Boolean,
        forConfigEditor: Boolean = false,
        preserveJsonGraph: Boolean = false,
        onClashDocument: ((Map<*, *>) -> Unit)? = null,
    ): List<AbstractBean>? {
        val parseContext = currentCoroutineContext()
        val checkpoint = { parseContext.ensureActive() }
        checkpoint()
        val text = rawText.removePrefix("\uFEFF")
        val proxies = mutableListOf<AbstractBean>()
        val hasClashDeclaration = clashProxiesKey.containsMatchIn(text) ||
            (forConfigEditor && SubscriptionEditorFormat.hasFlowProxies(text))

        if (hasClashDeclaration || (!forSubscription && text.contains("proxies:"))) {

            // clash & meta

            try {

                val loaderOptions = LoaderOptions().apply {
                    codePointLimit = 8 * 1024 * 1024 // 8 MiB YAML bomb guard
                    setAllowRecursiveKeys(false)
                    maxAliasesForCollections = MAX_YAML_ALIASES
                    nestingDepthLimit = MAX_YAML_NESTING_DEPTH
                    // Refresh exposes this root to DNS/Hosts, which have always required unique keys.
                    isAllowDuplicateKeys = !forConfigEditor && onClashDocument == null
                }
                val yaml = try {
                    val dumper = org.yaml.snakeyaml.DumperOptions()
                    val representer = org.yaml.snakeyaml.representer.Representer(dumper)
                    Yaml(SafeConstructor(loaderOptions), representer, dumper, loaderOptions).load<Any?>(checkingReader(text, checkpoint)) as? Map<*, *>
                } catch (_: StackOverflowError) {
                    throw YAMLException("Clash YAML exceeded safe nesting depth")
                } ?: throw YAMLException("Clash YAML root must be a mapping")

                val globalClientFingerprint = yaml["global-client-fingerprint"]?.toString() ?: ""

                val rawProxies = (yaml["proxies"] as? List<*>) ?: error(
                    app.getString(R.string.no_proxies_found_in_file)
                )

                fun Map<*, *>.optStr(key: String): String? = this[key]?.toString()
                fun Map<*, *>.optInt(key: String): Int? = this[key]?.toString()?.trim()?.toIntOrNull()
                fun Map<*, *>.optBool(key: String): Boolean = when (val v = this[key]) {
                    is Boolean -> v
                    is Number -> v.toInt() != 0
                    else -> v?.toString()?.let { it.equals("true", ignoreCase = true) || it == "1" } == true
                }

                var skippedKnownUnsupported = 0
                val localEnvelopes = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<AbstractBean, Boolean>())
                for (rawEntry in rawProxies) {
                    checkpoint()
                    val proxy = rawEntry as? Map<*, *> ?: continue
                    runCatching {
                        // Note: YAML numbers parsed as "Long"
                        val proxyType = proxy.optStr("type")?.lowercase()
                        when (proxyType) {
                            "xhttp" -> proxies.add(
                                moe.matsuri.nb4a.proxy.config.HeysocksImport.fromClash(proxy)
                            )
                            "ninja", "oppa" -> proxies.add(
                                moe.matsuri.nb4a.proxy.config.PrivateOutboundImport.fromClash(proxy)
                            )
                            "nekopro" -> {
                                // A local editor envelope for nodes without a lossless Clash mapping.
                                // Never enable these records for downloaded subscriptions.
                                check(forConfigEditor) { "Editor node envelope in external YAML" }
                                val link = checkNotNull(proxy["uri"] as? String)
                                check(link.startsWith("sn://") && '\r' !in link && '\n' !in link)
                                val bean = parseConfigNodeLinks(link).single().apply {
                                    name = proxy["name"]?.toString() ?: name
                                }
                                localEnvelopes.add(bean)
                                proxies.add(bean)
                            }
                            "socks5" -> {
                                val server = proxy.optStr("server") ?: return@runCatching
                                val port = proxy.optInt("port") ?: return@runCatching
                                proxies.add(SOCKSBean().apply {
                                    serverAddress = server
                                    serverPort = port
                                    username = proxy.optStr("username")
                                    password = proxy.optStr("password")
                                    name = proxy.optStr("name")
                                })
                            }

                            "http" -> {
                                val server = proxy.optStr("server") ?: return@runCatching
                                val port = proxy.optInt("port") ?: return@runCatching
                                proxies.add(HttpBean().apply {
                                    serverAddress = server
                                    serverPort = port
                                    username = proxy.optStr("username")
                                    password = proxy.optStr("password")
                                    setTLS(proxy.optBool("tls"))
                                    sni = proxy.optStr("sni") ?: proxy.optStr("servername")
                                    name = proxy.optStr("name")
                                    allowInsecure = proxy.optBool("skip-cert-verify")
                                })
                            }

                            "ssr", "shadowsocksr" -> proxies.add(parseClashShadowsocksR(proxy))

                            "ss", "viewturbo" -> {
                                val server = proxy.optStr("server") ?: return@runCatching
                                val port = proxy.optInt("port") ?: return@runCatching
                                val cipher = proxy.optStr("cipher") ?: return@runCatching
                                val ssPlugin = mutableListOf<String>()
                                val pluginName = proxy.optStr("plugin")
                                if (!pluginName.isNullOrBlank()) {
                                    val opts = proxy["plugin-opts"] as? Map<*, *> ?: emptyMap<Any, Any>()
                                    when (pluginName) {
                                        "obfs" -> {
                                            ssPlugin.apply {
                                                add("obfs-local")
                                                add("obfs=" + (opts.optStr("mode") ?: ""))
                                                add("obfs-host=" + (opts.optStr("host") ?: ""))
                                            }
                                        }

                                        "v2ray-plugin" -> {
                                            ssPlugin.apply {
                                                add("v2ray-plugin")
                                                add("mode=" + (opts.optStr("mode") ?: ""))
                                                if (opts.optBool("tls")) add("tls")
                                                add("host=" + (opts.optStr("host") ?: ""))
                                                add("path=" + (opts.optStr("path") ?: ""))
                                                if (opts.optBool("mux")) add("mux=8")
                                            }
                                        }
                                    }
                                }
                                proxies.add(ShadowsocksBean().apply {
                                    serverAddress = server
                                    serverPort = port
                                    password = GroupYamlMarkers.viewTurbo(
                                        proxy.optStr("password"), explicit = proxyType == "viewturbo",
                                    )
                                    method = clashCipher(cipher)
                                    plugin = ssPlugin.joinToString(";")
                                    name = proxy.optStr("name")
                                })
                            }

                            "vmess", "vless", "trojan", "x365", "fastup" -> {
                                val bean = when (proxyType) {
                                    "vmess" -> VMessBean()
                                    "vless", "x365" -> VMessBean().apply {
                                        alterId = -1
                                        packetEncoding = 2 // clash meta default XUDP
                                    }

                                    "trojan", "fastup" -> TrojanBean().apply {
                                        security = "tls"
                                    }

                                    else -> error("impossible")
                                }

                                bean.serverAddress = proxy.optStr("server") ?: return@runCatching
                                bean.serverPort = proxy.optInt("port") ?: return@runCatching
                                // Resolve the UUID marker before checking isVLESS in the scalar pass.
                                when (bean) {
                                    is VMessBean -> bean.uuid = GroupYamlMarkers.x365(
                                        proxy.optStr("uuid"), explicit = proxyType == "x365",
                                    )
                                    is TrojanBean -> bean.password = GroupYamlMarkers.fastup(
                                        proxy.optStr("password"), explicit = proxyType == "fastup",
                                    )
                                }

                                // Pass 1: parse core scalar options before transport/reality sub-maps
                                // so field ordering in YAML cannot overwrite derived settings.
                                for ((rawKey, rawVal) in proxy) {
                                    val key = rawKey?.toString() ?: continue
                                    when (key) {
                                        "name" -> bean.name = rawVal?.toString()
                                        "mpw" -> if (bean is TrojanBean) bean.mpw = rawVal?.toString()

                                        "alterId" -> if (bean is VMessBean && !bean.isVLESS) bean.alterId =
                                            rawVal?.toString()?.toIntOrNull()

                                        "cipher" -> if (bean is VMessBean && !bean.isVLESS) bean.encryption =
                                            rawVal?.toString()

                                        "flow" -> if (bean is VMessBean && bean.isVLESS) {
                                            rawVal?.toString()?.let {
                                                if (it.contains("xtls-rprx-vision")) {
                                                    bean.encryption = "xtls-rprx-vision"
                                                }
                                            }
                                        }

                                        "encryption" -> if (bean is VMessBean && bean.isVLESS) {
                                            bean.vlessEncryption = rawVal?.toString()
                                        }

                                        "packet-encoding" -> if (bean is VMessBean) {
                                            bean.packetEncoding = when (rawVal?.toString()) {
                                                "packetaddr" -> 1
                                                "xudp" -> 2
                                                else -> 0
                                            }
                                        }

                                        "tls" -> if (bean is VMessBean) {
                                            bean.security =
                                                if (proxy.optBool("tls")) "tls" else ""
                                        }

                                        "servername", "sni" -> bean.sni = rawVal?.toString()

                                        "alpn" -> bean.alpn = when (rawVal) {
                                            is List<*> -> rawVal.mapNotNull { it?.toString() }.joinToString("\n")
                                            is String -> rawVal
                                            else -> bean.alpn
                                        }

                                        "skip-cert-verify" -> bean.allowInsecure =
                                            proxy.optBool("skip-cert-verify")

                                        "client-fingerprint" -> rawVal?.toString()?.let {
                                            bean.utlsFingerprint = it
                                        }

                                        "network" -> {
                                            when (rawVal?.toString()?.lowercase()) {
                                                "h2", "http" -> bean.type = "http"
                                                "ws", "grpc" -> bean.type = rawVal.toString().lowercase()
                                                "xhttp", "splithttp" -> bean.type = "xhttp"
                                            }
                                        }

                                        "smux" -> (rawVal as? Map<*, *>)?.also { smux ->
                                            for ((sk, sv) in smux) {
                                                when (sk?.toString()) {
                                                    "enabled" -> bean.enableMux =
                                                        sv?.toString().equals("true", ignoreCase = true)

                                                    "max-streams" -> sv?.toString()?.toIntOrNull()?.let {
                                                        bean.muxConcurrency = it
                                                    }

                                                    "padding" -> bean.muxPadding =
                                                        sv?.toString().equals("true", ignoreCase = true)
                                                }
                                            }
                                        }

                                        "ech-opts" -> (rawVal as? Map<*, *>)?.also { ech ->
                                            for ((ek, ev) in ech) {
                                                when (ek?.toString()) {
                                                    "enable" -> bean.enableECH =
                                                        ev?.toString().equals("true", ignoreCase = true)
                                                }
                                            }
                                        }
                                    }
                                }

                                // Pass 2: parse transport & reality sub-maps after core scalar fields
                                (proxy["reality-opts"] as? Map<*, *>)?.also { reality ->
                                    for ((rk, rv) in reality) {
                                        bean.security = "tls"
                                        when (rk?.toString()) {
                                            "public-key" -> bean.realityPubKey = rv?.toString()
                                            "short-id" -> bean.realityShortId = rv?.toString()
                                        }
                                    }
                                }

                                // Other transport blocks share host/path fields with WebSocket.
                                // An explicit WS network must use only its own options.
                                if (bean.type == "ws") {
                                    importClashWebSocketOptions(bean, proxy)
                                    proxies.add(bean)
                                    return@runCatching
                                }

                                val xhttpOpts = (proxy["xhttp-opts"] ?: proxy["splithttp-opts"]) as? Map<*, *>
                                xhttpOpts?.also { opts ->
                                    bean.type = "xhttp"
                                    for ((xk, xv) in opts) {
                                        when (xk?.toString()?.lowercase()) {
                                            "path" -> bean.path = xv?.toString()
                                            "host" -> bean.host = xv?.toString()
                                            "mode" -> bean.xhttpMode = xv?.toString()
                                            "extra" -> {
                                                bean.xhttpExtra = if (xv is Map<*, *>) moe.matsuri.nb4a.utils.JavaUtil.gson.toJson(xv) else xv?.toString()
                                            }
                                            "headers" -> (xv as? Map<*, *>)?.forEach { (k, v) ->
                                                if (k?.toString().equals("host", ignoreCase = true) && bean.host.isNullOrBlank()) {
                                                    bean.host = v?.toString()
                                                }
                                            }
                                        }
                                    }
                                }

                                if (proxy["ws-opts"] is Map<*, *>) {
                                    importClashWebSocketOptions(bean, proxy)
                                }
                                // Unlike regular sing-box TLS outbounds, this backend uses Mihomo's Base64 format.
                                if (bean.usesVlessXhttpEch()) {
                                    bean.echConfig = (proxy["ech-opts"] as? Map<*, *>)?.get("config")?.toString()
                                }

                                (proxy["h2-opts"] as? Map<*, *>)?.also { h2 ->
                                    for ((hk, hv) in h2) {
                                        when (hk?.toString()) {
                                            "host" -> bean.host = (hv as? List<*>)?.mapNotNull { it?.toString() }?.joinToString("\n")
                                                ?: hv?.toString()

                                            "path" -> bean.path = hv?.toString()
                                        }
                                    }
                                }

                                (proxy["http-opts"] as? Map<*, *>)?.also { http ->
                                    for ((hk, hv) in http) {
                                        when (hk?.toString()) {
                                            "path" -> bean.path = (hv as? List<*>)?.mapNotNull { it?.toString() }?.joinToString("\n")
                                                ?: hv?.toString()

                                            "headers" -> {
                                                (hv as? Map<*, *>)?.forEach { (key, value) ->
                                                    if (key?.toString()?.lowercase() == "host") {
                                                        bean.host = when (value) {
                                                            is List<*> -> value.mapNotNull { it?.toString() }.joinToString("\n")
                                                            else -> value?.toString()
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }

                                (proxy["grpc-opts"] as? Map<*, *>)?.also { grpc ->
                                    for ((gk, gv) in grpc) {
                                        if (gk?.toString() == "grpc-service-name") {
                                            bean.path = gv?.toString()
                                        }
                                    }
                                }

                                proxies.add(bean)
                            }

                            "snell" -> {
                                val bean = moe.matsuri.nb4a.proxy.snell.SnellBean()
                                for ((rawKey, rawVal) in proxy) {
                                    if (rawVal == null) continue
                                    when (rawKey?.toString()?.replace("_", "-")) {
                                        "name" -> bean.name = rawVal.toString()
                                        "server" -> bean.serverAddress = rawVal.toString().trim().removeSurrounding("[", "]")
                                        "port" -> bean.serverPort = rawVal.toString().toIntOrNull() ?: 443
                                        "psk" -> bean.psk = rawVal.toString()
                                        "userkey", "user-key" -> bean.userkey = rawVal.toString()
                                        "version" -> bean.version = rawVal.toString().toIntOrNull() ?: 4
                                        "mode" -> bean.mode = rawVal.toString().trim().lowercase()
                                        "obfs-opts" -> {
                                            (rawVal as? Map<*, *>)?.let { obfs ->
                                                bean.obfsMode = obfs["mode"]?.toString()?.trim()?.lowercase() ?: "none"
                                                bean.obfsHost = obfs["host"]?.toString()?.trim() ?: ""
                                            }
                                        }
                                    }
                                }
                                if (bean.serverAddress.isNullOrBlank()) return@runCatching
                                if (bean.version != null && bean.version !in 4..6) {
                                    // Snell v1-v3 are intentionally unsupported; count as skipped rather than malformed.
                                    skippedKnownUnsupported++
                                    return@runCatching
                                }
                                proxies.add(bean)
                            }

                            "mieru" -> {
                                val bean = io.nekohasekai.sagernet.fmt.mieru.MieruBean()
                                for ((rawKey, rawVal) in proxy) {
                                    if (rawVal == null) continue
                                    when (rawKey?.toString()?.replace("_", "-")) {
                                        "name" -> bean.name = rawVal.toString()
                                        "server" -> bean.serverAddress = rawVal.toString().trim().removeSurrounding("[", "]")
                                        "port" -> bean.serverPort = rawVal.toString().toIntOrNull() ?: 0
                                        "port-range" -> bean.portRange = rawVal.toString().trim().replace(':', '-')
                                        "transport" -> bean.protocol = rawVal.toString().trim().uppercase()
                                        "username" -> bean.username = rawVal.toString()
                                        "password" -> bean.password = rawVal.toString()
                                        "mtu" -> bean.mtu = rawVal.toString().toIntOrNull() ?: 1400
                                        "multiplexing" -> bean.multiplexing = rawVal.toString().trim().uppercase()
                                        "handshake-mode" -> bean.handshakeMode = rawVal.toString().trim().uppercase()
                                    }
                                }
                                if (bean.serverAddress.isNullOrBlank()) return@runCatching
                                if ((bean.serverPort ?: 0) <= 0 && bean.portRange.isNullOrBlank()) return@runCatching
                                proxies.add(bean)
                            }

                            "juicity" -> {
                                val bean = io.nekohasekai.sagernet.fmt.juicity.JuicityBean()
                                for ((rawKey, rawVal) in proxy) {
                                    if (rawVal == null) continue
                                    when (rawKey?.toString()?.replace("_", "-")) {
                                        "name" -> bean.name = rawVal.toString()
                                        "server" -> bean.serverAddress = rawVal.toString().trim().removeSurrounding("[", "]")
                                        "port" -> bean.serverPort = rawVal.toString().toIntOrNull() ?: 443
                                        "uuid" -> bean.uuid = rawVal.toString()
                                        "password" -> bean.password = rawVal.toString()
                                        "sni", "servername" -> bean.sni = rawVal.toString()
                                        "skip-cert-verify" -> bean.allowInsecure = rawVal.toString().equals("true", ignoreCase = true)
                                        "congestion-control", "congestion-controller" -> bean.congestionControl = rawVal.toString()
                                        "pinned-certchain-sha256" -> bean.pinnedCertchainSha256 = rawVal.toString()
                                    }
                                }
                                if (bean.serverAddress.isNullOrBlank()) return@runCatching
                                proxies.add(bean)
                            }

                            "masque" -> {
                                val bean = io.nekohasekai.sagernet.fmt.masque.MASQUEBean()
                                for ((rawKey, rawVal) in proxy) {
                                    if (rawVal == null) continue
                                    when (rawKey?.toString()?.replace("_", "-")) {
                                        "name" -> bean.name = rawVal.toString()
                                        "server" -> bean.serverAddress = rawVal.toString().trim().removeSurrounding("[", "]")
                                        "port" -> bean.serverPort = rawVal.toString().toIntOrNull() ?: 443
                                        "private-key" -> bean.privateKey = rawVal.toString()
                                        "public-key", "endpoint-public-key" -> bean.publicKey = rawVal.toString()
                                        "ip", "local-address" -> bean.localAddress = rawVal.toString()
                                        "ipv6", "local-address-v6" -> bean.localAddressV6 = rawVal.toString()
                                        "uri" -> bean.uri = rawVal.toString()
                                        "sni", "servername" -> bean.sni = rawVal.toString()
                                        "mtu" -> bean.mtu = rawVal.toString().toIntOrNull() ?: 1280
                                        "udp" -> bean.udp = rawVal.toString().equals("true", ignoreCase = true)
                                        "network" -> bean.network = rawVal.toString()
                                        "congestion-controller", "congestion-control" -> bean.congestionController = rawVal.toString()
                                        "skip-cert-verify" -> bean.allowInsecure = rawVal.toString().equals("true", ignoreCase = true)
                                        "remote-dns-resolve" -> bean.remoteDnsResolve = rawVal.toString().equals("true", ignoreCase = true)
                                    }
                                }
                                if (bean.serverAddress.isNullOrBlank()) return@runCatching
                                proxies.add(bean)
                            }

                            "anytls" -> {
                                val bean = AnyTLSBean()
                                val verifyFlags = mutableListOf<Boolean>()
                                for ((rawKey, rawVal) in proxy) {
                                    if (rawVal == null) continue
                                    when (rawKey?.toString()?.replace("_", "-")) {
                                        "name" -> bean.name = rawVal.toString()
                                        "server" -> bean.serverAddress = rawVal.toString()
                                        "port" -> bean.serverPort = rawVal.toString().toIntOrNull() ?: return@runCatching
                                        "password" -> bean.password = rawVal.toString()
                                        "client-fingerprint" -> bean.utlsFingerprint = rawVal.toString()
                                        "fingerprint" -> bean.certificateSha256 =
                                            moe.matsuri.nb4a.proxy.anytls.parseAnyTLSClashCertificatePin(rawVal)

                                        "certificate" -> bean.certificates = rawVal.toString()
                                        "reality-opts" -> bean.readClashRealityOptions(rawVal)
                                        "idle-session-check-interval" -> bean.idleSessionCheckInterval =
                                            moe.matsuri.nb4a.proxy.anytls.anyTLSClashSessionDuration(rawVal)
                                        "idle-session-timeout" -> bean.idleSessionTimeout =
                                            moe.matsuri.nb4a.proxy.anytls.anyTLSClashSessionDuration(rawVal)
                                        "min-idle-session" -> bean.minIdleSession = requireNotNull(
                                            rawVal.toString().toIntOrNull()?.takeIf { it >= 0 }
                                        ) { "AnyTLS min-idle-session must be a non-negative integer" }
                                        "client-metadata" -> bean.clientMetadata = rawVal.toString()
                                        "sni", "server-name" -> bean.sni = rawVal.toString()
                                        "skip-cert-verify", "insecure", "allow-insecure" -> verifyFlags.add(
                                            rawVal.toString().equals("true", ignoreCase = true) || rawVal.toString() == "1"
                                        )

                                        "alpn" -> {
                                            val alpn = when (rawVal) {
                                                is List<*> -> rawVal.mapNotNull { it?.toString() }
                                                is String -> listOf(rawVal)
                                                else -> null
                                            }
                                            bean.alpn = alpn?.joinToString("\n")
                                        }
                                    }
                                }
                                if (bean.serverAddress.isNullOrBlank()) return@runCatching
                                // If aliases disagree, keep certificate verification enabled.
                                bean.allowInsecure = verifyFlags.isNotEmpty() && verifyFlags.all { it }
                                if (bean.utlsFingerprint.isNullOrBlank() && globalClientFingerprint.isNotBlank()) {
                                    bean.utlsFingerprint = globalClientFingerprint
                                }
                                bean.validateTlsSettings()
                                proxies.add(bean)
                            }

                            "hysteria" -> {
                                val bean = HysteriaBean()
                                bean.protocolVersion = 1
                                var hopPorts = ""
                                for ((rawKey, rawVal) in proxy) {
                                    if (rawVal == null) continue
                                    when (rawKey?.toString()?.replace("_", "-")) {
                                        "name" -> bean.name = rawVal.toString()
                                        "server" -> bean.serverAddress = rawVal.toString()
                                        "port" -> bean.serverPorts = rawVal.toString()
                                        "ports" -> hopPorts = rawVal.toString()

                                        "obfs" -> bean.obfuscation = rawVal.toString()

                                        "auth-str" -> {
                                            bean.authPayloadType = HysteriaBean.TYPE_STRING
                                            bean.authPayload = rawVal.toString()
                                        }

                                        "sni" -> bean.sni = rawVal.toString()

                                        "skip-cert-verify" -> bean.allowInsecure =
                                            rawVal.toString().equals("true", ignoreCase = true)

                                        "up" -> bean.uploadMbps =
                                            rawVal.toString().substringBefore(" ").toIntOrNull()
                                                ?: 100

                                        "down" -> bean.downloadMbps =
                                            rawVal.toString().substringBefore(" ").toIntOrNull()
                                                ?: 100

                                        "recv-window-conn" -> bean.streamReceiveWindow =
                                            rawVal.toString().toIntOrNull() ?: 0

                                        "recv-window" -> bean.connectionReceiveWindow =
                                            rawVal.toString().toIntOrNull() ?: 0

                                        "disable-mtu-discovery" -> bean.disableMtuDiscovery =
                                            rawVal.toString().equals("true", ignoreCase = true) || rawVal.toString() == "1"

                                        "alpn" -> {
                                            val alpn = when (rawVal) {
                                                is List<*> -> rawVal.mapNotNull { it?.toString() }
                                                is String -> listOf(rawVal)
                                                else -> null
                                            }
                                            bean.alpn = alpn?.joinToString("\n") ?: "h3"
                                        }
                                    }
                                }
                                if (bean.serverAddress.isNullOrBlank()) return@runCatching
                                if (hopPorts.isNotBlank()) {
                                    bean.serverPorts = hopPorts
                                }
                                proxies.add(bean)
                            }

                            "hysteria2" -> {
                                val bean = HysteriaBean()
                                bean.protocolVersion = 2
                                var hopPorts = ""
                                for ((rawKey, rawVal) in proxy) {
                                    if (rawVal == null) continue
                                    when (rawKey?.toString()?.replace("_", "-")) {
                                        "name" -> bean.name = rawVal.toString()
                                        "server" -> bean.serverAddress = rawVal.toString()
                                        "port" -> bean.serverPorts = rawVal.toString()
                                        "ports" -> hopPorts = rawVal.toString()

                                        "obfs-password" -> bean.obfuscation = rawVal.toString()

                                        "password" -> bean.authPayload = rawVal.toString()

                                        "sni" -> bean.sni = rawVal.toString()

                                        "skip-cert-verify" -> bean.allowInsecure =
                                            rawVal.toString().equals("true", ignoreCase = true)

                                        "up" -> bean.uploadMbps =
                                            rawVal.toString().substringBefore(" ").toIntOrNull() ?: 0

                                        "down" -> bean.downloadMbps =
                                            rawVal.toString().substringBefore(" ").toIntOrNull() ?: 0
                                    }
                                }
                                if (bean.serverAddress.isNullOrBlank()) return@runCatching
                                if (hopPorts.isNotBlank()) {
                                    bean.serverPorts = hopPorts
                                }
                                proxies.add(bean)
                            }

                            "tuic" -> {
                                val bean = TuicBean()
                                var ip = ""
                                for ((rawKey, rawVal) in proxy) {
                                    if (rawVal == null) continue
                                    when (rawKey?.toString()?.replace("_", "-")) {
                                        "name" -> bean.name = rawVal.toString()
                                        "server" -> bean.serverAddress = rawVal.toString()
                                        "ip" -> ip = rawVal.toString()
                                        "port" -> bean.serverPort = rawVal.toString().toIntOrNull() ?: return@runCatching

                                        "token" -> {
                                            bean.protocolVersion = 4
                                            bean.token = rawVal.toString()
                                        }

                                        "uuid" -> bean.uuid = rawVal.toString()

                                        "password" -> bean.token = rawVal.toString()

                                        "skip-cert-verify" -> bean.allowInsecure =
                                            rawVal.toString().equals("true", ignoreCase = true)

                                        "disable-sni" -> bean.disableSNI =
                                            rawVal.toString().equals("true", ignoreCase = true)

                                        "reduce-rtt" -> bean.reduceRTT =
                                            rawVal.toString().equals("true", ignoreCase = true)

                                        "sni" -> bean.sni = rawVal.toString()

                                        "alpn" -> {
                                            val alpn = when (rawVal) {
                                                is List<*> -> rawVal.mapNotNull { it?.toString() }
                                                is String -> listOf(rawVal)
                                                else -> null
                                            }
                                            bean.alpn = alpn?.joinToString("\n")
                                        }

                                        "congestion-controller" -> bean.congestionController =
                                            rawVal.toString()

                                        "udp-relay-mode" -> bean.udpRelayMode = rawVal.toString()
                                    }
                                }
                                if (ip.isNotBlank()) {
                                    if (bean.sni.isNullOrBlank() && !bean.serverAddress.isNullOrBlank() && !bean.serverAddress!!.isIpAddress()) {
                                        bean.sni = bean.serverAddress
                                    }
                                    bean.serverAddress = ip
                                }
                                if (bean.serverAddress.isNullOrBlank()) return@runCatching
                                proxies.add(bean)
                            }

                            "wireguard" -> {
                                val server = proxy.optStr("server")?.trim()?.removeSurrounding("[", "]")
                                    ?.takeIf { it.isNotEmpty() } ?: return@runCatching
                                val port = proxy.optInt("port")?.takeIf { it in 1..65535 } ?: return@runCatching
                                val privateKey = proxy.optStr("private-key")?.trim()
                                    ?.takeIf { it.isNotEmpty() } ?: return@runCatching
                                val publicKey = proxy.optStr("public-key")?.trim()
                                    ?.takeIf { it.isNotEmpty() } ?: return@runCatching
                                val addresses = buildList {
                                    proxy.optStr("ip")?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
                                    proxy.optStr("ipv6")?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
                                }
                                if (addresses.isEmpty()) return@runCatching
                                val reservedStr = when (val rawReserved = proxy["reserved"]) {
                                    is List<*> -> rawReserved.mapNotNull { it?.toString()?.trim()?.toIntOrNull() }
                                        .takeIf { it.size == 3 }?.joinToString(",")
                                    is String -> rawReserved.trim().takeIf { it.isNotEmpty() }
                                    else -> null
                                }
                                val allowedIpsStr = when (val rawAllowed = proxy["allowed-ips"]) {
                                    is List<*> -> rawAllowed.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }
                                        .joinToString(",")
                                    is String -> rawAllowed.trim()
                                    else -> ""
                                }
                                proxies.add(WireGuardBean().apply {
                                    name = proxy.optStr("name")
                                    serverAddress = server
                                    serverPort = port
                                    this.privateKey = privateKey
                                    peerPublicKey = publicKey
                                    peerPreSharedKey = proxy.optStr("pre-shared-key")
                                        ?: proxy.optStr("preshared-key")
                                    localAddress = addresses.joinToString("\n")
                                    if (!reservedStr.isNullOrBlank()) reserved = reservedStr
                                    if (allowedIpsStr.isNotBlank()) allowedIps = allowedIpsStr
                                    proxy.optInt("mtu")?.takeIf { it in 576..65535 }?.let { mtu = it }
                                    proxy.optInt("persistent-keepalive")?.takeIf { it in 1..65535 }?.let {
                                        persistentKeepalive = it
                                    }
                                })
                            }

                            else -> {
                                if (proxyType != null && proxyType in KNOWN_UNSUPPORTED_CLASH_TYPES) {
                                    skippedKnownUnsupported++
                                }
                            }
                        }
                    }.onFailure { err ->
                        if (err is CancellationException || forSubscription) throw err
                        Logs.w("Skip malformed proxy entry in YAML: ${err.readableMessage}")
                    }
                }

                if (forConfigEditor && skippedKnownUnsupported > 0 &&
                    proxies.size + skippedKnownUnsupported == rawProxies.size
                ) {
                    throw SubscriptionEditorFormat.UnsupportedConversion(skippedKnownUnsupported)
                }
                if (forSubscription && (proxies.size + skippedKnownUnsupported != rawProxies.size ||
                        (rawProxies.isNotEmpty() && proxies.isEmpty()))
                ) {
                    error("Incomplete Clash subscription: parsed ${proxies.size} (skipped $skippedKnownUnsupported unsupported) of ${rawProxies.size} entries")
                }

                // Fix ent
                proxies.forEach {
                    checkpoint()
                    if (it in localEnvelopes) return@forEach // Already normalized by the strict link parser.
                    it.initializeDefaultValues()
                    if (it is StandardV2RayBean) {
                        // 1. SNI
                        if (it.isTLS() && it.sni.isNullOrBlank() && !it.host.isNullOrBlank() && !it.host!!.isIpAddress()) {
                            it.sni = it.host
                        }
                        // 2. globalClientFingerprint
                        if (!it.realityPubKey.isNullOrBlank() && it.utlsFingerprint.isNullOrBlank()) {
                            it.utlsFingerprint = globalClientFingerprint
                            if (it.utlsFingerprint.isNullOrBlank()) it.utlsFingerprint = "chrome"
                        }
                    }
                }
                onClashDocument?.invoke(yaml)
                return proxies
            } catch (e: YAMLException) {
                checkpoint()
                if (forSubscription) error("Malformed Clash subscription YAML")
                Logs.w(e)
            }
        } else if (text.contains("[Interface]")) {
            // wireguard
            try {
                proxies.addAll(parseWireGuard(text, checkpoint).map {
                    if (fileName.isNotBlank()) it.name = fileName.removeSuffix(".conf")
                    it
                })
                return proxies
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.w(e)
            }
        }

        checkpoint()
        val trimmed = text.trim()
        if (forSubscription && isLikelyHtmlDocument(trimmed)) {
            error("HTML response cannot be imported as a subscription")
        }
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            try {
                if (forConfigEditor) {
                    JsonReader(checkingReader(trimmed, checkpoint)).use { reader ->
                        reader.strictness = Strictness.STRICT
                        JsonParser.parseReader(reader)
                        check(reader.peek() == JsonToken.END_DOCUMENT)
                    }
                }
                if (preserveJsonGraph) {
                    // Validate each declared outbound before the manual import parser preserves the graph.
                    moe.matsuri.nb4a.proxy.config.RawOutboundJson.parse(trimmed, forSubscription = true, checkpoint = checkpoint)
                }
                moe.matsuri.nb4a.proxy.config.RawOutboundJson.parse(trimmed, forSubscription && !preserveJsonGraph, checkpoint)
                    ?.let { return it }
                val json = JSONTokener(trimmed).nextValue()
                return parseJSON(json, forSubscription = forSubscription, checkpoint = checkpoint)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (forSubscription) {
                    if (forConfigEditor) error("Malformed JSON configuration")
                    throw IllegalStateException("Malformed JSON subscription: ${e.message}", e)
                }
            }
        }
        if (forConfigEditor) {
            val decoded = if (trimmed.contains("://")) text else text.decodeBase64UrlSafe()
            return parseConfigNodeLinks(decoded)
        }
        val trimmedLower = trimmed.lowercase()
        val isExplicitPlainText = trimmedLower.startsWith("snell://") ||
                trimmedLower.startsWith("xhttp://") ||
                trimmedLower.startsWith("heysocks://") ||
                trimmedLower.startsWith("oppa://") ||
                trimmedLower.startsWith("mieru://") ||
                trimmedLower.startsWith("vmess://") ||
                trimmedLower.startsWith("x365://") ||
                trimmedLower.startsWith("fastup://") ||
                trimmedLower.startsWith("vless://") ||
                trimmedLower.startsWith("ss://") ||
                trimmedLower.startsWith("ssr://") ||
                trimmedLower.startsWith("trojan://") ||
                trimmedLower.startsWith("trojan-go://") ||
                trimmedLower.startsWith("hysteria://") ||
                trimmedLower.startsWith("hysteria2://") ||
                trimmedLower.startsWith("hy2://") ||
                trimmedLower.startsWith("tuic://") ||
                trimmedLower.startsWith("juicity://") ||
                trimmedLower.startsWith("masque://") ||
                trimmedLower.startsWith("anytls://") ||
                trimmedLower.startsWith("socks://") ||
                trimmedLower.startsWith("socks5://") ||
                trimmedLower.startsWith("http://") ||
                trimmedLower.startsWith("https://") ||
                trimmedLower.startsWith("sn://")

        if (isExplicitPlainText) {
            try {
                return parseProxies(text, forSubscription = forSubscription)
                    .takeIf { it.isNotEmpty() } ?: error("Not found")
            } catch (e: CancellationException) {
                throw e
            } catch (e: SubscriptionFoundException) {
                throw e
            } catch (ignored: Exception) {
            }
        }

        try {
            val decoded = text.decodeBase64UrlSafe()
            if (forSubscription && isLikelyHtmlDocument(decoded)) {
                error("HTML response cannot be imported as a subscription")
            }
            return parseProxies(decoded, forSubscription = forSubscription)
                .takeIf { it.isNotEmpty() }
                ?: error("Not found")
        } catch (e: CancellationException) {
            throw e
        } catch (e: SubscriptionFoundException) {
            throw e
        } catch (e: Exception) {
            if (!forSubscription) Logs.d(e.message ?: "Base64 decode fallback")
        }

        try {
            return parseProxies(text, forSubscription = forSubscription)
                .takeIf { it.isNotEmpty() } ?: error("Not found")
        } catch (e: CancellationException) {
            throw e
        } catch (e: SubscriptionFoundException) {
            throw e
        } catch (ignored: Exception) {
        }

        return null
    }

    fun clashCipher(cipher: String): String {
        return when (cipher) {
            "dummy" -> "none"
            else -> cipher
        }
    }

    fun parseWireGuard(conf: String): List<WireGuardBean> = parseWireGuard(conf) {}

    private fun parseWireGuard(conf: String, checkpoint: () -> Unit): List<WireGuardBean> {
        val ini = Ini(checkingReader(conf, checkpoint))
        val iface = ini["Interface"] ?: error("Missing 'Interface' selection")
        val bean = WireGuardBean().applyDefaultValues()
        val localAddresses = iface.getAll("Address")
        if (localAddresses.isNullOrEmpty()) error("Empty address in 'Interface' selection")
        bean.localAddress = localAddresses.flatMap { it.split(",") }.joinToString("\n")
        bean.privateKey = iface["PrivateKey"]
        iface["MTU"]?.toIntOrNull()?.let { bean.mtu = it }
        val peers = ini.getAll("Peer")
        if (peers.isNullOrEmpty()) error("Missing 'Peer' selections")
        val beans = mutableListOf<WireGuardBean>()
        for (peer in peers) {
            checkpoint()
            val endpoint = peer["Endpoint"]
            if (endpoint.isNullOrBlank() || !endpoint.contains(":")) {
                continue
            }

            val peerBean = bean.clone()
            peerBean.serverAddress = endpoint.substringBeforeLast(":").trim().removeSurrounding("[", "]")
            peerBean.serverPort = endpoint.substringAfterLast(":").trim().toIntOrNull() ?: continue
            peerBean.peerPublicKey = peer["PublicKey"] ?: continue
            peerBean.peerPreSharedKey = peer["PresharedKey"]
            // Collect all AllowedIPs entries across repeated INI lines (matches Address handling).
            val allowedIpsEntries = peer.getAll("AllowedIPs")
                ?.flatMap { it.split(",") }
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()
            if (allowedIpsEntries.isNotEmpty()) {
                peerBean.allowedIps = allowedIpsEntries.joinToString(",")
            }
            peer["PersistentKeepalive"]?.trim()?.toIntOrNull()?.takeIf { it in 1..65535 }?.let {
                peerBean.persistentKeepalive = it
            }
            beans.add(peerBean.applyDefaultValues())
        }
        if (beans.isEmpty()) error("Empty available peer list")
        return beans
    }

    fun parseJSON(json: Any): List<AbstractBean> = parseJSON(json, forSubscription = false)

    internal fun parseJSON(
        json: Any, forSubscription: Boolean, checkpoint: () -> Unit = {},
    ): List<AbstractBean> {
        checkpoint()
        if (json is JSONObject || json is JSONArray) {
            moe.matsuri.nb4a.proxy.config.RawOutboundJson.parse(json.toString(), forSubscription, checkpoint)?.let { return it }
        }
        val proxies = ArrayList<AbstractBean>()

        if (json is JSONObject) {
            when {
                json.has("servers") && json.optJSONArray("servers") != null -> {
                    // SIP008 Shadowsocks subscription format
                    val servers = json.getJSONArray("servers")
                    for (i in 0 until servers.length()) {
                        checkpoint()
                        val item = servers.optJSONObject(i)
                        if (item == null) {
                            if (forSubscription) error("Malformed SIP008 server entry at index $i")
                            continue
                        }
                        runCatching {
                            if (item.has("method") && item.has("server")) {
                                proxies.add(item.parseShadowsocks())
                            } else if (forSubscription) {
                                error("Incomplete SIP008 server entry at index $i")
                            }
                        }.onFailure {
                            if (forSubscription) throw it
                            Logs.w(it)
                        }
                    }
                    if (forSubscription && proxies.size != servers.length()) {
                        error("Incomplete SIP008 subscription: parsed ${proxies.size} of ${servers.length()} entries")
                    }
                    proxies.forEach { it.initializeDefaultValues() }
                    return proxies
                }

                json.has("server") && (json.has("up") || json.has("up_mbps")) -> {
                    return listOf(json.parseHysteria1Json())
                }

                // Explicit outbound type wins over heuristic `method` detection (Ninja/SS).
                json.has("type") && json.has("server") && json.has("server_port") -> {
                    return listOf(ConfigBean().apply {
                        type = 1
                        config = json.toStringPretty()
                        name = json.getStr("tag")
                        initializeDefaultValues()
                    })
                }

                json.has("method") -> {
                    return listOf(json.parseShadowsocks())
                }

                json.has("remote_addr") -> {
                    return listOf(json.parseTrojanGo())
                }

                json.has("outbounds") -> {
                    return json.getJSONArray("outbounds")
                        .filterIsInstance<JSONObject>()
                        .mapNotNull {
                            val ty = it.getStr("type")
                            if (ty == null || ty == "" ||
                                ty == "dns" || ty == "block" || ty == "direct" || ty == "selector" || ty == "urltest"
                            ) {
                                null
                            } else {
                                it
                            }
                        }.map {
                            ConfigBean().apply {
                                type = 1
                                config = it.toStringPretty()
                                name = it.getStr("tag")
                                initializeDefaultValues()
                            }
                        }
                }

                json.has("server") && json.has("server_port") -> {
                    return listOf(ConfigBean().apply {
                        type = 1
                        config = json.toStringPretty()
                        name = json.getStr("tag")
                        initializeDefaultValues()
                    })
                }
            }
        } else if (json is JSONArray) {
            for (index in 0 until json.length()) {
                checkpoint()
                val item = json.opt(index)
                if (item != null && isJsonObjectValid(item)) {
                    proxies.addAll(parseJSON(item, forSubscription = forSubscription, checkpoint = checkpoint))
                } else if (forSubscription) {
                    error("Malformed JSON array subscription entry at index $index")
                }
            }
        } else if (forSubscription) {
            error("Unsupported JSON subscription root type")
        }

        if (forSubscription && json is JSONObject) {
            error("Unsupported JSON subscription entry")
        }
        proxies.forEach { it.initializeDefaultValues() }
        return proxies
    }

}
