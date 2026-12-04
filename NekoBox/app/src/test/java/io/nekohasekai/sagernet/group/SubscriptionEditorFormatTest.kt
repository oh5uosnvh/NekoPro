package io.nekohasekai.sagernet.group

import com.google.gson.JsonParser
import io.nekohasekai.sagernet.fmt.shadowsocks.ShadowsocksBean
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import io.nekohasekai.sagernet.group.SubscriptionEditorFormat.Format
import io.nekohasekai.sagernet.ktx.parseConfigNodeLinks
import kotlinx.coroutines.runBlocking
import moe.matsuri.nb4a.proxy.config.ConfigBean
import moe.matsuri.nb4a.proxy.xhttp.XhttpBean
import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.yaml.snakeyaml.Yaml

class SubscriptionEditorFormatTest {
    @get:Rule val temp = TemporaryFolder()
    private val socks = "socks5://node.example:1080#First\n"
    private val extra = "socks5://other.example:1080#Extra\n"
    private val doh = "https://resolver.example/dns-query"
    private val yaml = """
        # keep original formatting when possible
        dns: {enable: true, nameserver-policy: {'node.example,other.example': ['$doh']}}
        hosts: {node.example: '192.0.2.10'}
        proxies:
          - {type: socks5, name: First, server: node.example, port: 1080, vendor-option: Keep}
        rules: ['MATCH,DIRECT']
    """.trimIndent()

    @Test fun base64IsOpenedAndPastedAsPlainLinks() = runBlocking {
        val raw = "# 测试\r\n${socks}"
        val encoded = raw.encodeUtf8()
        for (wrapper in listOf(encoded.base64().chunked(13).joinToString("\r\n"), encoded.base64Url().trimEnd('='))) {
            val opened = SubscriptionEditorFormat.open("\uFEFF$wrapper")
            assertEquals(Format.LINKS, opened.format)
            assertEquals(raw, opened.text)
            assertEquals(opened, SubscriptionEditorFormat.edited(wrapper, Format.YAML, null))
            val out = SubscriptionEditorFormat.convert(opened)
            assertEquals(Format.YAML, out.format)
            assertEquals("socks5", proxyRows(out.text).single()["type"])
            assertEquals("First", parseConfigNodeLinks(SubscriptionEditorFormat.convert(out).text).single().name)
        }
        assertTrue(runCatching { SubscriptionEditorFormat.open("////") }.isFailure)
    }

    @Test fun largeWrappedBase64KeepsEveryLineAndRejectsAMixedTail() = runBlocking {
        val raw = buildString {
            append("\uFEFF# comment\r\n")
            repeat(30_000) { append("  socks5://node-$it.example:1080#Node-$it\r\n") }
        }
        fun wrap(text: String) = text.encodeUtf8().base64().chunked(76).joinToString("\r\n")
        assertEquals(raw.removePrefix("\uFEFF"), SubscriptionEditorFormat.open(wrap(raw)).text)
        val mixed = wrap(raw + "proxies: []")
        assertEquals(mixed, SubscriptionEditorFormat.edited(mixed, Format.LINKS, null).text)
    }

    @Test fun savesAndReopensEitherRepresentationWhileKeepingDnsAndHosts() = runBlocking {
        val store = SubscriptionConfigFileStore(temp.newFolder("editor"))
        val opened = SubscriptionEditorFormat.open(yaml)
        val links = SubscriptionEditorFormat.convert(opened)
        assertEquals(Format.LINKS, links.format)
        assertTrue(links.text.lineSequence().filter(String::isNotBlank).all { "://" in it })
        assertEquals(yaml, SubscriptionEditorFormat.convert(links).text)

        val edited = SubscriptionEditorFormat.prepare(links.copy(text = extra + links.text))
        store.save(1, edited.text, SubscriptionConfigFileStore.LOCAL_EDIT_USER_AGENT,
            ownedProfileIds = listOf(7, 6), editorYaml = edited.yamlContext)
        val stored = checkNotNull(store.read(1))
        assertEquals(listOf(7L, 6L), stored.ownedProfileIds)
        assertEquals(edited, SubscriptionEditorFormat.open(stored.content, stored.editorYaml))
        assertEquals(listOf(doh), RawUpdater.extractClashProxyServerNameservers(stored.configurationText,
            parseConfigNodeLinks(stored.content)))
        assertEquals(listOf("192.0.2.10"), GroupHosts.fromSubscription(stored.configurationText)["node.example"])
        val convertedBack = SubscriptionEditorFormat.convert(edited)
        val rows = proxyRows(convertedBack.text)
        assertEquals(listOf("Extra", "First"), rows.map { it["name"] })
        assertEquals("Keep", rows[1]["vendor-option"])
        assertTrue(convertedBack.text.contains("MATCH,DIRECT"))

        store.save(1, convertedBack.text, SubscriptionConfigFileStore.LOCAL_EDIT_USER_AGENT)
        val yamlSnapshot = checkNotNull(store.read(1))
        assertNull(yamlSnapshot.editorYaml)
        assertEquals(convertedBack, SubscriptionEditorFormat.open(yamlSnapshot.content, yamlSnapshot.editorYaml))
        store.restore(1, stored)
        assertEquals(stored.editorYaml, store.read(1)?.editorYaml)
    }

