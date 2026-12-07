package io.nekohasekai.sagernet.ui

import android.animation.ValueAnimator
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.animation.doOnEnd
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import io.nekohasekai.sagernet.widget.GroupPillTabLayout
import kotlin.math.abs
import kotlin.math.roundToInt

/** Finger drags stay live in ViewPager2; explicit selections animate only its card viewport. */
internal class GroupPageTransition(
    private val pager: ViewPager2,
    private val tabs: GroupPillTabLayout,
    private val ids: () -> List<Long>,
    private val onSettled: (Int) -> Unit,
    private val ignoreAutomaticCallbacks: () -> Boolean,
    private val onDragStarted: () -> Unit = {},
    private val preparePage: (Long, Boolean) -> Unit,
    private val onPageJumped: (Long) -> Unit = {},
    private val isPageReady: (Long) -> Boolean,
    private val releaseColdTail: (Long) -> Unit,
    private val onThumbVisibilityChanged: () -> Unit = {},
) : ViewPager2.OnPageChangeCallback() {
    private class Visit(val id: Long, val fromId: Long, val from: Int, val to: Int) {
        var cardsDone = false
        var pillDone = false
    }

    private val pages = pager.getChildAt(0) as RecyclerView
    private var desired: Long? = null
    private var visit: Visit? = null
    private var animator: ValueAnimator? = null
    private var pillAnimator: ValueAnimator? = null
    private var frameGate: NavigationFrameGate? = null
    private var visualState: UiPageMotion.ViewState? = null
    private var closed = false
    private var settledPosition = -1
    private var restoreInput = true
    internal val isActive get() = visit != null

    // Coalesce requests from the same frame and hold only the last stable ID during a visit.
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
        val groups = ids()
        val target = groups.indexOf(id)
        if (target < 0) return
        val origin = pager.currentItem
        val originId = groups.getOrNull(origin) ?: return
        if (target == origin) {
            settle(target)
            return
        }
        val next = Visit(id, originId, origin, target)
        visit = next
        onThumbVisibilityChanged()
        tabs.manualCentering = true
        restoreInput = pager.isUserInputEnabled
        pager.isUserInputEnabled = false
        preparePage(id, abs(target - origin) > 1)

        val duration = pager.context.pageTransitionDurationMs().toLong()
        if (!pager.isLaidOut || !pager.isShown) {
            pager.setCurrentItem(target, false)
            finishVisit()
        } else if (duration == 0L) {
            jump(next, 0L)
        } else {
            visualState = UiPageMotion.ViewState(pages)
            animatePill(next, duration.coerceAtLeast(PILL_DURATION_MS))
            val exitDuration = duration / 2
            animate(exitDuration, enter = false, next) { jump(next, duration - exitDuration) }
        }
    }

    private fun jump(next: Visit, enterDuration: Long) {
        if (!ownsPage(next, next.fromId, next.from) || ids().getOrNull(next.to) != next.id) {
            finishVisit()
            return
        }
        // No smooth scroll (including ViewPager2's distant pre-positioning) for a tap.
        // INVISIBLE still allows the pager and nested RecyclerView to lay out and bind.
        pages.visibility = View.INVISIBLE
        pager.setCurrentItem(next.to, false)
        if (visit !== next) return
        onPageJumped(next.id)
        awaitPage(next, next.id, next.to, { isPageReady(next.id) }, onReady = {
            if (enterDuration == 0L) {
                finishVisit()
            } else {
                visualState?.apply(pages, enter = true, fraction = 0f)
                pages.visibility = View.VISIBLE
                animate(enterDuration, enter = true, next) {
                    next.cardsDone = true
                    if (next.pillDone) finishVisit()
                }
            }
        }, onAborted = {
            // A failed load must not flash an unbound target (or leave the viewport hidden).
            // Restore the source while still hidden and wait for its layout before showing it.
            if (ownsPage(next, next.id, next.to) && ids().getOrNull(next.from) == next.fromId) {
                pager.setCurrentItem(next.from, false)
                if (visit === next) awaitPage(next, next.fromId, next.from, { true }, ::finishVisit, ::finishVisit)
            } else finishVisit()
        })
    }

    private fun animate(duration: Long, enter: Boolean, pending: Visit, end: () -> Unit) {
        val motion = ValueAnimator.ofFloat(0f, 1f)
        animator = motion
        motion.duration = duration
        motion.interpolator = LinearInterpolator()
        motion.addUpdateListener { visualState?.apply(pages, enter, it.animatedFraction) }
        motion.doOnEnd {
            if (visit === pending && animator === motion) {
                animator = null
                end()
            }
        }
        motion.start()
    }

    private fun animatePill(pending: Visit, duration: Long) {
        val start = tabs.scrollX
        val distance = tabs.selectionScrollX(pending.to) - start
        tabs.beginPageSelection(pending.from, pending.to)
        val motion = ValueAnimator.ofFloat(0f, 1f)
        pillAnimator = motion
        motion.duration = duration
        motion.interpolator = LinearInterpolator()
        motion.addUpdateListener {
            val progress = UiPageMotion.progress(it.animatedFraction)
            tabs.scrollTo(start + (distance * progress).roundToInt(), 0)
            tabs.renderPageSelection(progress)
        }
        motion.doOnEnd {
            if (visit === pending && pillAnimator === motion) {
                pillAnimator = null
                pending.pillDone = true
                if (pending.cardsDone) finishVisit()
            }
        }
        motion.start()
    }

    private fun ownsPage(pending: Visit, id: Long, position: Int): Boolean =
        visit === pending && pager.isShown && !ignoreAutomaticCallbacks() &&
            pager.currentItem == position && ids().getOrNull(position) == id

    private fun awaitPage(
        pending: Visit, id: Long, position: Int, ready: () -> Boolean,
        onReady: () -> Unit, onAborted: () -> Unit,
    ) {
        val gate = NavigationFrameGate(pager,
            isValid = { ownsPage(pending, id, position) },
            isReady = { isAligned(position) && ready() },
            onReady = {
                frameGate = null
                onReady()
            },
            onAborted = {
                frameGate = null
                if (visit === pending) onAborted()
            },
        )
        frameGate = gate
        gate.await()
    }

    private fun isAligned(position: Int): Boolean {
        if (pager.isLayoutRequested || pages.isLayoutRequested || pages.hasPendingAdapterUpdates() ||
            pager.scrollState != ViewPager2.SCROLL_STATE_IDLE) return false
        val layout = pages.layoutManager ?: return false
        val page = layout.findViewByPosition(position) ?: return false
        // currentItem/onPageSelected are updated *before* ViewPager2 lays out the new page.
        return page.isLaidOut && !page.isLayoutRequested && page.width > 0 &&
            layout.getDecoratedLeft(page) == pages.paddingLeft
    }

    private fun finishVisit() {
        clearVisit()
        if (!closed && !ignoreAutomaticCallbacks()) settle(pager.currentItem)
        onThumbVisibilityChanged()
        if (desired != null) postRequest()
    }

    private fun clearVisit() {
        val previous = visit ?: return
        visit = null
        frameGate?.cancel()
        frameGate = null
        animator?.cancel()
        animator = null
        pillAnimator?.cancel()
        pillAnimator = null
        tabs.settleSelection(pager.currentItem)
        visualState?.restore(pages)
        visualState = null
        pages.visibility = View.VISIBLE
        releaseColdTail(previous.id)
        pager.isUserInputEnabled = restoreInput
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
        if (closed || visit != null || ignoreAutomaticCallbacks()) return
        val start = tabs.selectionScrollX(position)
        val end = tabs.selectionScrollX(position + 1)
        tabs.scrollTo((start + (end - start) * offset).roundToInt(), 0)
        tabs.followSwipe(position, offset, stretch = true)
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
        if (closed || visit != null) return
        if (state != ViewPager2.SCROLL_STATE_IDLE) onThumbVisibilityChanged()
        if (state == ViewPager2.SCROLL_STATE_DRAGGING) onDragStarted()
        if (state == ViewPager2.SCROLL_STATE_IDLE) finishVisit()
    }

    fun close() {
        closed = true
        pager.removeCallbacks(dispatchRequest)
        desired = null
        clearVisit()
        onThumbVisibilityChanged()
    }

    private companion object {
        // The pre-ViewPager scroll used FastOutSlowIn over 400 ms. Give the
        // capsule a little more time without changing the configured card timing.
        const val PILL_DURATION_MS = 425L
    }
}
