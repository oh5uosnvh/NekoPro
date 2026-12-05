package io.nekohasekai.sagernet.ui

import android.Manifest.permission.POST_NOTIFICATIONS
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.widget.ImageButton
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DuplicateGroupNavigationInstrumentedTest {
    private data class Fixture(val primary: Long, val copies: List<Long>, val count: Int)
    private val fixtures = ArrayList<Fixture>()

    @Test fun tenClustersRetainOneScanAcrossRepeatedNavigationAndFiltering() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, POST_NOTIFICATIONS)
        }
        val groups = SagerDatabase.groupDao
        val profiles = SagerDatabase.proxyDao
        val savedGroup = DataStore.selectedGroup
        val savedProxy = DataStore.selectedProxy
        val prefix = "DupFixture-${SystemClock.elapsedRealtimeNanos()}"
        val created = ArrayList<Long>()
        try {
            var order = groups.nextOrder() ?: 1L
            fun group(cluster: Int, copy: Int, count: Int): Long {
                val id = groups.createGroup(ProxyGroup(name = "$prefix/$cluster/$copy", userOrder = order++))
                created += id
                profiles.insert(List(count) { index ->
                    ProxyEntity(groupId = id, userOrder = index + 1L).putBean(SOCKSBean().applyDefaultValues().apply {
                        name = "fixture-$copy-$index"
                        serverAddress = "192.0.2.${cluster + 20}"
                        serverPort = 14000 + index
                        username = prefix // isolate from other synthetic tests running in the same database
                    })
                })
                return id
            }
            repeat(10) { cluster ->
                val count = cluster + 3
                fixtures += Fixture(group(cluster, 0, count),
                    List(5 + cluster % 2) { copy -> group(cluster, copy + 1, count - 1) }, count)
            }
            DataStore.selectedGroup = fixtures.first().primary
            val rowCounts = created.associateWith(profiles::countByGroup)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { assertTrue(it.displayFragmentWithId(R.id.nav_group)) }
                lateinit var groupsPage: GroupFragment
                await(scenario, "Groups page and scan action") { host ->
                    val page = groupsPage(host) ?: return@await false
                    if (host.pageSlideTransition.isRunning || page.view?.isShown != true || !page.groupAdapter.hasSnapshot) return@await false
                    groupsPage = page
                    true
                }
                scenario.onActivity {
                    assertTrue(groupsPage.toolbar.menu.performIdentifierAction(R.id.action_duplicate_group_scan, 0))
                }
                lateinit var firstResult: DuplicateGroupSession.Result.Ready
                await(scenario, "scan of all fixtures") { host ->
                    val ready = host.duplicateGroupSession.state.value.result as? DuplicateGroupSession.Result.Ready
                        ?: return@await false
                    if (groupsPage.duplicateResults?.dialog?.isShowing != true) return@await false
                    firstResult = ready
                    assertEquals(10, ready.matches.count { m -> fixtures.any { it.primary == m.primary.id } })
                    fixtures.forEach { f ->
                        val match = ready.matches.single { it.primary.id == f.primary }
                        assertEquals(f.count, match.primary.count)
                        assertEquals(f.copies, match.duplicates.map { it.id })
                    }
                    true
                }
                // Exercise first/last as well as alternating off-screen result rows.
                val route = listOf(9, 0, 8, 1, 7, 2, 6, 3, 5, 4, 9, 2)
                route.forEachIndexed { iteration, cluster ->
                    val fixture = fixtures[cluster]
                    val match = firstResult.matches.single { it.primary.id == fixture.primary }
                    val row = resultRow(scenario, groupsPage, firstResult.matches.indexOf(match))
                    val pick = (iteration * 3 + 1) % fixture.copies.size
                    scenario.onActivity {
                        verifyPills(row)
                        row.findViewById<View>(R.id.duplicate_group_copies_button).performClick()
                    }
                    val popup = awaitPopup(scenario) { groupsPage.duplicateResults?.popupList }
                    clickPopupRow(scenario, popup, pick, fixture.copies.size, selected = false)
                    awaitConfiguration(scenario, fixture.copies[pick], cluster, firstResult)
                    // Open the browse toolbar menu and verify that exactly the visited copy is marked.
                    scenario.onActivity { configuration(it)!!.toolbar.findViewById<View>(R.id.duplicate_group_copies_button).performClick() }
                    val browsePopup = awaitPopup(scenario) { configuration(it)?.duplicatePopupList }
                    verifyPopupRow(scenario, browsePopup, pick, fixture.copies.size, selected = true)
                    val other = (pick + 1) % fixture.copies.size
                    clickPopupRow(scenario, browsePopup, other, fixture.copies.size, selected = false)
                    awaitConfiguration(scenario, fixture.copies[other], cluster, firstResult)
                    scenario.onActivity { configuration(it)!!.toolbar.findViewById<View>(R.id.duplicate_group_primary).performClick() }
                    awaitConfiguration(scenario, fixture.primary, cluster, firstResult)
                    if (iteration == 3) {
                        scenario.recreate()
                        await(scenario, "recreated browse pager") { host ->
                            val page = groupsPage(host) ?: return@await false
                            groupsPage = page
                            configuration(host)?.view?.isShown == true
                        }
                        awaitConfiguration(scenario, fixture.primary, cluster, firstResult)
                    }
                    scenario.onActivity { host ->
                        if (iteration % 2 == 0) {
                            val toolbar = configuration(host)!!.toolbar
                            val back = (0 until toolbar.childCount).map(toolbar::getChildAt).filterIsInstance<ImageButton>()
                                .single { it.contentDescription == host.getText(R.string.duplicate_group_back) }
                            assertTrue(back.performClick())
                        } else host.onBackPressedDispatcher.onBackPressed()
                    }
                    await(scenario, "same result after visit $iteration") { host ->
                        val dialog = groupsPage.duplicateResults?.dialog ?: return@await false
                        if (!dialog.isShowing || host.pageSlideTransition.isRunning) return@await false
                        assertSame(firstResult, host.duplicateGroupSession.state.value.result)
                        assertSame(groupsPage, groupsPage(host))
                        assertFalse(host.binding.vpnControlBar.isShown)
                        assertNull(configuration(host)?.toolbar?.findViewById<View>(R.id.duplicate_group_browse_bar))
                        assertNull(groupsPage.duplicateResults?.popupList)
                        assertEquals(fixtures.first().primary, DataStore.selectedGroup)
                        true
                    }
                    await(scenario, "sticky scroll location after visit $iteration") {
                        val list = groupsPage.duplicateResults?.dialog?.findViewById<RecyclerView>(R.id.duplicate_group_result_list)
                        list?.findViewHolderForAdapterPosition(firstResult.matches.indexOf(match))?.itemView?.isShown == true
                    }
                }
                val fixture = fixtures.first()
                val index = firstResult.matches.indexOfFirst { it.primary.id == fixture.primary }
                var current = resultRow(scenario, groupsPage, index)
                // Clicking a primary directly in the results should use the same destination.
                scenario.onActivity { current.findViewById<View>(R.id.duplicate_group_primary).performClick() }
                awaitConfiguration(scenario, fixture.primary, 0, firstResult)
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                current = resultRow(scenario, groupsPage, index)
                scenario.onActivity { host ->
                    val results = groupsPage.duplicateResults!!
                    results.dialog!!.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                    assertTrue(host.duplicateGroupSession.state.value.hidden.isEmpty())
                    results.confirm!!.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                }
                val hidden = fixtures.flatMap { it.copies }.toSet()
                await(scenario, "confirmed reversible filter") { host ->
                    val ids = groupsPage.groupAdapter.groupList.map { it.id }.toSet()
                    hidden.none(ids::contains) && fixtures.all { it.primary in ids } &&
                        host.duplicateGroupSession.state.value.hidden == hidden
                }
                current = resultRow(scenario, groupsPage, index)
                scenario.onActivity { current.findViewById<View>(R.id.duplicate_group_copies_button).performClick() }
                clickPopupRow(scenario, awaitPopup(scenario) { groupsPage.duplicateResults?.popupList }, 0, fixture.copies.size, false)
                awaitConfiguration(scenario, fixture.copies.first(), 0, firstResult)
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                await(scenario, "restore filter button") { host ->
                    val button = groupsPage.duplicateResults?.dialog?.getButton(AlertDialog.BUTTON_POSITIVE) ?: return@await false
                    if (button.text != host.getText(R.string.duplicate_group_restore)) return@await false
                    assertTrue(button.performClick())
                    true
                }
                await(scenario, "original group inventory after restore") { host ->
                    val ids = groupsPage.groupAdapter.groupList.map { it.id }.toSet()
                    hidden.all(ids::contains) && host.duplicateGroupSession.state.value.hidden.isEmpty()
                }
                assertEquals(savedProxy, DataStore.selectedProxy)
                assertEquals(rowCounts, created.associateWith(profiles::countByGroup))
                assertTrue(created.all { groups.getById(it) != null })
            }
        } finally {
            DataStore.selectedGroup = savedGroup
            created.forEach { id ->
                profiles.deleteByGroup(id)
                groups.deleteById(id)
            }
        }
    }

    private fun groupsPage(host: MainActivity) = host.supportFragmentManager.fragments.filterIsInstance<GroupFragment>().singleOrNull()
    private fun configuration(host: MainActivity) = host.supportFragmentManager.fragments.filterIsInstance<ConfigurationFragment>().singleOrNull()

    private fun awaitConfiguration(scenario: ActivityScenario<MainActivity>, id: Long, cluster: Int,
                                   result: DuplicateGroupSession.Result.Ready) {
        await(scenario, "configuration group $id in cluster $cluster") { host ->
            val page = configuration(host) ?: return@await false
            val row = page.view?.findViewById<View>(R.id.duplicate_group_browse_bar) ?: return@await false
            if (!row.isShown || !row.isLaidOut || host.pageSlideTransition.isRunning ||
                page.adapter.groupList.getOrNull(page.groupPager.currentItem)?.id != id ||
                page.getCurrentGroupFragment()?.adapter == null) return@await false
            assertSame(result, host.duplicateGroupSession.state.value.result)
            val browse = host.duplicateGroupSession.state.value.browse!!
            assertEquals(id, browse.groupId)
            assertEquals(fixtures[cluster].primary, browse.match.primary.id)
            assertEquals(id == browse.match.primary.id, row.findViewById<View>(R.id.duplicate_group_primary).isSelected)
            assertFalse(page.groupPager.isUserInputEnabled)
            assertFalse(page.tabLayout.isShown)
            assertNull(page.duplicatePopupList)
            assertFalse(groupsPage(host)?.duplicateResults?.dialog?.isShowing == true)
            assertFalse(groupsPage(host)?.view?.isShown == true)
            assertNull(page.toolbar.menu.findItem(R.id.action_misc))
            verifyPills(row)
            val toolbar = page.toolbar
            val arrow = (0 until toolbar.childCount).map(toolbar::getChildAt).filterIsInstance<ImageButton>()
                .single { it.contentDescription == host.getText(R.string.duplicate_group_back) }
            assertFalse(Rect.intersects(bounds(arrow), bounds(row.findViewById(R.id.duplicate_group_primary))))
            true
        }
    }

    private fun resultRow(scenario: ActivityScenario<MainActivity>, page: GroupFragment, index: Int): View {
        lateinit var row: View
        await(scenario, "result row $index") { host ->
            if (host.pageSlideTransition.isRunning) return@await false
            val list = page.duplicateResults?.dialog?.findViewById<RecyclerView>(R.id.duplicate_group_result_list)
                ?: return@await false
            val view = list.findViewHolderForAdapterPosition(index)?.itemView
            if (view == null || !view.isLaidOut || !view.getGlobalVisibleRect(Rect())) {
                (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(index, 0)
                return@await false
            }
            row = view
            true
        }
        return row
    }

    private fun awaitPopup(scenario: ActivityScenario<MainActivity>, lookup: (MainActivity) -> RecyclerView?): RecyclerView {
        lateinit var list: RecyclerView
        await(scenario, "duplicate picker") { host ->
            val popup = lookup(host) ?: return@await false
            if (!popup.isLaidOut || !popup.isShown) return@await false
            list = popup
            true
        }
        return list
    }

    private fun verifyPopupRow(scenario: ActivityScenario<MainActivity>, list: RecyclerView, index: Int,
                               count: Int, selected: Boolean): View {
        lateinit var row: View
        await(scenario, "popup item $index of $count") {
            assertEquals(count, list.adapter?.itemCount)
            val container = list.findViewHolderForAdapterPosition(index)?.itemView as? android.view.ViewGroup
            if (container == null || !container.isLaidOut || !container.getGlobalVisibleRect(Rect())) {
                list.scrollToPosition(index)
                return@await false
            }
            val member = container.getChildAt(0)
            assertEquals(selected, member.isSelected)
            assertFalse(member.isLongClickable)
            assertTrue(list.getGlobalVisibleRect(Rect()))
            row = member
            true
        }
        return row
    }

    private fun clickPopupRow(scenario: ActivityScenario<MainActivity>, list: RecyclerView, index: Int,
                              count: Int, selected: Boolean) {
        val row = verifyPopupRow(scenario, list, index, count, selected)
        scenario.onActivity { assertTrue(row.performClick()) }
    }

    private fun verifyPills(row: View) {
        val primary = bounds(row.findViewById(R.id.duplicate_group_primary))
        val duplicates = bounds(row.findViewById(R.id.duplicate_group_copies_button))
        assertTrue(primary.width() > 0 && duplicates.width() > 0)
        assertFalse("Pill hit targets overlap", Rect.intersects(primary, duplicates))
        val extent = bounds(row)
        assertTrue(extent.contains(primary) && extent.contains(duplicates))
    }

    private fun bounds(view: View): Rect {
        val position = IntArray(2).also { view.getLocationOnScreen(it) }
        return Rect(position[0], position[1], position[0] + view.width, position[1] + view.height)
    }

    private fun await(scenario: ActivityScenario<MainActivity>, step: String, done: (MainActivity) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 12_000L
        while (true) {
            var ready = false
            scenario.onActivity { ready = done(it) }
            if (ready) return
            assertTrue("Timed out waiting for $step", SystemClock.uptimeMillis() < deadline)
            SystemClock.sleep(25)
        }
    }
}
