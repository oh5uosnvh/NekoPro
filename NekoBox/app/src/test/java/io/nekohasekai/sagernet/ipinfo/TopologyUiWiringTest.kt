package io.nekohasekai.sagernet.ipinfo

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Source-contract checks supplement the Android-free policy behavior tests (not a UI runtime test). */
class TopologyUiWiringTest {
    private val appDir: File = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
        .flatMap { dir -> sequenceOf(dir, File(dir, "app"), File(dir, "NekoBox/app")) }
        .first { File(it, "src/main/java/io/nekohasekai/sagernet/ui/ConfigurationFragment.kt").isFile }
    private val source = File(appDir,
        "src/main/java/io/nekohasekai/sagernet/ui/ConfigurationFragment.kt").readText()

    private fun section(start: String, end: String): String =
        source.substringAfter(start).substringBefore(end)

    @Test
    fun cardUsesTheTestedGate() {
        val formatter = section("internal fun formatIpInfoSpannable(", "private fun sameProbeProfile")
        assertTrue(formatter.contains("= TopologyDisplayPolicy.visibleText(hide) {"))
        assertTrue(source.contains("profileIpInfo.text = ipInfoText ?: \"\""))
        assertTrue(source.contains("profileIpInfo.isVisible = !ipInfoText.isNullOrBlank()"))
        assertTrue(source.contains("TopologyDisplayPolicy.showInline(DataStore.hideTopologyInformation, isDualColumn)"))
        assertTrue(source.contains("pf.formatIpInfoSpannable(view.context, proxyEntity, hide = !inlineTopology)"))
    }

    @Test
    fun obsoleteHeaderIsAbsentFromLayoutAndCallbacks() {
        val layout = File(appDir, "src/main/res/layout/layout_group_list.xml").readText()
        assertFalse(layout.contains("surge_status_card"))
        assertFalse(source.contains("refreshSurgeStatusHeader"))
        assertFalse(source.contains("surgeActiveIpSummary"))
    }

    @Test
    fun onlyDisplayToggleWritesTopologyPreferenceAndProbesCannotEnableDisplay() {
        val writes = Regex("DataStore\\.(?:hideNodeAddress|showNodeIpOwner|hideTopologyInformation)\\s*=(?!=)")
            .findAll(source).map { it.value }.toList()
        assertEquals(listOf("DataStore.hideTopologyInformation ="), writes)
        assertTrue(source.contains("DataStore.hideTopologyInformation = !DataStore.hideTopologyInformation"))
        assertTrue(section("private fun refreshCardDisplay()", "private fun onSearchQueryChanged(")
            .contains("notifyDataSetChanged()"))
        assertFalse(source.contains("ensureTopologyDisplayEnabled"))
        assertTrue(section("private fun requestNodeIpInfo(", "private data class IpCardProbeOutcome")
            .contains("applyTopologyOutcomeOnMain(id, outcome)"))
        assertTrue(section("fun probeGroupIpInfo(", "private fun cancelAllTests(")
            .contains("applyTopologyOutcomeOnMain(item.id, outcome)"))
    }

    @Test
    fun completionRetainsAllCacheFieldsAndRebindsWithoutChangingPrivacy() {
        val update = section("fun updateTopologyResult(", "private fun getItem(")
        for (field in listOf("entryIp", "entryProvider", "exitIp", "exitProvider")) {
            assertTrue(update.contains("profile.$field = $field"))
        }
        assertTrue(update.contains("profile.ipInfoUpdatedAt = updatedAt"))
        assertTrue(update.contains("holder.bind(profile)"))
        assertTrue(update.contains("notifyItemChanged(index)"))
        assertFalse(source.contains("AddressRedactor.cardTitle("))
        assertFalse(source.contains("AddressRedactor.redactAddress(rawAddress)"))
        assertTrue(source.contains("profileName.text = proxyEntity.displayName()"))
        assertTrue(source.contains("profileAddress.setEndpoint(address)"))
    }