    @Test fun keepsFourProtocolFieldsWithoutDependingOnTheOriginalYaml() = runBlocking {
        val source = """
            proxies:
              - {name: X365, type: vless, server: a.example, port: 443, uuid: '9a000001-0000-4000-8000-000000000001%23X365',
                 packet-encoding: none, tls: true, servername: tls.example, network: xhttp,
                 xhttp-opts: {path: '/some%2Fpath', mode: packet-up, host: edge.example, extra: {no_sse_header: true}}}
              - {name: Turbo, type: ss, server: b.example, port: 1443, cipher: aes-128-gcm, password: 'key%2Bkeep%23viewTurbo'}
              - {name: Fast, type: fastup, server: c.example, port: 2443, password: 'key%23fastup', mpw: separate,
                 sni: tls.example, skip-cert-verify: true}
              - {name: Blackstone, type: xhttp, server: landing.example, port: 8443, gateway: '[2001:db8::1]:9443',
                 uuid: decoy, password: 'key%23keep:310102', auth: '0203', fake-net: {tcp: example},
                 padding-len: '12-61', outbound-extra: '{"connect_timeout":"9s"}'}
        """.trimIndent()
        val links = SubscriptionEditorFormat.convert(SubscriptionEditorFormat.open(source))
        val standaloneYaml = SubscriptionEditorFormat.convert(links.copy(yamlContext = null))
        val before = RawUpdater.validateEditableConfig(source)
        val after = RawUpdater.validateEditableConfig(standaloneYaml.text)
        assertEquals(before.map { it.name }, after.map { it.name })
        assertEquals(before, after)
        assertTrue((after[0] as VMessBean).isX365)
        assertEquals("key%2Bkeep#viewTurbo", (after[1] as ShadowsocksBean).password)
        assertEquals("separate", (after[2] as TrojanBean).mpw)
        assertEquals("0203", (after[3] as XhttpBean).auth)
    }

    @Test fun flowYamlWithLeadingCommentAndLocalEnvelopeHaveCorrectBoundaries() = runBlocking {
        val flow = "# comment\n---\n{dns: {enable: true}, proxies: [{type: socks5, server: node.example, port: 1080}]}"
        val opened = SubscriptionEditorFormat.open(flow)
        assertEquals(Format.YAML, opened.format)
        assertEquals(flow, SubscriptionEditorFormat.convert(SubscriptionEditorFormat.convert(opened)).text)
        val oppa = SubscriptionEditorFormat.edited("oppa://key@node.example:443?pre-connect=3#Oppa\n", Format.LINKS, null)
        val yamlDraft = SubscriptionEditorFormat.convert(oppa)
        assertEquals("nekopro", proxyRows(yamlDraft.text).single()["type"])
        val node = RawUpdater.validateEditableConfig(yamlDraft.text).single() as ConfigBean
        assertEquals(3, JsonParser.parseString(node.config).asJsonObject["pre_connect"].asInt)
        assertTrue(runCatching { RawUpdater.parseSubscription(yamlDraft.text) }.isFailure)
        assertEquals(node, parseConfigNodeLinks(SubscriptionEditorFormat.convert(yamlDraft).text).single())
    }

    @Test fun rejectsPartialInputsRatherThanDeletingNodes() = runBlocking {
        val incomplete = "$yaml\n".replace("rules:", "  - {type: direct, name: unsupported}\nrules:")
        val mixed = SubscriptionEditorFormat.edited(socks + "not a node\n", Format.LINKS, null)
        assertTrue(runCatching { SubscriptionEditorFormat.convert(mixed) }.isFailure)
        val badYaml = SubscriptionEditorFormat.open(incomplete)
        assertTrue(runCatching { SubscriptionEditorFormat.convert(badYaml) }.isFailure)
        assertTrue(runCatching { SubscriptionEditorFormat.prepare(badYaml) }.isFailure)
        val rawJson = SubscriptionEditorFormat.edited("""{"outbounds":[]}""", Format.YAML, null)
        assertTrue(runCatching { SubscriptionEditorFormat.prepare(rawJson) }.isFailure)
    }

    private fun proxyRows(text: String): List<Map<String, Any>> =
        Yaml().load<Map<String, List<Map<String, Any>>>>(text).getValue("proxies")
}
