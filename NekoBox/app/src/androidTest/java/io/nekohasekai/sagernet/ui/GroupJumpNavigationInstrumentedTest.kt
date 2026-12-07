package io.nekohasekai.sagernet.ui

import android.Manifest.permission.POST_NOTIFICATIONS
import android.content.Intent
import android.graphics.Matrix
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.animation.AnimationUtils
import android.view.animation.Transformation
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.GroupManager
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.ui.profile.SocksSettingsActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class GroupJumpNavigationInstrumentedTest {
    @Test fun inWindowRevealGrowsAndFadesAtEverySupportedDuration() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals(0, PageWindowMotion(context, 0).reveal)
        assertEquals(R.anim.ui_page_content_enter, PageWindowMotion(context, 375).reveal)
        for (ms in PageTransitionTiming.MIN_MS..PageTransitionTiming.MAX_MS step PageTransitionTiming.STEP_MS) {
            val resId = PageWindowMotion(context, ms).reveal
            val animation = AnimationUtils.loadAnimation(context, resId)
            animation.initialize(320, 640, 320, 640)
            val start = 1000L
            animation.startTime = start
            assertEquals(ms.toLong(), animation.computeDurationHint())
            for (offset in listOf(0L, ms / 4L, ms / 2L, ms.toLong())) {
                val transform = Transformation()
                animation.getTransformation(start + offset, transform)
                val matrix = FloatArray(9).also(transform.matrix::getValues)
                val fraction = offset.toFloat() / ms
                val scale = UiPageMotion.scale(UiPageMotion.progress(fraction))
                val alpha = .65f + .35f * UiPageMotion.incomingAlpha(fraction)
                assertEquals(scale, matrix[Matrix.MSCALE_X], .001f)
                assertEquals(scale, matrix[Matrix.MSCALE_Y], .001f)
                assertEquals((1f - scale) * 160f, matrix[Matrix.MTRANS_X], .2f)
                assertEquals((1f - scale) * 320f, matrix[Matrix.MTRANS_Y], .4f)
                assertEquals(alpha, transform.alpha, .035f)
            }
        }
    }

    @Test fun handoffAnimationDoesNotTransformTheActivitySurface() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val animation = AnimationUtils.loadAnimation(context, R.anim.ui_activity_opaque_handoff)
        animation.initialize(320, 640, 320, 640)
        assertEquals(0L, animation.computeDurationHint())
        animation.startTime = 1000L
        val transform = Transformation()
        animation.getTransformation(1000L, transform)
        assertEquals(1f, transform.alpha, 0f)
        assertTrue(transform.matrix.isIdentity)
    }

    @Test fun groupRouteAndProfileEditorsRevealOnlyContentOnOpenAndBack() {
        grantNotificationPermission()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val savedDuration = DataStore.pageTransitionDurationMs
        DataStore.pageTransitionDurationMs = 1000
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var main: MainActivity
                scenario.onActivity {
                    main = it
                    assertTrue(it.findViewById<View>(android.R.id.content).isShown)
                }
                assumeTrue(instrumentation.targetContext.pageMotionEnabled())
                val reveals = LinkedBlockingQueue<Pair<Class<*>, Boolean>>()
                val monitor = ActivityLifecycleMonitorRegistry.getInstance()
                val callback = ActivityLifecycleCallback { activity, stage ->
                    if (stage == Stage.RESUMED) {
                        val window = activity.window
                        val content = activity.findViewById<View>(android.R.id.content)
                        val onlyContentMoves = content?.animation?.computeDurationHint() == 1000L &&
                            window.attributes.alpha == 1f && window.decorView.alpha == 1f &&
                            window.decorView.animation == null
                        reveals.add(activity.javaClass to onlyContentMoves)
                    }
                }
                instrumentation.runOnMainSync { monitor.addLifecycleCallback(callback) }
                try {
                    for (editor in listOf(GroupSettingsActivity::class.java, RouteSettingsActivity::class.java,
                        SocksSettingsActivity::class.java)) {
                        scenario.onActivity { host ->
                            if (editor == GroupSettingsActivity::class.java) host.launchNewGroup()
                            else host.startActivity(Intent(host, editor))
                        }
                        assertEquals("${editor.simpleName} open", editor to true, reveals.poll(5, TimeUnit.SECONDS))
                        // RESUMED is where we sample the reveal, not a guarantee of input focus.
                        // Send the real Back key only after the editor owns focus and has covered Main.
                        awaitEditorBackTarget(main, editor)
                        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                        assertEquals("return from ${editor.simpleName}", MainActivity::class.java to true,
                            reveals.poll(5, TimeUnit.SECONDS))
                    }
                } finally {
                    instrumentation.runOnMainSync { monitor.removeLifecycleCallback(callback) }
                }
            }
        } finally {
            DataStore.pageTransitionDurationMs = savedDuration
        }
    }

    @Test fun jumpButtonFadesBeforeChangingPagerOrSelection() = verifyJump(interrupt = false)

    @Test fun aNewDestinationCancelsThePendingGroupSelection() = verifyJump(interrupt = true)

    @Test fun anUnstartedFragmentEffectDoesNotBlockTheNavigationHandoff() {
        grantNotificationPermission()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val transition = PageSlideTransition()
            var handoffs = 0
            scenario.onActivity { host ->
                val holder = host.binding.fragmentHolder
                val page = View(host)
                val commit = transition.prepare(holder, 300L, { it === page }) { handoffs++ }
                // AndroidX collects a custom animator before checking for a visibility change.
                assertNotNull(transition.create(page, enter = false, nextAnim = R.animator.page_scale_fade))
                commit()
                assertEquals(0, handoffs)
            }
            await(scenario) { handoffs == 1 }
        }
    }

    private fun awaitEditorBackTarget(main: MainActivity, editor: Class<out ThemedActivity>) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        val deadline = SystemClock.uptimeMillis() + 5_000L
        var observed = ""
        do {
            var ready = false
            instrumentation.runOnMainSync {
                val mainStage = monitor.getLifecycleStageOf(main)
                val resumed = monitor.getActivitiesInStage(Stage.RESUMED)
                val target = resumed.singleOrNull { it.javaClass == editor }
                val focused = target?.hasWindowFocus() == true
                // ThemedActivity records opaque coverage in onStop, before a genuine return reveal.
                ready = mainStage == Stage.STOPPED && focused
                observed = "Main=$mainStage, resumed=${resumed.map { it.javaClass.simpleName }}, " +
                    "editorFocused=$focused"
            }
            if (ready) return
            SystemClock.sleep(10)
        } while (SystemClock.uptimeMillis() < deadline)
        fail("${editor.simpleName} did not become the Back target over stopped MainActivity ($observed)")
    }

    private fun grantNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            instrumentation.uiAutomation.grantRuntimePermission(
                instrumentation.targetContext.packageName, POST_NOTIFICATIONS,
            )
        }
    }

    private fun verifyJump(interrupt: Boolean) {
        grantNotificationPermission()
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
                    if (host.pageSlideTransition.isRunning || !root.isLaidOut || rows.isLayoutRequested) return@await false
                    assertTrue("The newly added Groups page must be visible after its enter effect", root.isShown)
                    assertEquals(1f, root.alpha, 0f)
                    assertEquals(1f, root.scaleX, 0f)
                    assertEquals(1f, root.scaleY, 0f)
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
                    expectAnimation = host.pageTransitionDurationMs() > 0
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
                    assertEquals(0f, outgoing.translationX, 0f)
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
