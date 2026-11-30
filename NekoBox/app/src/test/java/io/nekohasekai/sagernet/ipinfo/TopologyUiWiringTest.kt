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
    fun bothCardAndHeaderUseTheTestedGate() {
        val formatter = section("internal fun formatIpInfoSpannable(", "private fun sameProbeProfile")
        assertTrue(formatter.contains("= TopologyDisplayPolicy.visibleText(hide) {"))
        val header = section("fun refreshSurgeStatusHeader()", "override fun onPreferenceDataStoreChanged")
        assertTrue(header.contains("val headerIpText = TopologyDisplayPolicy.visibleText(hideAddress) {"))
        assertTrue(header.contains("ipSummaryView.text = headerIpText ?: \"\""))
        assertTrue(header.contains("ipSummaryView.isVisible = !headerIpText.isNullOrBlank()"))
        assertTrue(source.contains("profileIpInfo.text = ipInfoText ?: \"\""))
        assertTrue(source.contains("profileIpInfo.isVisible = !ipInfoText.isNullOrBlank()"))
        assertTrue(source.contains("pf.formatIpInfoSpannable(view.context, proxyEntity, hideAddress)"))
    }

    @Test
    fun headerClearsBeforeAsyncWorkAndRejectsStalePrivacySnapshots() {
        val header = section("fun refreshSurgeStatusHeader()", "override fun onPreferenceDataStoreChanged")
        val immediate = header.substringBefore("runOnDefaultDispatcher {")
        assertTrue(immediate.contains("if (hideAddress) {"))
        assertTrue(immediate.contains("ipSummaryView.text = \"\""))
        assertTrue(immediate.contains("ipSummaryView.isGone = true"))
        val apply = header.substringAfter("onMainDispatcher {").substringBefore("titleView.text =")
        assertTrue(apply.contains("refreshGeneration == surgeHeaderRefreshGeneration"))
        assertTrue(apply.contains("hideAddress == DataStore.hideNodeAddress"))
        assertTrue(apply.contains("selectedId == DataStore.selectedProxy"))
    }

    @Test
    fun onlyTheEyeToggleWritesPrivacyAndProbePathsCannotEnableDisplay() {
        val writes = Regex("DataStore\\.(?:hideNodeAddress|showNodeIpOwner)\\s*=(?!=)")
            .findAll(source).map { it.value }.toList()
        assertEquals(listOf("DataStore.hideNodeAddress ="), writes)
        val toggle = section("private fun toggleScreenshotPrivacyMask()", "private fun toggleInlineNodeSearch()")
        assertTrue(toggle.contains("DataStore.hideNodeAddress = nextHidden"))
        assertTrue(toggle.contains("notifyDataSetChanged()"))
        assertTrue(toggle.contains("refreshSurgeStatusHeader()"))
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
        assertTrue(source.contains("hideAddress -> AddressRedactor.redactAddress(rawAddress)"))
        assertTrue(source.contains("profileName.text = AddressRedactor.cardTitle("))
    }

    @Test
    fun freshInstallKeepsExistingVisibleDefaultAndPanelsStartGone() {
        val store = File(appDir, "src/main/java/io/nekohasekai/sagernet/database/DataStore.kt").readText()
        assertTrue(store.contains("var hideNodeAddress by configurationStore.boolean(Key.HIDE_NODE_ADDRESS) { false }"))
        for ((layout, id) in listOf("layout_profile.xml" to "profile_ip_info",
            "layout_group_list.xml" to "surge_active_ip_summary")) {
            val xml = File(appDir, "src/main/res/layout/$layout").readText()
            val panel = xml.substringAfter("android:id=\"@+id/$id\"").substringBefore("/>")
            assertTrue(panel.contains("android:visibility=\"gone\""))
        }
    }
}
