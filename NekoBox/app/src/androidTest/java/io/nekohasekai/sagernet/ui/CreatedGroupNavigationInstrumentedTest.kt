package io.nekohasekai.sagernet.ui

import android.Manifest.permission.POST_NOTIFICATIONS
import android.os.Build
import android.os.SystemClock
import androidx.appcompat.widget.Toolbar
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.SagerDatabase
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CreatedGroupNavigationInstrumentedTest {
    @Test fun basicSaveOpensTheNewGroupInConfiguration() = verifyReturn(GroupType.BASIC)

    @Test fun subscriptionSaveOpensTheNewGroupInConfiguration() = verifyReturn(GroupType.SUBSCRIPTION)

    @Test fun cancelKeepsTheOriginalGroupPage() = verifyReturn(null)

    private fun verifyReturn(type: Int?) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(
                instrumentation.targetContext.packageName, POST_NOTIFICATIONS,
            )
        }
        val savedGroup = DataStore.selectedGroup
        val name = "Created-group navigation ${SystemClock.elapsedRealtimeNanos()}"
        val groups = SagerDatabase.groupDao
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { it.displayFragmentWithId(R.id.nav_group) }
                lateinit var originalPage: GroupFragment
                await("group page") {
                    var ready = false
                    scenario.onActivity { host ->
                        val page = host.supportFragmentManager.fragments.filterIsInstance<GroupFragment>()
                            .singleOrNull()
                        if (page?.view?.isShown == true && !host.pageSlideTransition.isRunning) {
                            originalPage = page
                            ready = true
                        }
                    }
                    ready
                }
                val monitor = instrumentation.addMonitor(GroupSettingsActivity::class.java.name, null, false)
                val editor = try {
                    scenario.onActivity {
                        assertTrue(originalPage.toolbar.menu.performIdentifierAction(R.id.action_new_group, 0))
                    }
                    checkNotNull(monitor.waitForActivityWithTimeout(5_000)) as GroupSettingsActivity
                } finally {
                    instrumentation.removeMonitor(monitor)
                }
                try {
                    await("new-group editor") {
                        var ready = false
                        instrumentation.runOnMainSync {
                            ready = editor.supportFragmentManager.findFragmentById(R.id.settings)?.view != null &&
                                editor.findViewById<Toolbar>(R.id.toolbar).menu.findItem(R.id.action_apply) != null
                        }
                        ready
                    }
                    instrumentation.runOnMainSync {
                        if (type != null) {
                            DataStore.groupName = name
                            DataStore.groupType = type
                            // A saved subscription need not download nodes to be navigable.
                            DataStore.subscriptionLink = ""
                        }
                        val menu = editor.findViewById<Toolbar>(R.id.toolbar).menu
                        val action = if (type == null) android.R.id.home else R.id.action_apply
                        if (type == null) assertTrue(editor.onSupportNavigateUp())
                        else assertTrue(menu.performIdentifierAction(action, 0))
                    }
                    await("editor to finish") { editor.isDestroyed }
                } finally {
                    instrumentation.runOnMainSync { if (!editor.isFinishing && !editor.isDestroyed) editor.finish() }
                }
                if (type == null) {
                    scenario.onActivity { host ->
                        assertTrue(originalPage.view?.isShown == true)
                        assertFalse(host.binding.vpnControlBar.isShown)
                    }
                    assertTrue(groups.allGroups().none { it.name == name })
                } else {
                    val created = groups.allGroups().single { it.name == name }
                    assertEquals(type, created.type)
                    await("configuration pager and tab to select group ${created.id}") {
                        var ready = false
                        scenario.onActivity { host ->
                            val config = host.supportFragmentManager.fragments.filterIsInstance<ConfigurationFragment>()
                                .singleOrNull()
                            ready = config?.view?.isShown == true && originalPage.view == null &&
                                !host.pageSlideTransition.isRunning && host.binding.vpnControlBar.isShown &&
                                config.adapter.groupList.getOrNull(config.groupPager.currentItem)?.id == created.id &&
                                config.adapter.groupList.getOrNull(config.tabLayout.selectedTabPosition)?.id == created.id &&
                                DataStore.selectedGroup == created.id
                        }
                        ready
                    }
                }
            }
        } finally {
            DataStore.selectedGroup = savedGroup
            groups.allGroups().filter { it.name == name }.forEach { groups.deleteById(it.id) }
        }
    }

    private fun await(step: String, done: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000L
        while (!done()) {
            assertTrue("Timed out waiting for $step", SystemClock.uptimeMillis() < deadline)
            SystemClock.sleep(20)
        }
    }
}
