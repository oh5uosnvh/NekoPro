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
        assertTrue(source.contains("profileAddress.text = if (showAddress) proxyEntity.displayAddress() else \"\""))
        assertTrue(source.contains("pf.alwaysShowAddress && !DataStore.hideNodeAddress"))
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
    fun topologyPrecedesProtocolInPre26StatusRow() {
        val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(appDir, "src/main/res/layout/layout_profile.xml"))
        val elements = doc.getElementsByTagName("*")
        val views = (0 until elements.length).map { elements.item(it) as org.w3c.dom.Element }
            .associateBy { it.getAttribute("android:id").substringAfter('/') }
        fun children(id: String) = views.getValue(id).childNodes.let { nodes ->
            (0 until nodes.length).mapNotNull { nodes.item(it) as? org.w3c.dom.Element }
                .map { it.getAttribute("android:id").substringAfter('/') }
        }
        assertEquals(listOf("profile_ip_probe", "profile_type", "profile_status"), children("status_row"))
        assertEquals("?attr/colorPrimary", views.getValue("profile_ip_probe").getAttribute("android:textColor"))
        assertEquals("?attr/colorPrimary", views.getValue("profile_type").getAttribute("android:textColor"))
        assertEquals("1", views.getValue("profile_type").getAttribute("android:layout_weight"))
        assertEquals("56dp", views.getValue("profile_status").getAttribute("android:minWidth"))
        assertEquals("io.nekohasekai.sagernet.widget.EndpointTextView", views.getValue("profile_address").tagName)
        assertEquals("io.nekohasekai.sagernet.widget.ProfileNameTextView", views.getValue("profile_name").tagName)
        assertTrue(children("title_row").containsAll(listOf("traffic_text", "edit", "double_column_menu", "share", "remove")))
        assertTrue(source.contains("dualColumnMenu.isVisible = !select && isDualColumn"))
        assertTrue(source.contains("editButton.isVisible = !select && !isDualColumn"))
        assertFalse(views.keys.any { it.startsWith("profile_speed") || it.startsWith("profile_action") })
        assertTrue(source.contains("PrivateDnsDialogHelper.showForCurrentGroup(this, hosts = which == 1)"))
        assertTrue(source.contains("getString(R.string.compact_doh), getString(R.string.compact_hosts)"))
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
