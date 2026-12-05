package io.nekohasekai.sagernet.ui

import android.content.res.Configuration
import android.view.View
import android.view.View.MeasureSpec
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class CardLayoutInstrumentedTest {
    @Test fun resetStatusFitsInDualColumnAndEllipsizesOnlyOnOverflow() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val row = activity.layoutInflater.inflate(R.layout.layout_profile, null)
                    .findViewById<View>(R.id.status_row)
                val status = row.findViewById<TextView>(R.id.profile_status)
                val protocol = row.findViewById<TextView>(R.id.profile_type)
                val locale = Configuration(activity.resources.configuration).apply { setLocale(Locale.SIMPLIFIED_CHINESE) }
                val reset = activity.createConfigurationContext(locale).getString(R.string.connection_test_reset)
                for (fontScale in listOf(1f, 1.3f)) {
                    status.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 14 * fontScale * row.resources.displayMetrics.density)
                    protocol.text = "XHTTP"
                    status.text = reset
                    row.layoutAtWidth(160)
                    assertEquals(0, status.layout.getEllipsisCount(0))
                    assertTrue(status.width >= status.paint.measureText(reset))
                    assertTrue(protocol.width > 0)

                    status.text = reset.repeat(12)
                    row.layoutAtWidth(160)
                    assertTrue(status.layout.getEllipsisCount(0) > 0)
                    assertTrue(protocol.width > 0)
                }
            }
        }
    }

    @Test fun groupCardRowsStayAlignedWithMissingDetailsAndDuringUpdate() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val row = activity.layoutInflater.inflate(R.layout.layout_group_item, null)
                val name = row.findViewById<TextView>(R.id.group_name)
                val traffic = row.findViewById<TextView>(R.id.group_traffic)
                val status = row.findViewById<TextView>(R.id.group_status)
                val update = row.findViewById<View>(R.id.group_update)
                val progress = row.findViewById<View>(R.id.subscription_update_progress)
                name.text = "Local"
                status.text = "30 profiles"
                row.findViewById<View>(R.id.edit).visibility = View.GONE
                update.visibility = View.INVISIBLE
                row.layoutAtWidth(320)
                val localHeight = row.height
                val localFooterTop = ((status.parent as View).parent as View).top

                name.text = "Subscription"
                status.text = "30 profiles | Updated 12-03"
                row.findViewById<View>(R.id.edit).visibility = View.VISIBLE
                traffic.text = "12.33 GB / 300 GB \u00b7 2026-12-31"
                traffic.visibility = View.VISIBLE
                update.visibility = View.VISIBLE
                row.layoutAtWidth(320)
                assertEquals(localHeight, row.height)
                assertEquals(1, traffic.lineCount)
                assertEquals(localFooterTop, ((status.parent as View).parent as View).top)
                assertEquals(traffic.bottom, localFooterTop)

                traffic.text = ""
                traffic.visibility = View.INVISIBLE
                row.layoutAtWidth(320)
                assertEquals(localHeight, row.height)
                update.visibility = View.INVISIBLE
                progress.visibility = View.VISIBLE
                row.layoutAtWidth(320)
                assertEquals(localHeight, row.height)
                assertEquals(localFooterTop, ((status.parent as View).parent as View).top)
            }
        }
    }

    @Test fun aboutCardsShareOneScrollOffsetWhileToolbarStaysFixed() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.displayFragmentWithId(R.id.nav_about)
                activity.supportFragmentManager.executePendingTransactions()
            }
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            var verified = false
            repeat(100) {
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    if (verified) return@onActivity
                    val scroll = activity.findViewById<NestedScrollView>(R.id.about_scroll) ?: return@onActivity
                    val list = scroll.findViewById<RecyclerView>(R.id.mal_recyclerview) ?: return@onActivity
                    if (list.childCount != 2 || scroll.height == 0) return@onActivity
                    val intro = scroll.findViewById<View>(R.id.title_card)
                    val toolbar = (scroll.parent as View).findViewById<View>(R.id.toolbar)
                    // Give the test the same scroll range even on a tall emulator viewport.
                    val content = scroll.getChildAt(0)
                    val viewport = minOf(scroll.height, content.height - 32)
                    scroll.layoutParams = (scroll.layoutParams as LinearLayout.LayoutParams).apply {
                        height = viewport
                        weight = 0f
                    }
                    scroll.measure(MeasureSpec.makeMeasureSpec(scroll.width, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(viewport, MeasureSpec.EXACTLY))
                    scroll.layout(scroll.left, scroll.top, scroll.right, scroll.top + viewport)
                    val cards = listOf(intro, list.getChildAt(0), list.getChildAt(1))
                    fun screenTop(view: View): Int = IntArray(2).also(view::getLocationInWindow)[1]
                    val toolbarTop = screenTop(toolbar)
                    val baseline = cards.map(::screenTop)
                    assertTrue(baseline[1] > baseline[0] + cards[0].height)
                    assertTrue(baseline[2] > baseline[1] + cards[1].height)
                    for (offset in listOf(4, 12, 32, 0)) {
                        scroll.scrollTo(0, offset)
                        assertEquals(offset, scroll.scrollY)
                        assertEquals(baseline.map { it - offset }, cards.map(::screenTop))
                        assertEquals(toolbarTop, screenTop(toolbar))
                    }
                    verified = true
                }
                if (verified) return
                android.os.SystemClock.sleep(25)
            }
            assertTrue("About cards never laid out", verified)
        }
    }

    @Test fun subscriptionLabelSwapKeepsBoundsAndExposesOnlyTheCurrentAction() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val card = activity.layoutInflater.inflate(R.layout.layout_group_item, null)
                val status = card.findViewById<TextView>(R.id.group_status)
                val date = card.findViewById<TextView>(R.id.group_subscription_date)
                val target = card.findViewById<android.view.ViewGroup>(R.id.group_subscription_action)
                val update = card.findViewById<TextView>(R.id.group_subscription_update)
                val cancel = card.findViewById<TextView>(R.id.group_subscription_cancel)
                val action = GroupSubscriptionAction(target, update, cancel)
                card.findViewById<View>(R.id.group_update).visibility = View.GONE
                status.text = "33 |"
                date.text = "\u00b712-05"
                date.visibility = View.VISIBLE
                fun bounds() = listOf(status.left, status.width, target.left, target.width, date.left, date.width)

                action.bind(GroupSubscriptionAction.Mode.UPDATE, animate = false)
                card.layoutAtWidth(320)
                val baseline = bounds()
                assertEquals(View.VISIBLE, update.visibility)
                assertEquals(GroupSubscriptionAction.Mode.UPDATE, action.takeClick(now = 1000))

                action.bind(GroupSubscriptionAction.Mode.CANCEL, animate = false)
                card.layoutAtWidth(320)
                assertEquals(View.INVISIBLE, update.visibility)
                assertEquals(View.VISIBLE, cancel.visibility)
                assertEquals(cancel.text, target.contentDescription)
                assertEquals(android.widget.Button::class.java.name, target.createAccessibilityNodeInfo().className)
                assertEquals(baseline, bounds())
                assertEquals(null, action.takeClick(now = 1100))
                assertEquals(GroupSubscriptionAction.Mode.CANCEL, action.takeClick(now = 1350))

                action.bind(GroupSubscriptionAction.Mode.CANCEL_DISABLED, animate = false)
                assertEquals(false, target.isEnabled)
                action.bind(GroupSubscriptionAction.Mode.UPDATE, animate = false)
                assertEquals(update.text, target.contentDescription)
            }
        }
    }
    private fun View.layoutAtWidth(dp: Int) {
        val px = (dp * resources.displayMetrics.density).roundToInt()
        measure(MeasureSpec.makeMeasureSpec(px, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        layout(0, 0, measuredWidth, measuredHeight)
    }
}
