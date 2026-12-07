package io.nekohasekai.sagernet.ui

import android.Manifest.permission.POST_NOTIFICATIONS
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.tabs.TabLayout
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.widget.GroupPillTabLayout
import io.nekohasekai.sagernet.widget.GroupTabPill
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConfigurationGroupMotionInstrumentedTest {
    @Test fun fingerSwipesMoveLivePagesInBothDirections() = withFixture { scenario, f ->
        fun swipe(from: Int, to: Int) {
            scenario.onActivity {
                val down = SystemClock.uptimeMillis()
                val direction = to - from
                val startX = f.pager.width * (if (direction > 0) .85f else .15f)
                for (step in 0..11) {
                    val action = when (step) {
                        0 -> MotionEvent.ACTION_DOWN
                        11 -> MotionEvent.ACTION_UP
                        else -> MotionEvent.ACTION_MOVE
                    }
                    val x = startX - direction * f.pager.width * .7f * minOf(step, 10) / 10f
                    val event = MotionEvent.obtain(down, down + step * 30L, action, x, f.pager.height / 2f, 0)
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    f.pager.dispatchTouchEvent(event)
                    event.recycle()
                    if (step == 6) {
                        assertEquals(ViewPager2.SCROLL_STATE_DRAGGING, f.pager.scrollState)
                        assertTrue(f.offsets.last() in 0f..1f && f.offsets.last() !in listOf(0f, 1f))
                        assertNotEquals(0, f.pages.layoutManager!!.findViewByPosition(from)!!.left)
                        assertTrue(f.thumbSuppression.last())
                        f.assertRestored()
                    }
                }
            }
            waitUntil(scenario) { f.settled.lastOrNull() == to }
        }
        swipe(0, 1)
        swipe(1, 0)
        scenario.onActivity {
            assertTrue(f.preparations.isEmpty())
            assertEquals(0, f.strip.selectedTabPosition)
            assertFalse(f.thumbSuppression.last())
            f.assertRestored()
        }
    }

    @Test fun neighboringAndDistantTapsFadeCardsAndSlideTheCapsule() = withFixture { scenario, f ->
        var hiddenAtJump = false
        var alignedHiddenFrames = 0
        scenario.onActivity {
            f.onSelected = { position ->
                if (position == 1) {
                    hiddenAtJump = f.pages.visibility == View.INVISIBLE &&
                        f.strip.selectedTabPosition == 0 && f.thumbSuppression.last()
                }
            }
            // Observe and unblock the gated traversal on the UI thread, not through
            // ActivityScenario polling (which waits for the UI thread to be idle).
            f.onFrame = {
                if (f.transition.isActive && f.pager.currentItem == 1 &&
                    f.pages.layoutManager?.findViewByPosition(1)?.left == 0 && !f.ready
                ) {
                    assertEquals(View.INVISIBLE, f.pages.visibility)
                    assertEquals(0, f.strip.selectedTabPosition)
                    if (++alignedHiddenFrames == 2) f.ready = true
                }
            }
            assertTrue(f.strip.getTabAt(1)!!.view.performClick())
        }
        waitUntil(scenario) { !f.transition.isActive && f.settled.lastOrNull() == 1 }
        scenario.onActivity {
            assertTrue("The tap must jump while the cards are hidden", hiddenAtJump)
            assertEquals(2, alignedHiddenFrames)
            f.onFrame = {}
            assertEquals(listOf(2L to false), f.preparations)
            f.assertTap(0, 1)
            f.frames.clear()
            f.offsets.clear()
            // Same-frame requests and requests made at the distant jump retain just the last ID.
            f.onSelected = { position ->
                if (position == 5) {
                    assertEquals(View.INVISIBLE, f.pages.visibility)
                    assertEquals(1, f.strip.selectedTabPosition)
                    for (tab in listOf(4, 2, 4, 3)) f.strip.getTabAt(tab)!!.view.performClick()
                }
            }
            for (tab in listOf(2, 4, 5)) f.strip.getTabAt(tab)!!.view.performClick()
        }
        waitUntil(scenario) { !f.transition.isActive && f.settled.takeLast(2) == listOf(5, 3) }
        scenario.onActivity {
            assertEquals(listOf(2L to false, 6L to true, 4L to true), f.preparations)
            assertEquals(listOf(2L, 6L, 4L), f.released)
            f.assertTap(1, 5)
            assertEquals(3, f.strip.selectedTabPosition)
            assertEquals(f.strip.selectionScrollX(3), f.strip.scrollX)
        }
    }

    @Test fun zeroDurationSkipsTransformsAndClosingDiscardsTheQueuedRequest() = withFixture(duration = 0) { scenario, f ->
        scenario.onActivity { f.strip.getTabAt(1)!!.view.performClick() }
        waitUntil(scenario) { f.transition.isActive && f.pager.currentItem == 1 }
        scenario.onActivity {
            assertEquals(View.INVISIBLE, f.pages.visibility)
            assertEquals(1f, f.pages.alpha, 0f)
            assertEquals(1f, f.pages.scaleX, 0f)
            assertEquals(0, f.strip.selectedTabPosition)
            f.ready = true
        }
        waitUntil(scenario) { !f.transition.isActive && f.settled.lastOrNull() == 1 }
        scenario.onActivity {
            f.assertTap(0, 1)
            f.ready = false
            f.strip.getTabAt(5)!!.view.performClick()
        }
        waitUntil(scenario) { f.transition.isActive && f.pager.currentItem == 5 }
        scenario.onActivity {
            f.strip.getTabAt(2)!!.view.performClick()
            f.close()
            assertFalse(f.transition.isActive)
            assertFalse(f.thumbSuppression.last())
            assertEquals(listOf(2L, 6L), f.released)
            f.assertRestored()
        }
    }

    private data class Frame(val page: Int, val alpha: Float, val scale: Float, val scroll: Int, val selected: Int)

    private class Fixture(host: MainActivity) {
        val ids = (1L..6L).toList()
        val strip = GroupPillTabLayout(host).apply { tabMode = TabLayout.MODE_SCROLLABLE }
        val pager = ViewPager2(host).apply { layoutDirection = View.LAYOUT_DIRECTION_LTR; offscreenPageLimit = 1 }
        val pages = pager.getChildAt(0) as RecyclerView
        val expectAnimation = host.pageTransitionDurationMs() > 0
        val preparations = mutableListOf<Pair<Long, Boolean>>()
        val settled = mutableListOf<Int>()
        val released = mutableListOf<Long>()
        val thumbSuppression = mutableListOf<Boolean>()
        val offsets = mutableListOf<Float>()
        val frames = mutableListOf<Frame>()
        var onSelected: (Int) -> Unit = {}
        var onFrame: () -> Unit = {}
        var ready = false
        lateinit var transition: GroupPageTransition
            private set

        init {
            val frame = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
            ids.forEach { id -> strip.addTab(strip.newTab().apply { GroupTabPill.bindTab(this, "Test group $id") }, false) }
            pager.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                init { setHasStableIds(true) }
                override fun getItemId(position: Int) = ids[position]
                override fun getItemCount() = ids.size
                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
                    object : RecyclerView.ViewHolder(View(parent.context).apply {
                        layoutParams = ViewGroup.LayoutParams(-1, -1)
                    }) {}
                override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                    holder.itemView.setBackgroundColor(if (position % 2 == 0) Color.BLUE else Color.GREEN)
                }
            }
            // Exercise centering for both adjacent and distant destinations on any screen width.
            frame.addView(strip, LinearLayout.LayoutParams((150 * host.resources.displayMetrics.density).toInt(), -2))
            frame.addView(pager, LinearLayout.LayoutParams(-1, 220))
            host.findViewById<ViewGroup>(android.R.id.content).addView(frame, ViewGroup.LayoutParams(-1, -2))
            transition = GroupPageTransition(pager, strip, { ids }, { settled.add(it) }, { false },
                preparePage = { id, distant -> preparations.add(id to distant) },
                isPageReady = { ready }, releaseColdTail = { released.add(it) },
                onThumbVisibilityChanged = {
                    thumbSuppression.add(transition.isActive || pager.scrollState != ViewPager2.SCROLL_STATE_IDLE)
                })
            strip.selectTab(strip.getTabAt(0), false)
            strip.settleSelection(0)
            strip.onGroupTap = { transition.request(ids[it]) }
            pager.registerOnPageChangeCallback(transition)
            pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
                    offsets.add(positionOffset)
                }
                override fun onPageSelected(position: Int) = onSelected(position)
            })
            frame.viewTreeObserver.addOnPreDrawListener {
                onFrame()
                if (transition.isActive && pages.visibility == View.VISIBLE) {
                    frames.add(Frame(pager.currentItem, pages.alpha, pages.scaleX, strip.scrollX, strip.selectedTabPosition))
                    assertEquals(0f, pages.translationX, 0f)
                    assertTrue(thumbSuppression.last())
                }
                true
            }
        }

        fun assertTap(from: Int, to: Int) {
            assertTrue("Tap drove a horizontal pager scroll", offsets.all { it == 0f })
            if (expectAnimation) {
                val exit = frames.filter { it.page == from && it.selected == from && it.alpha > 0f && it.alpha < 1f }
                val enter = frames.filter { it.page == to && it.selected == from && it.alpha > 0f && it.alpha < 1f }
                assertTrue("Missing shrink/fade frames for $from → $to", exit.any { it.scale < 1f })
                assertTrue("Missing grow/fade frames for $from → $to", enter.any { it.scale < 1f })
                val start = strip.selectionScrollX(from)
                val end = strip.selectionScrollX(to)
                assertTrue("Fixture tabs do not require scrolling", start < end)
                val intermediate = (exit + enter).map { it.scroll }.distinct().filter { it > start && it < end }
                assertTrue("Capsule viewport snapped: $intermediate", intermediate.size >= 2)
                assertEquals(intermediate.sorted(), intermediate)
            } else assertTrue(frames.all { it.alpha == 1f && it.scale == 1f })
            assertFalse(thumbSuppression.last())
            assertRestored()
        }

        fun assertRestored() {
            assertEquals(View.VISIBLE, pages.visibility)
            assertEquals(1f, pages.alpha, 0f)
            assertEquals(1f, pages.scaleX, 0f)
            assertEquals(1f, pages.scaleY, 0f)
            assertEquals(0f, pages.translationX, 0f)
            assertTrue(pager.isUserInputEnabled)
        }

        fun close() {
            pager.unregisterOnPageChangeCallback(transition)
            transition.close()
        }
    }

    private fun withFixture(duration: Int = 400, run: (ActivityScenario<MainActivity>, Fixture) -> Unit) {
        if (Build.VERSION.SDK_INT >= 33) {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, POST_NOTIFICATIONS)
        }
        val savedDuration = DataStore.pageTransitionDurationMs
        DataStore.pageTransitionDurationMs = duration
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var fixture: Fixture
                scenario.onActivity { fixture = Fixture(it) }
                waitUntil(scenario) { fixture.pager.isLaidOut && !fixture.strip.isLayoutRequested }
                try { run(scenario, fixture) } finally { scenario.onActivity { fixture.close() } }
            }
        } finally {
            DataStore.pageTransitionDurationMs = savedDuration
        }
    }

    private fun waitUntil(scenario: ActivityScenario<MainActivity>, done: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000L
        do {
            var finished = false
            scenario.onActivity { finished = done() }
            if (finished) return
            SystemClock.sleep(16)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Timed out waiting for configuration group transition")
    }
}
