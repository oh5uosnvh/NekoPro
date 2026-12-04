package io.nekohasekai.sagernet.widget

import android.animation.ValueAnimator
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.doOnPreDraw
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.ui.StunActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 26)
class NodeFeedbackMotionInstrumentedTest {
    @Test fun addressHeightFinishesBeforeFadeAndPrivacyClearsImmediately() = withMotion {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            lateinit var motion: NodeAddressMotion
            lateinit var row: FrameLayout
            lateinit var label: TextView
            var middleHeight = false
            var fadedAtFullHeight = false
            val done = CountDownLatch(1)
            val laidOut = CountDownLatch(1)
            scenario.onActivity { activity ->
                val host = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                row = FrameLayout(activity)
                label = TextView(activity)
                row.addView(label, FrameLayout.LayoutParams(-1, -1))
                host.addView(row, LinearLayout.LayoutParams(-1, 80))
                motion = NodeAddressMotion(row, label)
                motion.bind(null, animate = false)
                activity.setContentView(host)
                host.doOnPreDraw { laidOut.countDown() }
            }
            assertTrue(laidOut.await(4, TimeUnit.SECONDS))
            scenario.onActivity {
                motion.bind("example.invalid:443", animate = true)
                assertEquals(0, row.layoutParams.height)
                assertEquals(0f, label.alpha, 0f)
                fun observe(frame: Long) {
                    if (row.layoutParams.height in 1..79 && label.alpha == 0f) middleHeight = true
                    if (row.layoutParams.height == 80 && label.alpha in .01f.. .99f) fadedAtFullHeight = true
                    if (label.alpha == 1f && frame > 0L) done.countDown()
                    else Choreographer.getInstance().postFrameCallback(::observe)
                }
                Choreographer.getInstance().postFrameCallback(::observe)
            }
            assertTrue(done.await(4, TimeUnit.SECONDS))
            scenario.onActivity {
                assertTrue(middleHeight && fadedAtFullHeight)
                assertEquals("example.invalid:443", label.text.toString())
                motion.bind(null, animate = true)
                assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, label.importantForAccessibility)
                motion.bind(null, animate = false)
                assertEquals("", label.text.toString())
                assertEquals(View.GONE, row.visibility)
                assertEquals(80, row.layoutParams.height)
            }
        }
    }

    @Test fun contentIsCurrentImmediatelyAndDetachClearsVisualSwap() = withMotion {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            lateinit var root: FrameLayout
            lateinit var label: TextView
            lateinit var host: FrameLayout
            val laidOut = CountDownLatch(1)
            scenario.onActivity { activity ->
                root = FrameLayout(activity)
                host = FrameLayout(activity)
                label = TextView(activity).apply { text = "old" }
                host.addView(label, FrameLayout.LayoutParams(-2, -2))
                root.addView(host, FrameLayout.LayoutParams(180, 44))
                activity.setContentView(root)
                label.doOnPreDraw { laidOut.countDown() }
            }
            assertTrue(laidOut.await(4, TimeUnit.SECONDS))
            scenario.onActivity {
                val swap = ContentSwap(host)
                swap.change(label, label) { label.text = "new" }
                assertEquals("new", label.text.toString())
                assertEquals(0f, label.alpha, 0f)
                swap.change(label, label) { label.text = "latest" }
                assertEquals("latest", label.text.toString())
                root.removeView(host)
                assertEquals(1f, label.alpha, 0f)
                assertEquals(1f, label.scaleX, 0f)
            }
        }
    }

    @Test fun newColumnsUseEntranceAlphaOnTheirFirstFrameAndNeighboursAnimate() = withMotion {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            lateinit var list: ConfigurationNodeList
            val adapter = Cards()
            val laidOut = CountDownLatch(1)
            val changed = CountDownLatch(1)
            val removal = CountDownLatch(1)
            val insertion = CountDownLatch(1)
            var firstAlpha = 1f
            var left = -1
            var removedMoved = false
            var insertedMoved = false
            scenario.onActivity { activity ->
                list = ConfigurationNodeList(activity).apply {
                    layoutManager = LinearLayoutManager(activity)
                    itemAnimator = NodeCardAnimator()
                    this.adapter = adapter
                }
                activity.setContentView(list)
                list.doOnPreDraw { laidOut.countDown() }
            }
            assertTrue(laidOut.await(4, TimeUnit.SECONDS))
            scenario.onActivity {
                list.revealLayoutChange()
                list.layoutManager = GridLayoutManager(list.context, 2)
                list.doOnPreDraw {
                    firstAlpha = list.alpha
                    left = list.findViewHolderForItemId(2)!!.itemView.left
                    changed.countDown()
                }
            }
            assertTrue(changed.await(4, TimeUnit.SECONDS))
            assertTrue(firstAlpha < 1f && firstAlpha > 0f && left > 0)
            scenario.onActivity {
                adapter.ids.removeAt(0)
                adapter.notifyItemRemoved(0)
                list.doOnPreDraw {
                    val next = list.findViewHolderForItemId(2)!!.itemView
                    removedMoved = list.itemAnimator?.isRunning == true && next.translationX > 0f
                    list.itemAnimator!!.isRunning { removal.countDown() }
                }
            }
            assertTrue(removal.await(4, TimeUnit.SECONDS))
            assertTrue(removedMoved)
            scenario.onActivity {
                adapter.ids.add(0, 1L)
                adapter.notifyItemInserted(0)
                list.doOnPreDraw {
                    val next = list.findViewHolderForItemId(2)!!.itemView
                    insertedMoved = list.itemAnimator?.isRunning == true && next.translationX < 0f
                    list.itemAnimator!!.isRunning { insertion.countDown() }
                }
            }
            assertTrue(insertion.await(4, TimeUnit.SECONDS))
            scenario.onActivity {
                assertTrue(insertedMoved)
                assertEquals(0f, list.findViewHolderForItemId(2)!!.itemView.translationX, 0f)
                assertEquals(1f, list.alpha, 0f)
            }
        }
    }

    private class Cards : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        val ids = (1L..16L).toMutableList()
        init { setHasStableIds(true) }
        override fun getItemCount() = ids.size
        override fun getItemId(position: Int) = ids[position]
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            object : RecyclerView.ViewHolder(View(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(-1, 80)
            }) {}
    }

    private fun withMotion(action: () -> Unit) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        fun settings(command: String): String =
            ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("settings $command"))
                .bufferedReader().use { it.readText().trim() }
        val previous = settings("get global animator_duration_scale").toFloatOrNull()
        try {
            settings("put global animator_duration_scale 1.0")
            val timeout = SystemClock.uptimeMillis() + 2000L
            while (!ValueAnimator.areAnimatorsEnabled() && SystemClock.uptimeMillis() < timeout) SystemClock.sleep(20L)
            assertTrue(ValueAnimator.areAnimatorsEnabled())
            action()
        } finally {
            if (previous == null) settings("delete global animator_duration_scale")
            else settings("put global animator_duration_scale $previous")
        }
    }
}
