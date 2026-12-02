package io.nekohasekai.sagernet.ui

import android.content.res.Configuration
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.widget.VpnControlBar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VpnControlBarInstrumentedTest {
    @Test fun ratesKeepTheirColumnsAndStatusAlignsWithMilliseconds() = runOnMain { bar ->
        bar.renderState(BaseService.State.Connected)
        for (width in listOf(320, 360, 412, 600)) {
            var arrowX: Int? = null
            val arrowDown = bar.findViewById<View>(R.id.vpn_bar_down_arrow)
            val arrowUp = bar.findViewById<View>(R.id.vpn_bar_up_arrow)
            for ((bytes, unit) in listOf(null to "kB/s", 0L to "kB/s", 487200L to "kB/s",
                999949L to "kB/s", 1000000L to "MB/s", 19711600L to "MB/s", 60500000L to "MB/s",
                2500000000L to "GB/s", Long.MAX_VALUE to "EB/s")) {
                bar.renderSpeed(100L, bytes)
                bar.renderLatency(76)
                layout(bar, width)
                val downX = leftOf(arrowDown, bar)
                assertEquals(downX, leftOf(arrowUp, bar))
                arrowX?.let { assertEquals(it, downX) }
                arrowX = downX
                val row = arrowDown.parent as ViewGroup
                val value = row.getChildAt(1) as TextView
                val unitLabel = row.getChildAt(2) as TextView
                assertEquals(unit, unitLabel.text.toString())
                val columnGap = (4 * bar.resources.displayMetrics.density).roundToInt()
                assertEquals(columnGap, value.left - arrowDown.right)
                assertEquals(columnGap, unitLabel.left - value.right)
                assertEquals(0, row.left)
                val toggle = bar.findViewById<View>(R.id.vpn_bar_toggle)
                assertTrue(leftOf(row, bar) + row.width <= leftOf(toggle, bar))
                assertTrue("$width dp: ${value.text} ${unitLabel.text} must fit", listOf(value, unitLabel).all {
                    it.layout.lineCount == 1 && it.layout.getEllipsisCount(0) == 0 &&
                        it.paint.measureText(it.text.toString()) <= it.width + 1
                })
                val status = bar.findViewById<TextView>(R.id.vpn_bar_status)
                assertTrue(leftOf(status, bar) >= leftOf(toggle, bar) + toggle.width)
                val delay = bar.findViewById<TextView>(R.id.vpn_bar_delay)
                val statusEnd = leftOf(status, bar) + status.layout.getLineRight(0)
                val delayEnd = leftOf(delay, bar) + delay.layout.getLineRight(0)
                assertTrue("延迟单位与状态末字的右边缘应对齐", abs(statusEnd - delayEnd) <= 2)
            }
            val delay = bar.findViewById<TextView>(R.id.vpn_bar_delay)
            for (ms in listOf(1287, 28765, 76)) {
                bar.renderLatency(ms)
                layout(bar, width)
                assertEquals("$ms ms", delay.text.toString())
                assertEquals("$width dp: $ms ms must fit", 0, delay.layout.getEllipsisCount(0))
            }
        }
    }

    @Test fun panelOverlapsFullHeightFragmentHolder() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val root = LayoutInflater.from(activity).inflate(R.layout.layout_main, null) as ViewGroup
                val holder = root.findViewById<View>(R.id.fragment_holder)
                val bar = root.findViewById<VpnControlBar>(R.id.vpn_control_bar)
                val panel = bar.findViewById<View>(R.id.vpn_bar_readouts)
                val density = root.resources.displayMetrics.density
                val width = (600 * density).roundToInt()
                val height = (400 * density).roundToInt()
                root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, width, height)

                assertEquals(height, holder.height)
                assertEquals(holder.parent, bar.parent)
                assertEquals(height, bar.bottom)
                assertEquals((440 * density).roundToInt(), panel.width)
                assertTrue(bar.width < width)
                assertTrue(topOf(panel, root) < topOf(holder, root) + holder.height)
                assertNull(bar.background)
            }
        }
    }

    @Test fun statusAndSpeedTapTestLatencyWhileCenterOnlyToggles() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        var tests = 0
        var toggles = 0
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var bar: VpnControlBar
            scenario.onActivity { activity ->
                bar = VpnControlBar(activity)
                activity.findViewById<ViewGroup>(android.R.id.content).addView(bar)
                bar.onTest { tests++ }
                bar.onToggle { toggles++ }
                bar.renderState(BaseService.State.Connected)
                layout(bar, 360)
                assertNull(bar.findViewById<View>(R.id.vpn_bar_toggle).background)
            }
            for (id in listOf(R.id.vpn_bar_status, R.id.vpn_bar_up_arrow, R.id.vpn_bar_toggle)) {
                scenario.onActivity { tap(bar, bar.findViewById(id)) }
                instrumentation.waitForIdleSync()
            }
            scenario.onActivity {
                assertEquals(2, tests)
                assertEquals(1, toggles)
                bar.renderState(BaseService.State.Stopped)
                tap(bar, bar.findViewById(R.id.vpn_bar_up_arrow))
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity { assertEquals(2, tests) }
        }
    }

    private fun runOnMain(test: (VpnControlBar) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = instrumentation.targetContext
            val config = Configuration(context.resources.configuration).apply {
                setLocale(Locale.SIMPLIFIED_CHINESE)
                fontScale = 1f
            }
            test(VpnControlBar(context.createConfigurationContext(config)))
        }
    }

    private fun layout(bar: VpnControlBar, widthDp: Int) {
        val width = (widthDp * bar.resources.displayMetrics.density).roundToInt()
        bar.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), 0)
        bar.layout(0, 0, width, bar.measuredHeight)
    }

    private fun leftOf(child: View, root: View): Int =
        if (child === root) 0 else child.left + leftOf(child.parent as View, root)

    private fun topOf(child: View, root: View): Int =
        if (child === root) 0 else child.top + topOf(child.parent as View, root)

    private fun tap(bar: VpnControlBar, child: View) {
        val t = SystemClock.uptimeMillis()
        val x = leftOf(child, bar) + child.width / 2f
        val y = topOf(child, bar) + child.height / 2f
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            MotionEvent.obtain(t, t, action, x, y, 0).also { event ->
                bar.dispatchTouchEvent(event)
                event.recycle()
            }
        }
    }
}
