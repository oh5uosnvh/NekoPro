package io.nekohasekai.sagernet.ui

import android.graphics.Color
import android.Manifest.permission.POST_NOTIFICATIONS
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.tabs.TabLayout
import io.nekohasekai.sagernet.widget.GroupPillTabLayout
import io.nekohasekai.sagernet.widget.GroupTabPill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConfigurationGroupMotionInstrumentedTest {
    @Test fun tapsSlideLivePagerRowsAndCoalesceDistantRequests() {
        if (Build.VERSION.SDK_INT >= 33) {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, POST_NOTIFICATIONS)
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val ids = (1L..6L).toList()
            lateinit var pager: ViewPager2
            lateinit var strip: GroupPillTabLayout
            lateinit var transition: GroupPageTransition
            var ready = true
            var firstCardPresented = false
            var middleOffsets = 0
            var expectAnimation = false
            val preparations = mutableListOf<Pair<Long, Boolean>>()
            val settled = mutableListOf<Int>()
            val thumbSuppression = mutableListOf<Boolean>()
            scenario.onActivity { host ->
                expectAnimation = host.pageMotionEnabled()
                val parent = host.findViewById<ViewGroup>(android.R.id.content)
                val frame = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
                strip = GroupPillTabLayout(host).apply {
                    tabMode = TabLayout.MODE_SCROLLABLE
                }
                ids.forEach { id -> strip.addTab(strip.newTab().apply { GroupTabPill.bindTab(this, "Group $id") }, false) }
                pager = ViewPager2(host).apply {
                    offscreenPageLimit = 1
                    adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                        override fun getItemCount() = ids.size
                        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
                            object : RecyclerView.ViewHolder(View(parent.context).apply {
                                layoutParams = ViewGroup.LayoutParams(-1, -1)
                            }) {}
                        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                            holder.itemView.setBackgroundColor(if (position % 2 == 0) Color.BLUE else Color.GREEN)
                        }
                    }
                }
                frame.addView(strip, LinearLayout.LayoutParams(-1, -2))
                frame.addView(pager, LinearLayout.LayoutParams(-1, 220))
                parent.addView(frame, ViewGroup.LayoutParams(-1, -2))
                transition = GroupPageTransition(pager, strip, { ids }, { settled.add(it) }, { false },
                    preparePage = { id, distant -> preparations.add(id to distant) },
                    isPageReady = { ready }, releaseColdTail = { if (it == 6L) firstCardPresented = true },
                    onThumbVisibilityChanged = {
                        thumbSuppression.add(transition.isActive || pager.scrollState != ViewPager2.SCROLL_STATE_IDLE)
                    })
                strip.onGroupTap = { transition.request(ids[it]) }
                pager.registerOnPageChangeCallback(transition)
                pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                    override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
                        val list = pager.getChildAt(0)
                        assertEquals(1f, list.alpha, 0f)
                        assertEquals(1f, list.scaleX, 0f)
                        assertEquals(1f, list.scaleY, 0f)
                        assertEquals(0f, list.translationX, 0f) // ViewPager2 moves its live children by scrolling.
                        if (positionOffset > 0f && positionOffset < 1f) middleOffsets++
                    }
                })
            }
            waitUntil(scenario) { pager.width > 0 && !strip.isLayoutRequested }
            scenario.onActivity { strip.getTabAt(1)?.view?.performClick() }
            waitUntil(scenario) { !transition.isActive && settled.lastOrNull() == 1 }
            scenario.onActivity {
                assertEquals(1, pager.currentItem)
                assertEquals(1, strip.selectedTabPosition)
                if (expectAnimation) assertTrue("No intermediate pager scroll offset", middleOffsets > 0)
                else assertEquals(0, middleOffsets)
                assertEquals(2L to false, preparations.single())
                assertTrue(thumbSuppression.contains(true))
                assertEquals(false, thumbSuppression.lastOrNull())
                ready = false
                if (expectAnimation) {
                    // Exercise requests during real pager dispatch rather than polling a short-lived frame.
                    pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                        private var step = 0

                        override fun onPageSelected(position: Int) {
                            if (pager.scrollState != ViewPager2.SCROLL_STATE_SETTLING) return
                            when {
                                step == 0 && position == 5 -> {
                                    step++
                                    assertEquals(1, strip.selectedTabPosition)
                                    assertFalse(firstCardPresented)
                                    for (tab in listOf(3, 2, 5, 2, 3)) {
                                        assertTrue(strip.getTabAt(tab)!!.view.performClick())
                                    }
                                    assertEquals(listOf(2L to false, 6L to true), preparations)
                                }
                                step == 1 && position == 3 -> {
                                    step++
                                    assertEquals(listOf(2L to false, 6L to true, 4L to true), preparations)
                                    firstCardPresented = false
                                    ready = true
                                    assertTrue(strip.getTabAt(5)!!.view.performClick())
                                }
                            }
                        }
                    })
                }
                strip.getTabAt(5)?.view?.performClick()
            }
            if (!expectAnimation) {
                waitUntil(scenario) { !transition.isActive && settled.lastOrNull() == 5 }
                scenario.onActivity {
                    assertTrue(firstCardPresented)
                    assertEquals(5, strip.selectedTabPosition)
                    assertEquals(listOf(2L to false, 6L to true), preparations)
                    pager.unregisterOnPageChangeCallback(transition)
                    transition.close()
                }
                return@use
            }
            waitUntil(scenario) {
                !transition.isActive && settled.takeLast(3) == listOf(5, 3, 5)
            }
            scenario.onActivity {
                assertTrue(firstCardPresented)
                assertEquals(listOf(2L to false, 6L to true, 4L to true, 6L to true), preparations)
                assertEquals(5, strip.selectedTabPosition)
                assertEquals(strip.selectionScrollX(5), strip.scrollX)
                val row = strip.getChildAt(0)
                val last = strip.getTabAt(5)!!.view
                assertTrue(row.left + last.right - strip.scrollX <= strip.width)
                assertEquals(0, row.paddingEnd)
                assertEquals(0f, pager.getChildAt(0).translationX, 0f)
                assertEquals(1f, pager.getChildAt(0).alpha, 0f)
                assertEquals(1f, pager.getChildAt(0).scaleX, 0f)
                assertTrue(pager.isUserInputEnabled)
                pager.unregisterOnPageChangeCallback(transition)
                transition.close()
            }
        }
    }

    private fun waitUntil(scenario: ActivityScenario<MainActivity>, done: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000L
        do {
            var finished = false
            scenario.onActivity { finished = done() }
            if (finished) return
            Thread.sleep(16)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Timed out waiting for configuration group transition")
    }
}
