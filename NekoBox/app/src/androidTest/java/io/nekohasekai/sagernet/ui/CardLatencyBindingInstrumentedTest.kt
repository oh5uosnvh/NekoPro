package io.nekohasekai.sagernet.ui

import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.widget.DottedLatencyDrawable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CardLatencyBindingInstrumentedTest {
    @Test fun pendingSlotAnimatesOnlyWhileVisibleAndResultStartsAtZeroAlpha() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var label: CardLatencyTextView
            scenario.onActivity { activity ->
                label = CardLatencyTextView(activity, null)
                label.setMinWidth(120)
                val root = activity.findViewById<FrameLayout>(android.R.id.content)
                root.addView(label, FrameLayout.LayoutParams(120, 48))
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity {
                val binding = label.latencyBinding
                binding.showPending(Color.GRAY)
                val spinner = label.compoundDrawablesRelative[2] as DottedLatencyDrawable
                assertTrue(spinner.isRunning)
                label.visibility = View.INVISIBLE
                assertFalse(spinner.isRunning)
                label.visibility = View.VISIBLE
                binding.attach()
                assertTrue(spinner.isRunning)

                label.text = "23 ms"
                binding.showResult(fade = true)
                assertFalse(spinner.isRunning)
                assertNull(label.compoundDrawablesRelative[2])
                assertEquals(0f, label.alpha, 0f)
                (label.parent as FrameLayout).removeView(label)
                assertEquals(1f, label.alpha, 0f)

                binding.reset()
                label.text = "42 ms"
                binding.showResult(fade = true)
                assertEquals("42 ms", label.text.toString())
                assertEquals(1f, label.alpha, 0f)
            }
        }
    }
}
