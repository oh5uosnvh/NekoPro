package io.nekohasekai.sagernet.template

import io.nekohasekai.sagernet.template.BuiltInTemplates.Kind
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class BuiltInTemplatesTest {
    private fun asset(kind: Kind): String = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
        .flatMap { sequenceOf(it, File(it, "app"), File(it, "NekoBox/app")) }
        .map { File(it, "src/main/assets/built-in-templates/${kind.fileName}") }
        .first(File::isFile).readText()

    @Suppress("UNCHECKED_CAST")
    private fun rules(order: String = asset(Kind.ORDER)) = TemplateRules(
        TemplateText.parse(Kind.REGION, asset(Kind.REGION)) as Map<String, List<String>>,
        TemplateText.parse(Kind.FLAG, asset(Kind.FLAG)) as Map<String, String>,
        TemplateText.parse(Kind.ORDER, order) as TemplateOrder,
    )

    @Test fun allBundledAssetsPassEditorValidation() {
        Kind.entries.forEach { BuiltInTemplates.validate(it, asset(it)) }
        val config = TemplateText.parse(Kind.CONFIG, asset(Kind.CONFIG)) as Map<*, *>
        assertEquals(emptyList<Any>(), config["proxies"])
        assertEquals(false, config["allow-lan"])
        assertFalse("dns" in config || "rule-providers" in config || "external-controller" in config)
        assertNull(TemplateText.parse(Kind.SCRIPT, "any inert editor text—even invalid JS"))
    }

    @Test fun addsOneFlagAndPreservesExistingOrUnrecognizedNames() {
        val naming = rules()::name
        val input = listOf("香港01", "sg27", "ＪＰ-02", "United-States #1", "白俄罗斯-2", "Guinea-Bissau 01",
            "🇫🇷 日本", "东京 🚩", "东京 🇺", "东京 🌐", "unknown-running", "  [edge]  ", "")
        val expected = listOf("🇭🇰 香港01", "🇸🇬 sg27", "🇯🇵 ＪＰ-02", "🇺🇸 United-States #1", "🇧🇾 白俄罗斯-2", "🇬🇼 Guinea-Bissau 01") +
            input.drop(6)
        assertEquals(expected, input.map(naming))
        assertEquals(expected, expected.map(naming))
    }

    @Test fun keysUseRegionPriorityAndNaturalCoreWithStableTies() {
        val entries = listOf("unknown 10", "🇯🇵", "HK edge 10", "HK-Edge-02", "HK Edge 2",
            "SG 2", "HK premium 90", "unknown 2", "HK edge 1", "日本 2", "HK Edge 1-12", "HK Edge 1-2")
        val key = rules()::key
        assertEquals(listOf("HK premium 90", "HK edge 1", "HK Edge 1-2", "HK Edge 1-12", "HK-Edge-02", "HK Edge 2", "HK edge 10",
            "SG 2", "🇯🇵", "日本 2", "unknown 10", "unknown 2"), entries.sortedBy { key(it, "") })
        assertEquals(0, key("HK-Edge-02", "").compareTo(key("🇭🇰 HK Edge 2", "")))
    }

    @Test fun editedRulesCanChangeRegionKeywordAndProtocolPriority() {
        val key = rules("regions: [日本, 香港]\npriority: [edge, premium]\nprotocols: [VLESS, SOCKS5]")::key
        val entries = listOf("HK edge 2" to "vmess", "JP premium" to "VLESS", "HK premium" to "VLESS",
            "JP Edge 5" to "SOCKS5", "JP Edge 9" to "vless")
        assertEquals(listOf(entries[4], entries[3], entries[1], entries[0], entries[2]), entries.sortedBy { key(it.first, it.second) })
    }

    @Test fun customOrderKeepsFamiliesTogetherWithinEachRegion() {
        val key = rules()::key
        val labels = listOf("HK A | normal", "HK B | normal", "HK A | iepl", "SG A | premium", "unknown")
        val keys = labels.mapIndexed { index, name -> index.toLong() to key(name, "") }.toMutableList()
        assertEquals(listOf(2L, 0L, 1L, 3L, 4L), BuiltInTemplates.orderedIds(keys))
    }

    @Test fun orderTemplateAcceptsPlainRegionList() {
        val key = rules("- 日本\n- 香港\n")::key
        val keys = mutableListOf(0L to key("HK 1", ""), 1L to key("JP 1", ""))
        assertEquals(listOf(1L, 0L), BuiltInTemplates.orderedIds(keys))
    }

    @Test fun lightweightKeysSortLargeGroups() {
        val key = rules()::key
        val keys = (10_001L downTo 1L).map { it to key("HK edge $it", "SOCKS5") }.toMutableList()
        assertEquals((1L..10_001L).toList(), BuiltInTemplates.orderedIds(keys))
    }

    @Test fun invalidDocumentsReportOnlySafeErrors() {
        val invalid = listOf(Kind.REGION to "region: secret-payload", Kind.REGION to "region: [a]\nregion: [b]",
            Kind.FLAG to "region: secret-payload", Kind.ORDER to "priority: [edge, EDGE]",
            Kind.ORDER to "unknown: [secret-payload]", Kind.CONFIG to "!!java.net.URL [secret-payload]")
        for ((kind, text) in invalid) {
            val error = assertThrows(BuiltInTemplates.TemplateException::class.java) { BuiltInTemplates.validate(kind, text) }
            assertEquals(kind, error.kind)
            assertFalse(error.message.orEmpty().contains("secret-payload"))
            assertNull(error.cause)
        }
        BuiltInTemplates.validate(Kind.ORDER, "# Empty order is valid\n")
        assertThrows(BuiltInTemplates.TemplateException::class.java) {
            BuiltInTemplates.validate(Kind.SCRIPT, "🇭🇰".repeat(32_769))
        }
    }
}
