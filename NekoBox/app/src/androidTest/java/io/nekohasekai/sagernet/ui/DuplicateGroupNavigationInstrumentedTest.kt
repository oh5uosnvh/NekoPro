package io.nekohasekai.sagernet.ui

import android.Manifest.permission.POST_NOTIFICATIONS
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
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
    private data class Family(val primary: Long, val copies: List<Long>, val primaryName: String, val copyNames: List<String>) {
        val all get() = listOf(primary) + copies
    }

    @Test fun tenFamiliesStayLockedAcrossTwelveRoundTripsAndRecreation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, POST_NOTIFICATIONS)
        }
        val groups = SagerDatabase.groupDao
        val profiles = SagerDatabase.proxyDao
        val previous = DataStore.selectedGroup
        val selectedNode = DataStore.selectedProxy
        val prefix = "DuplicateReview-${SystemClock.elapsedRealtimeNanos()}"
        val created = ArrayList<Long>()
        try {
            var order = groups.nextOrder() ?: 1L
            fun group(name: String, family: Int, count: Int): Long {
                val id = groups.createGroup(ProxyGroup(name = name, userOrder = order++))
                created += id
                profiles.insert(List(count) { node ->
                    ProxyEntity(groupId = id, userOrder = node + 1L).putBean(SOCKSBean().applyDefaultValues().apply {
                        this.name = "$name/node-$node"
                        serverAddress = "192.0.2.${family + 20}"
                        serverPort = 12000 + node
                        username = prefix
                    })
                })
                return id
            }
            val families = List(10) { family ->
                val count = family + 3
                val name = "$prefix/$family/main"
                val primary = group(name, family, count)
                val copies = List(5 + family % 2) { "$prefix/$family/copy-$it" }
                Family(primary, copies.map { group(it, family, count - 1) }, name, copies)
            }
            assertEquals(65, created.size)
            val nodeCounts = created.associateWith(profiles::countByGroup)
            DataStore.selectedGroup = families.first().primary
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { assertTrue(it.displayFragmentWithId(R.id.nav_group)) }
                await(scenario, "normal Groups list") { host ->
                    val page = findGroups(host) ?: return@await false
                    page.view?.isShown == true && page.groupAdapter.hasSnapshot && !host.pageSlideTransition.isRunning
                }
                scenario.onActivity {
                    assertTrue(findGroups(it)!!.toolbar.menu.performIdentifierAction(R.id.action_duplicate_group_scan, 0))
                }
                lateinit var initial: DuplicateGroupSession.Result.Ready
                await(scenario, "scan results in the Groups page") { host ->
                    val view = findGroups(host)?.view ?: return@await false
                    val ready = host.duplicateGroupSession.state.value.result as? DuplicateGroupSession.Result.Ready
                        ?: return@await false
                    if (view.findViewById<RecyclerView>(R.id.duplicate_group_result_list)?.isShown != true) return@await false
                    initial = ready
                    for (family in families) {
                        val match = ready.matches.single { it.primary.id == family.primary }
                        assertEquals(family.copies, match.duplicates.map { it.id })
                    }
                    true
                }
                val route = listOf(9, 0, 8, 1, 7, 2, 6, 3, 5, 4, 9, 2)
                route.forEachIndexed { step, familyIndex ->
                    val family = families[familyIndex]
                    val position = initial.matches.indexOfFirst { it.primary.id == family.primary }
                    clickRowControl(scenario, R.id.duplicate_group_result_list, position, R.id.duplicate_group_edit)
                    awaitDetail(scenario, family, initial)
                    val copy = (step * 3 + 1) % family.copies.size
                    openDetailGroup(scenario, family.copyNames[copy])
                    awaitBrowse(scenario, family, family.copies[copy], initial)
                    scenario.onActivity { host ->
                        assertTrue(findConfig(host)!!.requireView().findViewById<View>(R.id.native_topbar_jump).performClick())
                    }
                    awaitBrowse(scenario, family, family.primary, initial)
                    if (step == 3) {
                        scenario.recreate()
                        awaitBrowse(scenario, family, family.primary, initial)
                    }
                    scenario.onActivity { host ->
                        if (step % 2 == 0) clickBack(host, findConfig(host)!!)
                        else host.onBackPressedDispatcher.onBackPressed()
                    }
                    awaitDetail(scenario, family, initial)
                    scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                    await(scenario, "same scan result after round trip $step") { host ->
                        val list = findGroups(host)?.view?.findViewById<RecyclerView>(R.id.duplicate_group_result_list)
                        if (list?.isShown != true) return@await false
                        assertSame(initial, host.duplicateGroupSession.state.value.result)
                        assertNull(host.duplicateGroupSession.state.value.detail)
                        assertEquals(families.first().primary, DataStore.selectedGroup)
                        true
                    }
                }
                scenario.onActivity { host ->
                    val toolbar = checkNotNull(findGroups(host)?.duplicateReviewToolbar)
                    assertTrue(toolbar.menu.performIdentifierAction(R.id.action_duplicate_group_exit, 0))
                }
                await(scenario, "exit restores the ordinary Groups page") { host ->
                    val page = findGroups(host) ?: return@await false
                    page.view?.findViewById<RecyclerView>(R.id.duplicate_group_result_list)?.isShown != true &&
                        page.toolbar.menu.findItem(R.id.action_duplicate_group_scan) != null
                }
            }
            assertEquals(selectedNode, DataStore.selectedProxy)
            assertEquals(nodeCounts, created.associateWith(profiles::countByGroup))
        } finally {
            DataStore.selectedGroup = previous
            created.forEach { id -> profiles.deleteByGroup(id); groups.deleteById(id) }
        }
    }

    private fun findGroups(host: MainActivity) = host.supportFragmentManager.fragments.filterIsInstance<GroupFragment>().singleOrNull()
    private fun findConfig(host: MainActivity) = host.supportFragmentManager.fragments.filterIsInstance<ConfigurationFragment>().singleOrNull()

    private fun clickBack(host: MainActivity, page: ToolbarFragment) {
        val description = host.getText(R.string.duplicate_group_back)
        val root = page.requireView()
        val matches = ArrayList<View>()
        root.findViewsWithText(matches, description, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        assertTrue(matches.first { it.isShown && it.isClickable }.performClick())
    }

    private fun awaitDetail(scenario: ActivityScenario<MainActivity>, family: Family, initial: DuplicateGroupSession.Result.Ready) {
        await(scenario, "detail for ${family.primary}") { host ->
            val page = findGroups(host) ?: return@await false
            val list = page.view?.findViewById<RecyclerView>(R.id.duplicate_group_detail_list) ?: return@await false
            if (!list.isShown || host.pageSlideTransition.isRunning) return@await false
            val state = host.duplicateGroupSession.state.value
            if (!state.showResults || host.duplicateGroupSession.pendingResultReturn ||
                state.detail?.primary?.id != family.primary) return@await false
            assertSame(initial, state.result)
            assertNull(state.browse)
            assertFalse(host.binding.vpnControlBar.isShown)
            true
        }
    }

    private fun awaitBrowse(scenario: ActivityScenario<MainActivity>, family: Family, id: Long,
                            initial: DuplicateGroupSession.Result.Ready) {
        await(scenario, "locked configuration group $id") { host ->
            val page = findConfig(host) ?: return@await false
            if (page.view?.isShown != true || host.pageSlideTransition.isRunning ||
                !page.isDuplicateGroupSettled(id)) return@await false
            val group = page.getCurrentGroupFragment() ?: return@await false
            if (group.adapter == null) return@await false
            val list = group.view?.findViewById<RecyclerView>(R.id.configuration_list) ?: return@await false
            val node = (0 until list.childCount).asSequence().map(list::getChildAt)
                .filterNotNull().firstOrNull { it.isShown &&
                    !it.findViewById<TextView>(R.id.profile_name)?.text.isNullOrBlank() } ?: return@await false
            val state = host.duplicateGroupSession.state.value
            assertSame(initial, state.result)
            assertEquals(family.all, page.adapter.groupList.map { it.id })
            assertEquals(family.all.size, page.tabLayout.tabCount)
            assertFalse(host.binding.vpnControlBar.isShown)
            assertFalse(page.requireView().findViewById<View>(R.id.native_topbar_add).isEnabled)
            assertFalse(node.isClickable)
            assertFalse(node.performClick())
            true
        }
    }

    private fun openDetailGroup(scenario: ActivityScenario<MainActivity>, name: String) {
        var next = 0
        await(scenario, "detail card $name") { host ->
            val list = findGroups(host)?.view?.findViewById<RecyclerView>(R.id.duplicate_group_detail_list)
                ?: return@await false
            if (!list.isShown || list.isLayoutRequested) return@await false
            for (i in 0 until list.childCount) {
                val row = list.getChildAt(i)
                if (row.findViewById<TextView>(R.id.group_name)?.text?.toString() != name) continue
                val jump = row.findViewById<View>(R.id.group_jump) ?: continue
                if (!jump.isShown) continue
                assertTrue(jump.performClick())
                return@await true
            }
            val count = list.adapter?.itemCount ?: 0
            if (next < count) list.scrollToPosition(next++)
            false
        }
    }

    private fun clickRowControl(scenario: ActivityScenario<MainActivity>, listId: Int, position: Int, control: Int) {
        assertTrue(position >= 0)
        await(scenario, "result row $position") { host ->
            val list = findGroups(host)?.view?.findViewById<RecyclerView>(listId) ?: return@await false
            if (!list.isShown) return@await false
            val view = list.findViewHolderForAdapterPosition(position)?.itemView?.findViewById<View>(control)
            if (view?.isShown != true || !view.isLaidOut) {
                list.scrollToPosition(position)
                return@await false
            }
            assertTrue(view.performClick())
            true
        }
    }

    private fun await(scenario: ActivityScenario<MainActivity>, step: String, check: (MainActivity) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 12_000L
        while (true) {
            var ready = false
            scenario.onActivity { ready = check(it) }
            if (ready) return
            assertTrue("Timed out waiting for $step", SystemClock.uptimeMillis() < deadline)
            SystemClock.sleep(25)
        }
    }
}
