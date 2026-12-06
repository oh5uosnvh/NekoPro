package io.nekohasekai.sagernet.ui

import android.Manifest.permission.POST_NOTIFICATIONS
import android.animation.ValueAnimator
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.animation.AnimationUtils
import android.view.animation.Transformation
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.GroupManager
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GroupJumpNavigationInstrumentedTest {
    @Test fun windowAndFragmentPagesNeverDrawBothContentsAtTheSameTime() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val incoming = AnimationUtils.loadAnimation(context, R.anim.ui_unified_activity_enter)
        val outgoing = AnimationUtils.loadAnimation(context, R.anim.ui_unified_activity_exit)
        val start = 1000L
        for (animation in listOf(incoming, outgoing)) {
            animation.initialize(320, 640, 320, 640)
            animation.startTime = start
            assertEquals(240L, animation.computeDurationHint())
        }
        for (time in 0..240) {
            val into = Transformation().also { incoming.getTransformation(start + time, it) }.alpha
            val out = Transformation().also { outgoing.getTransformation(start + time, it) }.alpha
            assertTrue("window content overlaps at ${time}ms ($into/$out)", minOf(into, out) < .015f)
            val section = time / 240f
            assertEquals("incoming timing at $time", UiPageMotion.phase(section, true), into, .035f)
            assertEquals("outgoing timing at $time", 1f - UiPageMotion.phase(section, false), out, .035f)
        }
    }

    @Test fun jumpButtonFadesAndShrinksBeforeChangingPagerOrSelection() = verifyJump(interrupt = false)

    @Test fun aNewDestinationCancelsThePendingGroupSelection() = verifyJump(interrupt = true)

    private fun verifyJump(interrupt: Boolean) {
        if (Build.VERSION.SDK_INT >= 33) {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            instrumentation.uiAutomation.grantRuntimePermission(
                instrumentation.targetContext.packageName, POST_NOTIFICATIONS,
            )
        }
        val savedGroup = DataStore.selectedGroup
        val (source, target) = runBlocking {
            GroupManager.createGroup(ProxyGroup(name = "Jump test source")) to
                GroupManager.createGroup(ProxyGroup(name = "Jump test target"))
        }
        DataStore.selectedGroup = source.id
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var config: ConfigurationFragment
                lateinit var outgoing: View
                lateinit var button: View
                await(scenario) { host ->
                    val page = host.supportFragmentManager.fragments.filterIsInstance<ConfigurationFragment>()
                        .singleOrNull() ?: return@await false
                    if (page.view == null || page.adapter.groupList.getOrNull(page.groupPager.currentItem)
                            ?.id != source.id || !page.adapter.containsItem(target.id) ||
                        page.adapter.groupList.getOrNull(page.tabLayout.selectedTabPosition)?.id != source.id
                    ) return@await false
                    config = page
                    host.displayFragmentWithId(R.id.nav_group)
                    true
                }
                await(scenario) { host ->
                    val groupPage = host.supportFragmentManager.fragments.filterIsInstance<GroupFragment>()
                        .singleOrNull() ?: return@await false
                    val root = groupPage.view ?: return@await false
                    val rows = root.findViewById<RecyclerView>(R.id.group_list)
                    if (host.pageSlideTransition.isRunning || rows.isLayoutRequested) return@await false
                    val row = rows.findViewHolderForItemId(target.id)?.itemView ?: run {
                        val items = rows.adapter ?: return@await false
                        val position = (0 until items.itemCount).firstOrNull { items.getItemId(it) == target.id }
                            ?: return@await false
                        rows.scrollToPosition(position)
                        return@await false
                    }
                    outgoing = root
                    button = row.findViewById(R.id.group_jump)
                    true
                }
                var observedFade = false
                var navigatedAway = false
                var expectAnimation = true
                scenario.onActivity { host ->
                    if (Build.VERSION.SDK_INT >= 26) expectAnimation = ValueAnimator.areAnimatorsEnabled()
                    assertTrue(button.performClick())
                    // Another queued tap must not replace the first button's destination.
                    host.openConfigurationGroup(source.id)
                    assertEquals(source.id, DataStore.selectedGroup)
                }
                await(scenario) { host ->
                    val visibleId = config.adapter.groupList[config.groupPager.currentItem].id
                    val selectedTabId = config.adapter.groupList.getOrNull(config.tabLayout.selectedTabPosition)?.id
                    if (host.pageSlideTransition.isRunning && !navigatedAway) {
                        assertEquals(source.id, visibleId)
                        assertEquals(source.id, selectedTabId)
                        assertEquals(source.id, DataStore.selectedGroup)
                        assertEquals(0f, outgoing.translationX, 0f)
                        if (outgoing.alpha in 0.05f..0.95f && outgoing.scaleX < 1f) {
                            assertEquals(outgoing.scaleX, outgoing.scaleY, .001f)
                            assertTrue(outgoing.scaleX >= UiPageMotion.MIN_SCALE)
                            observedFade = true
                            if (interrupt) {
                                host.displayFragmentWithId(R.id.nav_settings)
                                navigatedAway = true
                            }
                        }
                    }
                    if (interrupt && expectAnimation) {
                        navigatedAway && !host.pageSlideTransition.isRunning &&
                            host.supportFragmentManager.fragments.any { it is SettingsFragment && !it.isHidden }
                    } else !host.pageSlideTransition.isRunning && visibleId == target.id &&
                        selectedTabId == target.id && DataStore.selectedGroup == target.id
                }
                if (expectAnimation) assertTrue("Group screen never shrank and faded", observedFade)
                scenario.onActivity {
                    assertEquals(1f, outgoing.alpha, 0f)
                    assertEquals(1f, outgoing.scaleX, 0f)
                    assertEquals(1f, outgoing.scaleY, 0f)
                }
                if (navigatedAway) assertEquals(source.id, DataStore.selectedGroup)
            }
        } finally {
            DataStore.selectedGroup = savedGroup
            SagerDatabase.groupDao.deleteGroup(listOf(source, target))
        }
    }

    private fun await(scenario: ActivityScenario<MainActivity>, done: (MainActivity) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000L
        do {
            var ready = false
            scenario.onActivity { ready = done(it) }
            if (ready) return
            SystemClock.sleep(10)
        } while (SystemClock.uptimeMillis() < deadline)
        fail("Timed out waiting for group navigation")
    }
}
