package io.nekohasekai.sagernet.widget

import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.ui.NodeCardOrder
import io.nekohasekai.sagernet.ui.StunActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NodeCardDragInstrumentedTest {
    @Test fun longPressMovesOnceAndCancelDoesNotCommitInEitherLayout() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            for (columns in listOf(1, 2)) {
                val cards = Cards()
                val saved = mutableListOf<List<Long>>()
                lateinit var list: ConfigurationNodeList
                lateinit var original: List<Long>
                var started = 0
                scenario.onActivity { host ->
                    list = ConfigurationNodeList(host).apply {
                        val motion = NodeCardAnimator()
                        itemAnimator = motion
                        layoutManager = if (columns == 1) LinearLayoutManager(host) else GridLayoutManager(host, 2)
                        adapter = cards
                        val drag = NodeCardDragCallback(motion, canStart = { true },
                            start = { started++; original = cards.ids.toList() }, move = cards::move,
                            finish = { cancelled ->
                                if (cancelled) {
                                    cards.ids = original.toMutableList()
                                    cards.notifyDataSetChanged()
                                } else saved.add(cards.ids.toList())
                            }, scroll = { _, _ -> 0 })
                        onDragCancelled = drag::cancelGesture
                        ItemTouchHelper(drag).attachToRecyclerView(this)
                    }
                    host.setContentView(list)
                }
                instrumentation.waitForIdleSync()
                val target = if (columns == 1) 2 else 1
                fun drag(cancel: Boolean) {
                    val down = SystemClock.uptimeMillis()
                    var fromX = 0f
                    var fromY = 0f
                    var toX = 0f
                    var toY = 0f
                    scenario.onActivity {
                        val from = checkNotNull(list.findViewHolderForAdapterPosition(0)).itemView
                        val to = checkNotNull(list.findViewHolderForAdapterPosition(target)).itemView
                        fromX = from.left + from.width / 2f
                        fromY = from.top + from.height / 2f
                        toX = to.left + to.width / 2f
                        toY = to.top + to.height / 2f
                        send(list, down, MotionEvent.ACTION_DOWN, fromX, fromY)
                    }
                    SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 100)
                    scenario.onActivity { send(list, down, MotionEvent.ACTION_MOVE, toX, toY) }
                    instrumentation.waitForIdleSync()
                    scenario.onActivity {
                        assertEquals(target, cards.ids.indexOf(original.first()))
                        send(list, down, if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, toX, toY)
                    }
                    instrumentation.waitForIdleSync()
                }
                drag(cancel = false)
                drag(cancel = true)
                scenario.onActivity {
                    assertEquals(2, started)
                    assertEquals(1, saved.size)
                    assertEquals(saved.single(), cards.ids)
                    assertEquals(target, cards.ids.indexOf(1L))
                }
            }
        }
    }

    private fun send(list: RecyclerView, down: Long, action: Int, x: Float, y: Float) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
        try { list.dispatchTouchEvent(event) } finally { event.recycle() }
    }

    private class Card(val label: TextView) : RecyclerView.ViewHolder(label)

    private class Cards : RecyclerView.Adapter<Card>() {
        var ids = (1L..8L).toMutableList()
        init { setHasStableIds(true) }
        override fun getItemId(position: Int) = ids[position]
        override fun getItemCount() = ids.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Card(TextView(parent.context).apply {
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 96)
        })
        override fun onBindViewHolder(holder: Card, position: Int) { holder.label.text = ids[position].toString() }
        fun move(from: Int, to: Int): Boolean {
            if (!NodeCardOrder.move(ids, from, to)) return false
            notifyItemMoved(from, to)
            return true
        }
    }
}
