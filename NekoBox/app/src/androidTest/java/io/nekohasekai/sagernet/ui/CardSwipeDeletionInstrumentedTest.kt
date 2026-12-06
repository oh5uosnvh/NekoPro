package io.nekohasekai.sagernet.ui

import android.Manifest.permission.POST_NOTIFICATIONS
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CardSwipeDeletionInstrumentedTest {
    @Test fun replacingAnUndoBarDoesNotCommitUntilTheLatestBarTimesOut() {
        val commits = java.util.concurrent.CopyOnWriteArrayList<Set<Long>>()
        val firstShown = java.util.concurrent.atomic.AtomicBoolean(false)
        launchPage(R.id.nav_group) { scenario ->
            lateinit var queue: PendingCardDeletion
            scenario.onActivity { host ->
                queue = PendingCardDeletion(
                    makeSnackbar = { count -> host.snackbar("Queued $count").addCallback(
                        object : com.google.android.material.snackbar.Snackbar.Callback() {
                            override fun onShown(bar: com.google.android.material.snackbar.Snackbar) {
                                if (count == 1) firstShown.set(true)
                            }
                        },
                    ) },
                    refresh = {}, commit = { ids -> commits.add(ids); ids }, rejected = {}, duration = 2_000,
                )
                queue.stage(10L)
            }
            await(scenario, "replace the first visible undo bar") {
                if (!firstShown.get()) return@await false
                assertTrue(queue.stage(20L))
                assertTrue(commits.isEmpty())
                true
            }
            await(scenario, "one commit after the new bar times out") { commits.isNotEmpty() }
            assertEquals(listOf(setOf(10L, 20L)), commits.toList())
        }
    }

    @Test fun protectedGroupReturnsAndConsecutiveGroupSwipesUndoTogether() {
        val groups = SagerDatabase.groupDao
        val profiles = SagerDatabase.proxyDao
        val previousGroup = DataStore.selectedGroup
        val previousNode = DataStore.selectedProxy
        val created = ArrayList<Long>()
        try {
            var order = groups.nextOrder() ?: 1L
            repeat(3) { index ->
                created += groups.createGroup(ProxyGroup(name = "Swipe fixture $index", userOrder = order++))
            }
            val protected = created.first()
            DataStore.selectedProxy = profiles.addProxy(ProxyEntity(groupId = protected).putBean(SOCKSBean().apply {
                initializeDefaultValues()
                serverAddress = "192.0.2.10"
                serverPort = 1080
            }))
            DataStore.selectedGroup = protected
            launchPage(R.id.nav_group) { scenario ->
                fun list(host: MainActivity) = host.supportFragmentManager.fragments.filterIsInstance<GroupFragment>()
                    .firstOrNull { it.view != null && !it.isHidden }?.view?.findViewById<RecyclerView>(R.id.group_list)
                val top = swipe(scenario, protected, ::list)
                await(scenario, "protected group snaps back") { host ->
                    val recycler = list(host) ?: return@await false
                    val card = holder(recycler, protected)?.itemView ?: return@await false
                    val message = host.findViewById<android.widget.TextView>(com.google.android.material.R.id.snackbar_text)
                    !recycler.hasPendingAdapterUpdates() && !recycler.isAnimating &&
                        card.translationX == 0f && card.top == top && card.isShown &&
                        message?.text?.toString() == host.getString(R.string.durable_delete_unavailable)
                }
                assertNotNull(groups.getById(protected))
                assertBatchUndo(scenario, created.drop(1), ::list) { groups.getById(it) != null }
            }
        } finally {
            DataStore.selectedProxy = previousNode
            DataStore.selectedGroup = previousGroup
            for (id in created) { profiles.deleteByGroup(id); groups.deleteById(id) }
        }
    }

    @Test fun consecutiveRouteSwipesLeaveDatabaseIntactAndUndoTogether() {
        val rules = SagerDatabase.rulesDao
        val created = ArrayList<Long>()
        try {
            var order = rules.nextOrder() ?: 1L
            repeat(2) { index ->
                created += rules.createRule(RuleEntity(name = "Swipe route $index", userOrder = order++))
            }
            launchPage(R.id.nav_route) { scenario ->
                assertBatchUndo(scenario, created, { host ->
                    host.supportFragmentManager.fragments.filterIsInstance<RouteFragment>()
                        .firstOrNull { it.view != null && !it.isHidden }?.view?.findViewById<RecyclerView>(R.id.route_list)
                }) { rules.getById(it) != null }
            }
        } finally {
            created.forEach { rules.deleteById(it) }
        }
    }

    private fun assertBatchUndo(scenario: ActivityScenario<MainActivity>, ids: List<Long>,
                                list: (MainActivity) -> RecyclerView?, inDatabase: (Long) -> Boolean) {
        for (id in ids) {
            swipe(scenario, id, list)
            await(scenario, "swipe is staged $id") { host -> list(host)?.let { position(it, id) < 0 } == true }
            assertTrue(ids.all(inDatabase))
        }
        await(scenario, "two-card undo is available") { host ->
            val message = host.findViewById<android.widget.TextView>(com.google.android.material.R.id.snackbar_text)
            val expected = host.resources.getQuantityString(R.plurals.removed, ids.size, ids.size)
            val undo = host.findViewById<View>(com.google.android.material.R.id.snackbar_action)
            message?.text?.toString() == expected && undo?.isShown == true && undo.performClick()
        }
        await(scenario, "all cards restored in original order") { host ->
            val recycler = list(host) ?: return@await false
            val positions = ids.map { position(recycler, it) }
            positions.all { it >= 0 } && positions.zipWithNext().all { (a, b) -> a < b }
        }
        assertTrue(ids.all(inDatabase))
    }

    private fun swipe(scenario: ActivityScenario<MainActivity>, id: Long, list: (MainActivity) -> RecyclerView?): Int {
        var top = 0
        await(scenario, "swipeable fixture $id") { host ->
            val recycler = list(host) ?: return@await false
            val position = position(recycler, id)
            if (position < 0 || host.pageSlideTransition.isRunning || recycler.hasPendingAdapterUpdates() ||
                recycler.isLayoutRequested || recycler.scrollState != RecyclerView.SCROLL_STATE_IDLE) return@await false
            val card = holder(recycler, id)?.itemView
            val height = recycler.height
            if (card == null || card.bottom > height || card.top < recycler.paddingTop) {
                (recycler.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(position, 0)
                return@await false
            }
            if (!card.isShown || card.width < 48 || recycler.isAnimating) return@await false
            top = card.top
            val y = (card.top + card.bottom) / 2f
            val rtl = recycler.layoutDirection == View.LAYOUT_DIRECTION_RTL
            val start = card.left + card.width * if (rtl) .25f else .75f
            val distance = recycler.width * if (rtl) .75f else -.75f
            val down = SystemClock.uptimeMillis() - 180L
            for (step in 0..9) {
                val action = when (step) { 0 -> MotionEvent.ACTION_DOWN; 9 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
                val x = start + distance * step / 9f
                MotionEvent.obtain(down, down + step * 20L, action, x, y, 0).also {
                    try { recycler.dispatchTouchEvent(it) } finally { it.recycle() }
                }
            }
            true
        }
        return top
    }

    private fun position(list: RecyclerView, id: Long): Int {
        val adapter = list.adapter ?: return -1
        return (0 until adapter.itemCount).firstOrNull { adapter.getItemId(it) == id } ?: -1
    }

    private fun holder(list: RecyclerView, id: Long): RecyclerView.ViewHolder? =
        list.findViewHolderForAdapterPosition(position(list, id))

    private fun launchPage(id: Int, block: (ActivityScenario<MainActivity>) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, POST_NOTIFICATIONS)
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.displayFragmentWithId(id) }
            block(scenario)
        }
    }

    private fun await(scenario: ActivityScenario<MainActivity>, description: String, ready: (MainActivity) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 8_000L
        do {
            var match = false
            val failure = java.util.concurrent.atomic.AtomicReference<Throwable>()
            scenario.onActivity { host ->
                try { match = ready(host) } catch (error: Throwable) { failure.set(error) }
            }
            failure.get()?.let { throw it }
            if (match) return
            SystemClock.sleep(20)
        } while (SystemClock.uptimeMillis() < deadline)
        fail("Timed out: $description")
    }
}
