package io.nekohasekai.sagernet.ui

import com.google.gson.JsonParser
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import io.nekohasekai.sagernet.group.ClashDnsCandidates
import io.nekohasekai.sagernet.group.GroupDnsPolicy
import io.nekohasekai.sagernet.group.SubscriptionConfigFileStore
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
internal class LocalGroupDnsSource private constructor(val inlineNodes: List<String>) {
    companion object {
        fun parse(source: String?): LocalGroupDnsSource? {
            val text = source?.removePrefix("\uFEFF") ?: return null
            if (text.isBlank() || text.length > SubscriptionConfigFileStore.MAX_CONFIG_BYTES) return null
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
            val addresses = proxies.orEmpty().mapNotNull {
                ((it as? Map<*, *>)?.get("server") as? String)?.takeIf(String::isNotBlank)
            }
            if (addresses.isEmpty() && (root["proxy-providers"] as? Map<*, *>).isNullOrEmpty()) return null
            return LocalGroupDnsSource(addresses)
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
