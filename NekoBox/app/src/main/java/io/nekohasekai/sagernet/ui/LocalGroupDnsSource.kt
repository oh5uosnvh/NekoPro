package io.nekohasekai.sagernet.ui

import com.google.gson.JsonParser
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import io.nekohasekai.sagernet.group.ClashDnsCandidates
import io.nekohasekai.sagernet.group.GroupDnsPolicy
import io.nekohasekai.sagernet.group.GroupHosts
import io.nekohasekai.sagernet.group.GroupYamlDocument
import io.nekohasekai.sagernet.group.GroupYamlSidebands
import io.nekohasekai.sagernet.group.SubscriptionConfigFileStore
import io.nekohasekai.sagernet.group.StoredSubscriptionConfig
import java.io.StringReader
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.representer.Representer

/** DNS candidates come only from the active local YAML view, never from a union of sources. */
internal fun GroupDnsPolicy.localDnsCandidates(): ClashDnsCandidates.Profile? {
    if (rules.isEmpty()) return null
    val rows = rules.flatMap { (pattern, chain) ->
        chain.map { endpoint -> ClashDnsCandidates.Row(ClashDnsCandidates.Category.POLICY, pattern, endpoint,
            ClashDnsCandidates.status(endpoint)) }
    }
    val selectableRules = rules.mapValues { (_, chain) -> chain.filter {
        ClashDnsCandidates.status(it) == ClashDnsCandidates.Status.SELECTABLE
    } }.filterValues { it.isNotEmpty() }
    return ClashDnsCandidates.Profile(rows, emptyList(), hasDns = true, truncated = false,
        smart = rows.mapNotNull { it.selectable }.distinct(), privatePolicy = GroupDnsPolicy(rules = selectableRules))
}

/** Local Clash/Mihomo document. JSON, URI lists, Surge and DNS/Hosts-only fragments are excluded. */
internal class LocalGroupDnsSource private constructor(val text: String, val inlineNodes: List<String>,
                                                       private val dns: Map<*, *>?, private val sidebands: GroupYamlSidebands) {
    fun matchingHosts(nodeAddresses: () -> Collection<String>): Boolean {
        val mappings = sidebands.hostsProjection(forRuntime = true)
        return mappings.isNotEmpty() && GroupHosts.nodeRelevantHosts(mappings, nodeAddresses()).isNotEmpty()
    }
    fun dnsCandidates(nodeAddresses: Collection<String> = inlineNodes): ClashDnsCandidates.Profile? = dns?.let {
        ClashDnsCandidates.inspectLocalDns(it, nodeAddresses).takeIf { profile -> profile.rows.isNotEmpty() }
    }

    fun matchingDnsPolicy(nodeAddresses: () -> Collection<String>): ClashDnsCandidates.Profile? {
        val policies = dns?.get(ClashDnsCandidates.Category.POLICY.key) as? Map<*, *> ?: return null
        if (policies.isEmpty() || dns["enable"] == false) return null
        return dnsCandidates(nodeAddresses())
    }

    fun managerDnsCandidates(nodeAddresses: Collection<String>): ClashDnsCandidates.Profile? =
        dnsCandidates(nodeAddresses)?.let(::managerDnsProfile)

    companion object {
        /** Prefer the real retained YAML view, not a DNS/Hosts sideband extracted from it. */
        fun fromSnapshot(snapshot: StoredSubscriptionConfig?): LocalGroupDnsSource? =
            snapshot?.let { parse(it.editorYaml) ?: parse(it.content) }

        fun parse(source: String?): LocalGroupDnsSource? {
            val text = source?.removePrefix("\uFEFF") ?: return null
            if (text.length > SubscriptionConfigFileStore.MAX_CONFIG_BYTES ||
                !("proxies" in text || "proxy-providers" in text)) return null
            if (text.firstOrNull { !it.isWhitespace() } == '{' && isJsonObject(text)) return null
            val options = LoaderOptions().apply {
                isAllowDuplicateKeys = false
                setAllowRecursiveKeys(false)
                maxAliasesForCollections = 8
                nestingDepthLimit = 20
                codePointLimit = SubscriptionConfigFileStore.MAX_CONFIG_BYTES
            }
            val root = try {
                val dumper = DumperOptions()
                Yaml(SafeConstructor(options), Representer(dumper), dumper, options).load<Any?>(text) as? Map<*, *>
            } catch (_: RuntimeException) {
                null
            } catch (_: StackOverflowError) {
                null
            } ?: return null
            val proxies = root["proxies"] as? List<*>
            val rows = proxies.orEmpty().filterIsInstance<Map<*, *>>()
            val providers = root["proxy-providers"] as? Map<*, *>
            val hasProxy = rows.any { row -> (row["type"] as? String)?.isNotBlank() == true ||
                (row["server"] as? String)?.isNotBlank() == true }
            val hasProvider = providers?.values?.any { it is Map<*, *> && it.isNotEmpty() } == true
            if (!hasProxy && !hasProvider) return null
            val addresses = rows.mapNotNull { (it["server"] as? String)?.takeIf(String::isNotBlank) }
            val dns = (root["dns"] as? Map<*, *>)?.takeUnless { GroupYamlDocument.hasTemplateDns(text, it) }
            return LocalGroupDnsSource(source, addresses, dns, GroupYamlSidebands.fromDocument(text, root))
        }

        private fun isJsonObject(text: String): Boolean = try {
            JsonReader(StringReader(text)).use { reader ->
                reader.strictness = Strictness.STRICT
                JsonParser.parseReader(reader).isJsonObject && reader.peek() == JsonToken.END_DOCUMENT
            }
        } catch (_: Exception) {
            false
        } catch (_: StackOverflowError) {
            false
        }
    }
}

/** The private DNS manager shows general resolvers for context, never as import choices. */
internal fun managerDnsProfile(profile: ClashDnsCandidates.Profile): ClashDnsCandidates.Profile {
    val rows = profile.rows.map { row ->
        if (row.category != ClashDnsCandidates.Category.POLICY && row.selectable != null) {
            ClashDnsCandidates.Row(row.category, row.policy, row.label, ClashDnsCandidates.Status.DISPLAY_ONLY,
                row.patterns, row.matchesNode)
        } else row
    }
    return ClashDnsCandidates.Profile(rows, emptyList(), profile.hasDns, profile.truncated,
        smart = rows.mapNotNull { it.selectable }.distinct(), matchesPrivateNode = profile.matchesPrivateNode)
}
