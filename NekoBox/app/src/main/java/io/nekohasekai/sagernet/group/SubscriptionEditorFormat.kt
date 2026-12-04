package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.toUniversalLink
import io.nekohasekai.sagernet.ktx.parseConfigNodeLinks
import java.io.StringReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.ByteString.Companion.decodeBase64
import okio.utf8Size
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.error.YAMLException
import org.yaml.snakeyaml.nodes.MappingNode
import org.yaml.snakeyaml.nodes.ScalarNode
import org.yaml.snakeyaml.representer.Representer

/** Local-only editing. Node lists never contain YAML, even when a retained YAML view exists. */
internal object SubscriptionEditorFormat {
    enum class Format { LINKS, YAML }
    data class Draft(val text: String, val format: Format, val yamlContext: String? = null)

    private val mappingKey = Regex("^(?:[^\\s\\[\\]{}:]+|\"[^\"]*\"|'[^']*')\\s*:(?!//)")
    private val limit = SubscriptionConfigFileStore.MAX_CONFIG_BYTES

    /** Cheap toolbar hint while the user is typing; actual conversion always probes the full draft. */
    fun lineFormat(line: String): Format? {
        val start = line.trimStart().removePrefix("\uFEFF").trimStart()
        return when {
            start.isBlank() || start.startsWith('#') || start.startsWith('%') ||
                start == "---" || start.startsWith("--- #") -> null
            startsWithLink(start, 0, start.length) -> Format.LINKS
            start.startsWith('{') || mappingKey.containsMatchIn(start) -> Format.YAML
            else -> null
        }
    }

    fun bounded(text: String): String {
        require(text.length <= limit && (text.length <= limit / 3 || text.utf8Size() <= limit)) {
            "Configuration exceeds 8 MiB"
        }
        return text
    }

    internal fun yamlLoader() = LoaderOptions().apply {
        codePointLimit = 8 * 1024 * 1024
        maxAliasesForCollections = 8
        nestingDepthLimit = 20
        setAllowRecursiveKeys(false)
        isAllowDuplicateKeys = false
    }

    private fun yaml(loader: LoaderOptions = yamlLoader()): Yaml {
        val dumper = DumperOptions().apply { defaultFlowStyle = DumperOptions.FlowStyle.BLOCK }
        return Yaml(SafeConstructor(loader), Representer(dumper), dumper, loader)
    }

    private fun significant(text: String) = text.removePrefix("\uFEFF").lineSequence().map(String::trim)
        .filter { it.isNotEmpty() && !it.startsWith('#') }

    private fun Char.asciiLetter() = this in 'a'..'z' || this in 'A'..'Z'

    private fun startsWithLink(text: String, start: Int, end: Int): Boolean {
        if (start >= end || !text[start].asciiLetter()) return false
        var i = start + 1
        while (i < end) {
            val c = text[i]
            if (c == ':') return i + 2 < end && text[i + 1] == '/' && text[i + 2] == '/'
            if (!c.asciiLetter() && c !in '0'..'9' && c != '+' && c != '.' && c != '-') return false
            i++
        }
        return false
    }

    // Validate the entire decoded shape without creating a Regex matcher and a String per row.
    private fun isLinkDocument(text: String): Boolean {
        var found = false
        var start = 0
        while (start < text.length) {
            var end = start
            while (end < text.length && text[end] != '\r' && text[end] != '\n') end++
            while (start < end && text[start].isWhitespace()) start++
            if (start < end && text[start] != '#') {
                if (!startsWithLink(text, start, end)) return false
                found = true
            }
            start = end + 1
        }
        return found
    }

    private fun unwrap(text: String): String? {
        val decoded = text.removePrefix("\uFEFF").decodeBase64()?.toByteArray() ?: return null
        require(decoded.size <= limit)
        val plain = try {
            decoded.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
        } catch (_: java.nio.charset.CharacterCodingException) {
            return null
        }
        return plain.takeIf(::isLinkDocument)
    }

    /** Classify the current buffer rather than assuming its original format after a paste/edit. */
    fun edited(text: String, originalFormat: Format, yamlContext: String?): Draft {
        bounded(text)
        val hint = significant(text).firstNotNullOfOrNull(::lineFormat)
        if (hint == null) unwrap(text)?.let { return Draft(it, Format.LINKS, yamlContext) }
        return Draft(text, hint ?: originalFormat, yamlContext)
    }

    private fun MappingNode.hasProxyKey() = value.any { (it.keyNode as? ScalarNode)?.value == "proxies" }

    /** Detect a root `proxies` key even if a flow mapping starts with another field. */
    internal fun hasFlowProxies(text: String): Boolean {
        if (!text.contains("proxies")) return false
        return try {
            (yaml().compose(StringReader(text)) as? MappingNode)?.hasProxyKey() == true
        } catch (_: YAMLException) {
            false
        }
    }

