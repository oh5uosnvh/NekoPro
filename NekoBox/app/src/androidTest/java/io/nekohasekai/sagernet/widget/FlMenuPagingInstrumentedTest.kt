package io.nekohasekai.sagernet.widget

import android.graphics.Rect
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.ui.StunActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class FlMenuPagingInstrumentedTest {
    @Test fun repeatedPushAndPopHaveBoundedLayoutAndPreserveAnchor() {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            for ((gravity, direction) in listOf(Gravity.TOP to View.LAYOUT_DIRECTION_LTR,
                Gravity.BOTTOM to View.LAYOUT_DIRECTION_RTL)) {
                lateinit var anchor: View
                scenario.onActivity { host ->
                    fun dp(value: Int) = (value * host.resources.displayMetrics.density).roundToInt()
                    anchor = View(host).apply { layoutDirection = direction }
                    host.setContentView(FrameLayout(host).apply {
                        // Leave less room on the outside than a root menu needs.
                        // BOTTOM only places the trigger; FlMenu chooses its own side.
                        setPadding(dp(32), dp(48), dp(32), dp(48))
                        addView(anchor, FrameLayout.LayoutParams(dp(56), dp(56), gravity or Gravity.CENTER_HORIZONTAL))
                    })
                }
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                lateinit var popup: FlMenuPopup
                lateinit var rootBounds: Rect
                lateinit var rootGeometry: String
                var layouts = 0
                var selected = 0
                val submenuItem = 1001
                val leaf = 1002
                scenario.onActivity {
                    val menu = PopupMenu(it, anchor).menu
                    val sub = menu.addSubMenu(0, submenuItem, 0, "More")
                    sub.add(0, leaf, 0, "A substantially wider menu item with a title").isCheckable = true
                    // Force the destination to hit the viewport cap in both directions.
                    repeat(32) { n -> sub.add("Synthetic option ${n + 1}") }
                    popup = FlMenu.showNavigation(anchor, menu) { selected = it.itemId; true }
                    popup.contentView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layouts++ }
                }
                try {
                    val expectAbove = gravity == Gravity.BOTTOM
                    val fixture = "gravity=$gravity direction=$direction"
                    await(scenario) {
                        val surface = popup.contentView
                        surface.isLaidOut && surface.alpha == 1f && surface.scaleX == 1f &&
                            surface.scaleY == 1f && surface.translationX == 0f && surface.translationY == 0f
                    }
                    scenario.onActivity {
                        val anchorBounds = bounds(anchor)
                        rootBounds = bounds(popup.contentView)
                        rootGeometry = geometry(popup)
                        val side = if (expectAbove) "above" else "below"
                        assertTrue("$fixture root must open $side anchor=$anchorBounds $rootGeometry",
                            if (expectAbove) rootBounds.bottom <= anchorBounds.top
                            else rootBounds.top >= anchorBounds.bottom)
                    }
                    repeat(4) { cycle ->
                        val step = "$fixture cycle=${cycle + 1}"
                        scenario.onActivity {
                            layouts = 0
                            assertTrue(popup.contentView.findViewById<View>(submenuItem).performClick())
                        }
                        await(scenario) { !popup.isTransitioning }
                        scenario.onActivity {
                            val surface = popup.contentView
                            val expanded = bounds(surface)
                            assertNull("$step outgoing root", surface.findViewById<View>(submenuItem))
                            val leafRow = requireNotNull(surface.findViewById<View>(leaf)) { "$step missing submenu leaf" }
                            assertTrue("$step submenu must scroll", (leafRow.parent.parent as ScrollView).canScrollVertically(1))
                            assertTrue("$step submenu height", expanded.height() > rootBounds.height())
                            assertTrue("$step push layouts=$layouts", layouts <= 2)
                            val placement = "$step root[$rootGeometry] push[${geometry(popup)}]"
                            if (expectAbove) assertEquals(placement, rootBounds.bottom, expanded.bottom)
                            else assertEquals(placement, rootBounds.top, expanded.top)
                            layouts = 0
                            assertTrue(surface.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE)))
                        }
                        await(scenario) { !popup.isTransitioning }
                        scenario.onActivity {
                            assertNull("$step outgoing leaf", popup.contentView.findViewById<View>(leaf))
                            assertNotNull("$step restored root", popup.contentView.findViewById<View>(submenuItem))
                            assertEquals("$step root[$rootGeometry] pop[${geometry(popup)}]",
                                rootBounds, bounds(popup.contentView))
                            assertTrue("$step pop layouts=$layouts", layouts <= 2)
                            assertTrue(popup.isShowing)
                            assertEquals(0, selected)
                        }
                    }
                } finally {
                    scenario.onActivity { popup.cancelImmediately() }
                }
            }
        }
    }

    @Test fun nestedBackRebuildsTheImmediateParentFromLiveMenuState() {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            lateinit var popup: FlMenuPopup
            lateinit var checkable: android.view.MenuItem
            val parent = 1200
            val child = 1201
            val toggle = 1202
            val leaf = 1203
            scenario.onActivity { host ->
                val anchor = host.findViewById<View>(io.nekohasekai.sagernet.R.id.toolbar)
                val menu = PopupMenu(host, anchor).menu
                val sub = menu.addSubMenu(0, parent, 0, "Parent")
                checkable = sub.add(0, toggle, 0, "Current setting").apply { isCheckable = true }
                sub.addSubMenu(0, child, 0, "Nested").add(0, leaf, 0, "Current action")
                popup = FlMenu.showNavigation(anchor, menu) { false }
            }
            try {
                await(scenario) { popup.contentView.isLaidOut }
                scenario.onActivity { popup.contentView.findViewById<View>(parent).performClick() }
                await(scenario) { !popup.isTransitioning && popup.contentView.findViewById<View>(child) != null }
                scenario.onActivity { popup.contentView.findViewById<View>(child).performClick() }
                await(scenario) { !popup.isTransitioning && popup.contentView.findViewById<View>(leaf) != null }
                scenario.onActivity {
                    checkable.isChecked = true
                    popup.contentView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE))
                }
                await(scenario) { !popup.isTransitioning && popup.contentView.findViewById<View>(toggle) != null }
                scenario.onActivity {
                    assertTrue(popup.contentView.findViewById<View>(toggle).isSelected)
                    assertNull(popup.contentView.findViewById<View>(parent))
                }
            } finally {
                scenario.onActivity { popup.cancelImmediately() }
            }
        }
    }

    private fun bounds(view: View): Rect {
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        return Rect(location[0], location[1], location[0] + view.width, location[1] + view.height)
    }

    private fun geometry(popup: FlMenuPopup): String {
        val surface = popup.contentView
        val decor = surface.rootView
        val request = decor.layoutParams as WindowManager.LayoutParams
        return "surface=${bounds(surface)} decor=${bounds(decor)} " +
            "request=(${request.x},${request.y}) ${request.width}x${request.height} gravity=${request.gravity}"
    }

    private fun await(scenario: ActivityScenario<StunActivity>, predicate: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5000
        do {
            var ready = false
            scenario.onActivity { ready = predicate() }
            if (ready) return
            SystemClock.sleep(16)
        } while (SystemClock.uptimeMillis() < deadline)
        error("Popup did not reach its expected page")
    }
}