    @Test
    fun cacheDialogReadsLocallyAndOnlyExplicitRetestStartsNetwork() {
        val click = section("private fun confirmNodeIpInfo(id:", "private fun confirmNodeIpProbe(id:")
        assertTrue(click.contains("SagerDatabase.proxyDao.getById(id)"))
        assertTrue(click.contains("hasTestedTopologyCache(cached)"))
        assertTrue(click.contains("hide = false"))
        assertTrue(click.contains(".setNeutralButton(R.string.compact_topology_retest)"))
        assertFalse(click.contains("requestNodeIpInfo("))
        assertTrue(source.contains("TopologyDisplayPolicy.testedButton(pf.hasTestedTopologyCache(proxyEntity), isProbingThis)"))
        assertTrue(source.contains("R.string.compact_topology_tested"))
        assertTrue(source.contains("if (tested) R.drawable.bg_card_topology_tested else R.drawable.bg_card_action_pill"))
        val testedBackground = File(appDir, "src/main/res/drawable/bg_card_topology_tested.xml").readText()
        assertTrue(testedBackground.contains("<solid android:color=\"@color/surge_green\""))
        assertTrue(source.contains("profileSpeedTest.isVisible = !select && !isDualColumn"))
        assertTrue(source.contains("if (!select && !isDualColumn) speedTestResultText(proxyEntity) else null"))
        assertFalse(source.contains("alwaysShowAddress by lazy"))
    }

    @Test
    fun migrationIsOnceOnlyAndDoesNotOverwriteAnExplicitNewPreference() {
        val store = File(appDir, "src/main/java/io/nekohasekai/sagernet/database/DataStore.kt").readText()
        assertTrue(store.contains("if (topologyAddressSplitMigratedV1) return"))
        assertTrue(store.contains("configurationStore.getBoolean(Key.HIDE_TOPOLOGY_INFORMATION), hideNodeAddress"))
        assertTrue(store.contains("hideNodeAddress = false"))
        assertTrue(store.contains("topologyAddressSplitMigratedV1 = true"))
        assertTrue(source.contains("DataStore.migrateTopologyAddressSplit()"))
    }

    @Test
    fun actionRowOwnsSpeedResultsAndDnsEntryExposesBothManagers() {
        val xml = File(appDir, "src/main/res/layout/layout_profile.xml").readText()
        val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(appDir, "src/main/res/layout/layout_profile.xml"))
        val elements = doc.getElementsByTagName("TextView")
        val result = (0 until elements.length).map { elements.item(it) as org.w3c.dom.Element }
            .first { it.getAttribute("android:id") == "@+id/profile_speed_result" }
        assertEquals("@+id/profile_action_row", (result.parentNode as org.w3c.dom.Element).getAttribute("android:id"))
        assertEquals("2", result.getAttribute("android:maxLines"))
        assertTrue(source.contains("return rates.joinToString(\"\\n\")"))
        assertTrue(xml.contains("io.nekohasekai.sagernet.widget.ServerPortTextView"))
        assertTrue(source.contains("PrivateDnsDialogHelper.showForCurrentGroup(this, hosts = which == 1)"))
        assertTrue(source.contains("getString(R.string.compact_doh), getString(R.string.compact_hosts)"))
        assertTrue(source.contains("if (proxyEntity.speedTestMode == \"both\") \"download_upload\""))
    }

    @Test
    fun freshInstallKeepsExistingVisibleDefaultAndPanelsStartGone() {
        val store = File(appDir, "src/main/java/io/nekohasekai/sagernet/database/DataStore.kt").readText()
        assertTrue(store.contains("var hideNodeAddress by configurationStore.boolean(Key.HIDE_NODE_ADDRESS) { false }"))
        for ((layout, id) in listOf("layout_profile.xml" to "profile_ip_info")) {
            val xml = File(appDir, "src/main/res/layout/$layout").readText()
            val panel = xml.substringAfter("android:id=\"@+id/$id\"").substringBefore("/>")
            assertTrue(panel.contains("android:visibility=\"gone\""))
        }
    }
}
