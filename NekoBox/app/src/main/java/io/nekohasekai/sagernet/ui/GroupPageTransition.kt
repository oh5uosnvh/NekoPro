package io.nekohasekai.sagernet.ui

import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import io.nekohasekai.sagernet.widget.GroupPillTabLayout
import kotlin.math.abs
import kotlin.math.roundToInt

/** Live ViewPager2 pages own the slide; the strip follows the same scroll offsets. */
internal class GroupPageTransition(
    private val pager: ViewPager2,
    private val tabs: GroupPillTabLayout,
    private val ids: () -> List<Long>,
    private val onSettled: (Int) -> Unit,
    private val ignoreAutomaticCallbacks: () -> Boolean,
    private val onDragStarted: () -> Unit = {},
    private val preparePage: (Long, Boolean) -> Unit,
    private val isPageReady: (Long) -> Boolean,
    private val releaseColdTail: (Long) -> Unit,
    private val onThumbVisibilityChanged: () -> Unit = {},
) : ViewPager2.OnPageChangeCallback() {
    private data class Visit(val id: Long, val from: Int, val to: Int, val startScroll: Int)

    private var desired: Long? = null
    private var visit: Visit? = null
    private var waiting: Runnable? = null
    private var closed = false
    private var settledPosition = -1
    private var restoreInput: Boolean? = null
    internal val isActive get() = visit != null

    // Coalesce taps from the same frame and hold only the last stable ID during a slide.
    private val dispatchRequest = Runnable {
        if (!closed && !ignoreAutomaticCallbacks() && visit == null &&
            pager.scrollState == ViewPager2.SCROLL_STATE_IDLE) {
            desired?.let(::beginClick)
        }
    }

    fun request(groupId: Long) {
        if (closed || ignoreAutomaticCallbacks()) return
        desired = groupId
        postRequest()
    }

    fun requestAfterPageSlide(groupId: Long) {
        if (closed || ignoreAutomaticCallbacks()) return
        desired = groupId
        pager.removeCallbacks(dispatchRequest)
        dispatchRequest.run()
    }

    private fun postRequest() {
        pager.removeCallbacks(dispatchRequest)
        pager.postOnAnimation(dispatchRequest)
    }

    private fun beginClick(id: Long) {
        desired = null
        val target = ids().indexOf(id)
        if (target < 0) return
        val origin = pager.currentItem
        if (target == origin) {
            settle(target)
            return
        }
        val next = Visit(id, origin, target, tabs.scrollX)
        visit = next
        onThumbVisibilityChanged()
        tabs.manualCentering = true
        restoreInput = pager.isUserInputEnabled
        pager.isUserInputEnabled = false
        val distant = abs(target - origin) > 1
        preparePage(id, distant)
        val animate = pager.isLaidOut && pager.isShown && pager.context.pageMotionEnabled()
        if (animate && !distant && !isPageReady(id)) {
            // A neighboring page is already mounted and can warm its rows while the
            // current one remains interactive outside the pager. Don't wait for a
            // distant page here: ViewPager2 can't load its list until it mounts it.
            startWhenReady(next, android.os.SystemClock.uptimeMillis() + NEIGHBOR_WAIT_MS)
        } else start(next, animate)
    }

    private fun startWhenReady(pending: Visit, deadline: Long) {
        waiting = null
        if (closed || visit !== pending) return
        if (desired != null) {
            clearVisit()
            onThumbVisibilityChanged()
            postRequest()
        } else if (isPageReady(pending.id) || android.os.SystemClock.uptimeMillis() >= deadline) {
            start(pending, pager.isShown && pager.context.pageMotionEnabled())
        } else {
            waiting = Runnable { startWhenReady(pending, deadline) }.also {
                pager.postDelayed(it, READY_POLL_MS)
            }
        }
    }

    private fun start(next: Visit, animate: Boolean) {
        if (ids().getOrNull(next.to) != next.id || ignoreAutomaticCallbacks()) {
            clearVisit()
            onThumbVisibilityChanged()
            return
        }
        tabs.beginPageSelection(next.from, next.to)
        pager.setCurrentItem(next.to, animate)
        if (!animate) finishVisit()
    }

    private fun finishVisit() {
        clearVisit()
        if (!ignoreAutomaticCallbacks()) settle(pager.currentItem)
        onThumbVisibilityChanged()
        if (desired != null) postRequest()
    }

    private fun clearVisit() {
        waiting?.let(pager::removeCallbacks)
        waiting = null
        val previous = visit
        visit = null
        previous?.let { releaseColdTail(it.id) }
        restoreInput?.let { pager.isUserInputEnabled = it }
        restoreInput = null
        tabs.manualCentering = false
    }

    private fun settle(position: Int) {
        val tab = tabs.getTabAt(position) ?: return
        if (!tab.isSelected) tabs.selectTab(tab, false)
        tabs.scrollTo(tabs.selectionScrollX(position), 0)
        for (index in 0 until tabs.tabCount) tabs.getTabAt(index)?.view?.isSelected = index == position
        tabs.settleSelection(position)
        if (settledPosition != position) {
            settledPosition = position
            onSettled(position)
        }
    }

    override fun onPageScrolled(position: Int, offset: Float, pixels: Int) {
        if (closed || ignoreAutomaticCallbacks()) return
        val pending = visit
        if (pending != null) {
            // Keep one capsule moving straight between the two tapped tabs, even
            // when ViewPager2 prepositions near a non-adjacent destination.
            val progress = ((position + offset - pending.from) / (pending.to - pending.from)).coerceIn(0f, 1f)
            val end = tabs.selectionScrollX(pending.to)
            tabs.scrollTo((pending.startScroll + (end - pending.startScroll) * progress).roundToInt(), 0)
            tabs.renderPageSelection(progress)
        } else {
            val start = tabs.selectionScrollX(position)
            val end = tabs.selectionScrollX(position + 1)
            tabs.scrollTo((start + (end - start) * offset).roundToInt(), 0)
            tabs.followSwipe(position, offset, stretch = true)
        }
    }

    override fun onPageSelected(position: Int) {
        if (!closed && visit == null && !ignoreAutomaticCallbacks() && position == pager.currentItem &&
            pager.scrollState == ViewPager2.SCROLL_STATE_IDLE
        ) {
            settle(position)
            onThumbVisibilityChanged()
        }
    }

    override fun onPageScrollStateChanged(state: Int) {
        if (closed) return
        if (state != ViewPager2.SCROLL_STATE_IDLE) onThumbVisibilityChanged()
        if (state == ViewPager2.SCROLL_STATE_DRAGGING && visit == null) onDragStarted()
        if (state == ViewPager2.SCROLL_STATE_IDLE && waiting == null) finishVisit()
    }

    fun close() {
        closed = true
        pager.removeCallbacks(dispatchRequest)
        desired = null
        if (visit != null && pager.scrollState == ViewPager2.SCROLL_STATE_SETTLING) {
            (pager.getChildAt(0) as RecyclerView).stopScroll()
            pager.setCurrentItem(pager.currentItem, false)
        }
        clearVisit()
    }

    private companion object {
        const val NEIGHBOR_WAIT_MS = 250L
        const val READY_POLL_MS = 16L
    }
}
