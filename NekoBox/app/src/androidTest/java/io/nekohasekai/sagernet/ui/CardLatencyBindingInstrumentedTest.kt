package io.nekohasekai.sagernet.ui

import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.nekohasekai.sagernet.widget.LatencySpinnerView
import io.nekohasekai.sagernet.widget.LatencyTestStrip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class CardLatencyBindingInstrumentedTest {
    @Test fun progressAndRemainingCardRotateWithoutRequestingLayout() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var host: FrameLayout
            lateinit var strip: LatencyTestStrip
            lateinit var first: TextView
            lateinit var second: TextView
            lateinit var firstBinding: CardLatencyBinding
            lateinit var secondBinding: CardLatencyBinding
            lateinit var secondSpinner: LatencySpinnerView
            lateinit var stripSpinner: LatencySpinnerView
            scenario.onActivity { activity ->
                host = FrameLayout(activity)
                activity.findViewById<FrameLayout>(android.R.id.content).addView(host)
                fun addCard(top: Int): TextView {
                    val slot = FrameLayout(activity)
                    host.addView(slot, FrameLayout.LayoutParams(180, 80).apply { topMargin = top })
                    return TextView(activity).apply {
                        text = "42 ms"
                        slot.addView(this)
                    }
                }
                strip = LatencyTestStrip(activity)
                host.addView(strip, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 110))
                strip.updateRunning(0, 42, 0)
                stripSpinner = strip.getChildAt(0) as LatencySpinnerView
                first = addCard(140)
                second = addCard(240)
                firstBinding = CardLatencyBinding(first)
                secondBinding = CardLatencyBinding(second)
                firstBinding.showPending(Color.GRAY)
                secondBinding.showPending(Color.GRAY)
                secondSpinner = (second.parent as FrameLayout).getChildAt(1) as LatencySpinnerView
                assertEquals(View.INVISIBLE, first.visibility)
                assertEquals(View.VISIBLE, secondSpinner.visibility)
                assertEquals(42, strip.displayedTotal)
                assertEquals(0, strip.displayedDone)
            }
            val firstRotations = afterFrames(scenario) { stripSpinner.rotation to secondSpinner.rotation }
            val waitingRotations = afterFrames(scenario) { stripSpinner.rotation to secondSpinner.rotation }
            assertNotEquals(firstRotations.first, waitingRotations.first)
            assertNotEquals(firstRotations.second, waitingRotations.second)
            scenario.onActivity {
                assertFalse(strip.isLayoutRequested)
                strip.updateRunning(1, 42, 0)
                assertFalse(strip.isLayoutRequested)
                first.text = "23 ms"
                firstBinding.showResult()
                assertEquals("23 ms", first.text.toString())
                assertEquals(1f, first.alpha, 0f)
                assertEquals(View.INVISIBLE, (first.parent as FrameLayout).getChildAt(1).visibility)
                assertEquals(View.INVISIBLE, second.visibility)
                assertEquals(1, strip.displayedDone)
            }
            val nextRotations = afterFrames(scenario) { stripSpinner.rotation to secondSpinner.rotation }
            assertNotEquals(waitingRotations.first, nextRotations.first)
            assertNotEquals(waitingRotations.second, nextRotations.second)
            scenario.onActivity {
                strip.showResult(1, 0, interrupted = true)
                secondBinding.reset()
                assertEquals(View.INVISIBLE, stripSpinner.visibility)
                assertEquals(View.INVISIBLE, secondSpinner.visibility)
                assertEquals(View.VISIBLE, second.visibility)
                (host.parent as FrameLayout).removeView(host)
            }
            val stopped = afterFrames(scenario) { stripSpinner.rotation to secondSpinner.rotation }
            assertEquals(stopped, afterFrames(scenario) { stripSpinner.rotation to secondSpinner.rotation })
        }
    }

    private fun <T : Any> afterFrames(scenario: ActivityScenario<MainActivity>, block: () -> T): T {
        val latch = CountDownLatch(1)
        var value: T? = null
        scenario.onActivity {
            val clock = android.view.Choreographer.getInstance()
            clock.postFrameCallback { clock.postFrameCallback { clock.postFrameCallback {
                value = block()
                latch.countDown()
            } } }
        }
        assertTrue(latch.await(3, TimeUnit.SECONDS))
        return checkNotNull(value)
    }
}