    /** Do not rewrite ordinary YAML/URI documents on load. Never expose an opaque legacy body. */
    suspend fun open(text: String, yamlContext: String? = null, preserveJsonGraph: Boolean = false): Draft {
        bounded(text)
        val first = significant(text).firstOrNull() ?: return Draft(text, Format.LINKS, yamlContext)
        if (startsWithLink(first, 0, first.length)) return Draft(text, Format.LINKS, yamlContext)
        unwrap(text)?.let { return Draft(it, Format.LINKS, yamlContext) }
        // Preserve original YAML, including flow mappings, directives, and leading comments.
        // JSON outbounds and former Basic raw-config imports instead migrate to node links.
        if ((!first.startsWith('{') && lineFormat(first) == Format.YAML) ||
            hasFlowProxies(text.removePrefix("\uFEFF"))
        ) return Draft(text, Format.YAML)
        val nodes = RawUpdater.validateEditableConfig(text, preserveJsonGraph = preserveJsonGraph)
        return Draft(writeLinks(nodes), Format.LINKS)
    }

    suspend fun convert(draft: Draft): Draft = when (draft.format) {
        Format.YAML -> {
            val source = readYaml(draft.text)
            Draft(writeLinks(source.nodes), Format.LINKS, draft.text)
        }
        Format.LINKS -> {
            val nodes = readLinks(draft.text)
            Draft(writeYaml(nodes, draft.yamlContext), Format.YAML)
        }
    }

    /** Strictly validate the edited face; for links rebuild retained YAML against the current nodes. */
    suspend fun prepare(draft: Draft): Draft = when (draft.format) {
        Format.YAML -> draft.also { readYaml(it.text) }
        Format.LINKS -> {
            val nodes = readLinks(draft.text)
            draft.copy(yamlContext = draft.yamlContext?.let { writeYaml(nodes, it) })
        }
    }

    private suspend fun readLinks(text: String): List<AbstractBean> {
        bounded(text)
        return parseConfigNodeLinks(text.removePrefix("\uFEFF")).also { check(it.isNotEmpty()) }
    }

    private data class YamlSource(val root: Map<*, *>, val rows: List<*>, val nodes: List<AbstractBean>)

    private suspend fun readYaml(text: String): YamlSource {
        bounded(text)
        val root = yaml().load<Any?>(text.removePrefix("\uFEFF")) as? Map<*, *> ?: error("Expected YAML mapping")
        val rows = root["proxies"] as? List<*> ?: error("Missing YAML proxies")
        val nodes = RawUpdater.validateEditableConfig(text)
        // The subscription importer tolerates some explicitly unsupported YAML types. An editor
        // conversion must instead leave the document intact rather than silently omit those nodes.
        check(rows.size == nodes.size) { "YAML contains nodes that cannot be converted" }
        return YamlSource(root, rows, nodes)
    }

    private fun sameNode(a: AbstractBean, b: AbstractBean) = a.name == b.name && a == b

    private suspend fun writeLinks(nodes: List<AbstractBean>): String = buildString {
        var bytes = 0L
        for (node in nodes) {
            currentCoroutineContext().ensureActive()
            val entity = ProxyEntity().apply { putBean(node) }
            val standard = try {
                if (!entity.haveStandardLink()) null else entity.toStdLink().takeIf {
                    it.isNotBlank() && '\r' !in it && '\n' !in it &&
                        parseConfigNodeLinks(it).singleOrNull()?.let { parsed -> sameNode(node, parsed) } == true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            val link = standard ?: node.toUniversalLink().also {
                val parsed = parseConfigNodeLinks(it).single()
                check(sameNode(node, parsed)) { "Node is not round-trippable" }
            }
            bytes += link.encodeToByteArray().size + 1L
            require(bytes <= limit)
            appendLine(link)
        }
    }

    private suspend fun writeYaml(nodes: List<AbstractBean>, retained: String?): String {
        val previous = retained?.let { readYaml(it) }
        if (previous != null && previous.nodes.size == nodes.size &&
            previous.nodes.indices.all { sameNode(previous.nodes[it], nodes[it]) }
        ) return retained

        // Keep provider-specific YAML options on unchanged nodes, even after reordering the links.
        val oldRows = mutableMapOf<Pair<String?, AbstractBean>, ArrayDeque<Any?>>()
        previous?.nodes?.forEachIndexed { index, node ->
            oldRows.getOrPut(node.name to node) { ArrayDeque() }.addLast(previous.rows[index])
        }
        val proxies = nodes.map { node ->
            currentCoroutineContext().ensureActive()
            oldRows[node.name to node]?.removeFirstOrNull() ?: yamlRow(node)
        }
        // Put proxies first so the strict importer sees the declaration even for a flow source.
        val root = linkedMapOf<Any?, Any?>("proxies" to proxies)
        previous?.root?.forEach { (key, value) -> if (key != "proxies") root[key] = value }
        val result = bounded(yaml().dump(root))
        val roundTrip = readYaml(result).nodes
        check(nodes.size == roundTrip.size && nodes.indices.all { sameNode(nodes[it], roundTrip[it]) }) {
            "Nodes changed during YAML conversion"
        }
        return result
    }

    private suspend fun yamlRow(node: AbstractBean): Map<String, Any> {
        // Use portable Clash fields when possible; the local raw record is the lossless fallback
        // for Ninja/Oppa, uncommon transports, and otherwise unrepresentable connection options.
        val native = GroupYamlExport.convert(node)?.apply { put("name", node.name.orEmpty()) }
        if (native != null) {
            val parsed = try {
                RawUpdater.validateEditableConfig(bounded(yaml().dump(mapOf("proxies" to listOf(native))))).singleOrNull()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (parsed != null && sameNode(node, parsed)) return native
        }
        return linkedMapOf("name" to node.name.orEmpty(), "type" to "nekopro", "uri" to node.toUniversalLink())
    }
}
