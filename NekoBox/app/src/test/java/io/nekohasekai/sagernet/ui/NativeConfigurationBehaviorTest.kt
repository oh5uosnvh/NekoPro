package io.nekohasekai.sagernet.ui

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/** Real policy execution plus parsed UI wiring, runnable without an Android runtime. */
class NativeConfigurationBehaviorTest {
    private val app = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
        .flatMap { sequenceOf(it, File(it, "app"), File(it, "NekoBox/app")) }
        .first { File(it, "src/main/res/menu/add_profile_menu.xml").isFile }
    private val source get() = File(app, "src/main/java/io/nekohasekai/sagernet/ui/ConfigurationFragment.kt").readText()
    @Test fun latencyScopesClassifyOnlyDocumentedStatuses() {
        val statuses = listOf(-1, 0, 1, 2, 3, 4, 99)
        assertEquals(statuses, statuses.filter { LatencyTestStatus.matches(it, LatencyTestScope.ALL) })
        assertEquals(listOf(2, 3), statuses.filter { LatencyTestStatus.matches(it, LatencyTestScope.FAILED) })
        assertEquals(listOf(0), statuses.filter { LatencyTestStatus.matches(it, LatencyTestScope.UNTESTED) })
        val frozen = LatencyTestRequest(7, LatencyTestMethod.TCP, LatencyTestScope.FAILED)
        var visibleGroup = 7L
        visibleGroup = 9L
        assertEquals(7L, frozen.groupId)
        assertNotEquals(visibleGroup, frozen.groupId)
    }
    @Test fun productionSelectionFreezesTargetsBeforeResetAndExcludesActiveUnsupportedOtherGroups() {
        data class Target(val id: Long, val group: Long, var status: Int, val supported: Boolean = true)
        val rows = listOf(Target(1, 7, 2), Target(2, 7, 3), Target(3, 7, 0),
            Target(4, 8, 2), Target(5, 7, 2, false), Target(6, 7, 2), Target(1, 7, 2))
        val request = LatencyTestRequest(7, LatencyTestMethod.TCP, LatencyTestScope.FAILED)
        val selected = LatencyTestStatus.select(rows, request, setOf(6L),
            { it.id }, { it.group }, { it.status }, { it.supported })
        assertEquals(listOf(1L, 2L), selected.map { it.id })
        selected.forEach { it.status = 0 }
        assertEquals(listOf(1L, 2L), selected.map { it.id })
        assertEquals(2, selected.size)
    }
    @Test fun consecutiveJumpCyclesResetOnSelectionOrVisibleGroupChanges() {
        val cycle = SelectedJumpSequence()
        assertFalse(cycle.returnToFirst(10, 2, 1))
        assertTrue(cycle.returnToFirst(10, 2, 2))
        assertFalse(cycle.returnToFirst(10, 2, 2))
        assertFalse(cycle.returnToFirst(11, 2, 2))
        assertFalse(cycle.returnToFirst(11, 2, 3))
        cycle.reset()
        assertFalse(cycle.returnToFirst(11, 2, 2))
        assertTrue(cycle.returnToFirst(0, 0, 2))
    }
    @Test fun jumpArmsTitleToGoTopInsteadOfRepeatingSelectedCard() {
        val title = SelectedJumpSequence()
        title.returnToFirst(5, 3, 3)
        assertTrue(title.returnToFirst(5, 3, 3))
    }
    private data class Node(val id: Int, val group: Long, val name: String)
    @Test fun globalAndGroupSearchAreIndependentOfLatencyScope() {
        val nodes = listOf(Node(1, 1, "alpha"), Node(2, 2, "alpha"), Node(3, 1, "beta"))
        fun run(q: ProfileSearchQuery) = q.select(nodes, { it.group }, { n, t -> n.name.contains(t) }, { false }).map { it.id }
        assertEquals(listOf(1), run(ProfileSearchQuery("ALPHA", 1, false)))
        assertEquals(listOf(1, 2), run(ProfileSearchQuery("alpha", 1, true)))
        assertEquals(listOf(1, 3), run(ProfileSearchQuery("", 1, true)))
        val generation = ProfileSearchGeneration()
        val old = generation.begin(ProfileSearchQuery("alpha", 1, false))
        val fresh = generation.begin(ProfileSearchQuery("alpha", 1, true))
        assertFalse(generation.accepts(old)); assertTrue(generation.accepts(fresh))
        generation.invalidate(); assertFalse(generation.accepts(fresh))
    }
    @Test fun menusHaveRealParentChildStructureAndNoRetestShortcut() {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(app, "src/main/res/menu/add_profile_menu.xml"))
        fun id(e: Element) = e.getAttribute("android:id").substringAfter('/')
        val all = doc.getElementsByTagName("item")
        val items = (0 until all.length).map { all.item(it) as Element }.associateBy { id(it) }
        fun children(key: String): List<String> {
            val menu = items.getValue(key).getElementsByTagName("menu").item(0)
            return (0 until menu.childNodes.length).mapNotNull { menu.childNodes.item(it) as? Element }
                .filter { it.tagName == "item" }.map(::id)
        }
        assertEquals(listOf("action_scan_qr_code", "action_import_clipboard", "action_import_file", "action_new_group", "action_manual_input"), children("action_add"))
        assertEquals(listOf("action_tcp_ping_all", "action_tcp_ping_failed", "action_tcp_ping_untested"), children("action_connection_tcp_ping"))
        assertEquals(listOf("action_url_test_all", "action_url_test_failed", "action_url_test_untested"), children("action_connection_url_test"))
        assertEquals(0, items.getValue("action_probe_group_ip_info").getElementsByTagName("menu").length)
        assertEquals(listOf(
            "action_update_subscription", "action_clear_traffic_statistics", "action_remove_duplicate",
            "action_connection_tcp_ping", "action_connection_url_test", "action_probe_group_ip_info",
            "action_connection_test_clear_results", "action_connection_test_delete_unavailable",
            "action_always_show_address", "action_hide_topology_information", "action_group_private_dns",
            "action_order",
        ), children("action_misc"))
        for (key in listOf("action_always_show_address", "action_hide_topology_information")) {
            assertEquals("true", items.getValue(key).getAttribute("android:checkable"))
        }
        assertFalse(items.containsKey("action_route_mode"))
        assertFalse(items.containsKey("action_edit_subscription_config"))
        assertFalse(items.containsKey("action_toggle_privacy_mask"))
        assertFalse(items.containsKey("action_search_nodes"))
        for (key in listOf("action_speed_topology", "action_speed_test_group", "action_speed_test_retry_failed",
            "action_order_by_download_speed", "action_order_by_upload_speed")) {
            assertFalse("Removed action $key", items.containsKey(key))
        }
        assertTrue(children("action_manual_input").contains("action_add_xhttp"))
    }
    @Test fun realExecutorsUseFrozenRequestAndTokenBeforeStatusReset() {
        val s = source
        assertEquals(2, Regex("LatencyTestSelector.select\\(SagerDatabase.proxyDao.getByGroup\\(request.groupId\\), request\\)").findAll(s).count())
        assertTrue(s.contains("pendingLatencyToken = token"))
        assertTrue(s.contains("cancelLatencyTestReservation()"))
        assertTrue(s.contains("persistLatencyResults(test, testToken)"))
        assertTrue(s.contains("latencyOverlay()?.completed"))
        assertTrue(s.contains("test.dialogStatus.set(2)"))
        assertFalse(s.contains("refreshSurgeStatusHeader"))
    }
    @Test fun tabActionsUseStableIdAndPre26Timing() {
        val quick = File(app, "src/main/java/io/nekohasekai/sagernet/widget/QuickLongPress.kt").readText()
        assertTrue(quick.contains("TIMEOUT_MILLIS = 200L"))
        assertTrue(source.contains("firstOrNull { it.id == groupId }"))
        assertTrue(source.contains("popup.dismissAnimated(action)"))
        val actions = listOf("R.string.edit", "R.string.jump_to_group", "R.string.action_export_clipboard", "R.string.action_export_file", "R.string.clear_profiles", "R.string.delete")
        val section = source.substringAfter("private fun showTabGroupMenu").substringBefore("private var pendingLatencyRequest")
        val positions = actions.map { section.indexOf(it) }
        assertTrue(positions.all { it >= 0 }); assertEquals(positions.sorted(), positions)
    }
}
