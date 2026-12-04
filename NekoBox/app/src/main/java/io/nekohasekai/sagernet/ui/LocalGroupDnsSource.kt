package io.nekohasekai.sagernet.ui

import com.google.gson.JsonParser
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import io.nekohasekai.sagernet.group.ClashDnsCandidates
import io.nekohasekai.sagernet.group.GroupHosts
import io.nekohasekai.sagernet.group.SubscriptionConfigFileStore
import java.io.StringReader
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.representer.Representer

/** Local Clash/Mihomo document. JSON, URI lists, Surge and DNS/Hosts-only fragments are excluded. */
internal class LocalGroupDnsSource private constructor(private val text: String, val inlineNodes: List<String>) {
    fun doh(nodeAddresses: Collection<String>): ClashDnsCandidates.Profile = ClashDnsCandidates.parse(text, nodeAddresses)

    fun hosts(nodeAddresses: Collection<String>): Map<String, List<String>> =
        GroupHosts.fromImportedFile(text, nodeAddresses)

    fun hasMatchingSettings(dnsNodes: Collection<String>, hostsNodes: Collection<String>): Boolean =
        doh(dnsNodes).let { profile ->
            // Discovery must include the same reviewable policy the picker preselects.
            // It is not proof of automatic adoption. Do not match a stale unrelated cache.
            profile.auto.isNotEmpty() || (profile.recommended.isNotEmpty() && dnsNodes.isNotEmpty() &&
                (inlineNodes.isEmpty() || dnsNodes.any { canonical(it) in inlineKeys }))
        } || hosts(hostsNodes).isNotEmpty()

    private fun canonical(host: String) = host.trim().trimEnd('.').lowercase()
    private val inlineKeys by lazy { inlineNodes.mapTo(hashSetOf(), ::canonical) }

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
            return LocalGroupDnsSource(text, addresses)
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
