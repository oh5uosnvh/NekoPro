package io.nekohasekai.sagernet.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.ProgressBar
import androidx.core.view.OneShotPreDrawListener
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import io.nekohasekai.sagernet.widget.GroupPillTabLayout
import kotlin.math.abs
import kotlin.math.roundToInt

/** One timeline for the cards, scrolling strip and the single selection capsule. */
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
) : ViewPager2.OnPageChangeCallback() {
    private var desired: Long? = null
    private var targetId: Long? = null
    private var preparedId: Long? = null
    private var origin = -1
    private var mounted = false
    private var motion: ValueAnimator? = null
    private var outgoing: OutgoingPageLayer? = null
    private var waitingIndicator: ProgressBar? = null
    private var restoreAccessibility: Int? = null
    private var loadDeadline = 0L
    private var loadingSince = 0L
    private var waiting: Runnable? = null
    private var firstDraw: OneShotPreDrawListener? = null
    private var closed = false
    private var settledPosition = -1
    private val clicking get() = targetId != null
    internal val isActive get() = clicking
    private val content get() = pager.getChildAt(0) as RecyclerView
    private val blockPagerTouches = object : RecyclerView.SimpleOnItemTouchListener() {
        override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent) = true
    }

    // Multiple taps delivered before the next display frame have no visible intermediate
    // state. Resolve just the last ID before attaching a cold page.
    private var requestPosted = false
    private val dispatchRequest = Runnable {
        requestPosted = false
        val id = desired
        if (closed || ignoreAutomaticCallbacks() || id == null || id !in ids()) {
            desired = null
        } else if (!clicking) {
            if (pager.scrollState == ViewPager2.SCROLL_STATE_IDLE) beginClick()
        } else if (id == targetId) desired = null
        else if (motion == null && mounted) mount(id)
    }

    fun request(groupId: Long) {
        if (closed || ignoreAutomaticCallbacks()) return
        desired = groupId
        if (!requestPosted) {
            requestPosted = true
            pager.postOnAnimation(dispatchRequest)
        }
    }

    fun requestAfterPageSlide(groupId: Long) {
        if (closed || ignoreAutomaticCallbacks()) return
        desired = groupId
        pager.removeCallbacks(dispatchRequest)
        dispatchRequest.run()
    }

    private fun beginClick() {
        val groupId = desired ?: return
        desired = null
        val target = ids().indexOf(groupId)
        if (target < 0) return
        origin = pager.currentItem
        if (target == origin) {
            settle(target)
            return
        }
        // Leave ViewPager2's own input enabled so its RecyclerView calls the touch listener.
        // Consume only pager touches; the tab strip can still retarget the pending visit.
        content.addOnItemTouchListener(blockPagerTouches)
        restoreAccessibility = content.importantForAccessibility
        content.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        tabs.manualCentering = true
        targetId = groupId
        // ViewPager2 recycles/repositions the old page upon setCurrentItem(false).
        if (UiPageMotion.enabled(pager.context)) outgoing = OutgoingPageLayer.capture(content)
        if (outgoing != null) UiPageMotion.apply(content, 0f)
        mount(groupId)
    }

    private fun mount(groupId: Long) {
        val target = ids().indexOf(groupId)
        if (target < 0) { finish(origin); return }
        desired = null
        preparedId?.takeIf { it != groupId }?.let(releaseColdTail)
        preparedId = groupId
        targetId = groupId
        clearWait()
        mounted = true
        if (loadingSince == 0L) loadingSince = SystemClock.uptimeMillis()
        preparePage(groupId, abs(target - origin) > 1)
        pager.setCurrentItem(target, false)
        loadDeadline = SystemClock.uptimeMillis() + FIRST_FRAME_TIMEOUT_MS
        // Check the first laid-out frame instead of holding a ready page for an exit phase.
        firstDraw = OneShotPreDrawListener.add(pager) {
            firstDraw = null
            waitForIncoming(groupId, target)
        }
        pager.postInvalidateOnAnimation()
    }

    private fun waitForIncoming(groupId: Long, target: Int) {
        waiting = null
        if (closed || targetId != groupId) return
        // The ready callback can run just before a newer tap's dispatch in this frame.
        if (requestPosted && desired != null && desired != groupId) {
            waiting = Runnable { waitForIncoming(groupId, target) }.also { pager.postOnAnimation(it) }
            return
        }
        if (!isPageReady(groupId) || tabs.isLayoutRequested || pager.currentItem != target) {
            if (SystemClock.uptimeMillis() >= loadDeadline) {
                if (pager.currentItem != origin) pager.setCurrentItem(origin, false)
                firstDraw = OneShotPreDrawListener.add(pager) {
                    firstDraw = null
                    reveal(origin)
                }
                pager.postInvalidateOnAnimation()
            } else {
                if (SystemClock.uptimeMillis() - loadingSince >= SHOW_LOADING_AFTER_MS) showLoading()
                // Keep showing the outgoing page while readiness is polled.
                waiting = Runnable { waitForIncoming(groupId, target) }.also {
                    pager.postDelayed(it, READY_POLL_MS)
                }
            }
            return
        }
        reveal(target)
    }

    private fun reveal(target: Int) {
        clearWait()
        hideLoading()
        val ghost = outgoing
        if (ghost == null || !UiPageMotion.enabled(pager.context)) {
            finish(target)
            return
        }
        val startScroll = tabs.scrollX
        val endScroll = tabs.selectionScrollX(target)
        tabs.beginPageSelection(origin, target)
        UiPageMotion.apply(content, 0f)
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = UiPageMotion.durationMs()
            interpolator = LinearInterpolator()
            addUpdateListener {
                val fraction = it.animatedFraction
                val progress = UiPageMotion.progress(fraction)
                UiPageMotion.apply(content, UiPageMotion.incomingAlpha(fraction), progress)
                ghost.render(1f - progress)
                tabs.scrollTo((startScroll + (endScroll - startScroll) * progress).roundToInt(), 0)
                tabs.renderPageSelection(progress)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (motion !== animation) return
                    motion = null
                    finish(target)
                }
            })
        }
        motion = animator
        animator.start()
    }

    private fun finish(target: Int) {
        clearMotion()
        if (pager.currentItem != target || pager.scrollState != ViewPager2.SCROLL_STATE_IDLE)
            pager.setCurrentItem(target, false)
        // Always finalize a requested transition, including a timeout back to the origin.
        settledPosition = -1
        targetId = null
        settle(target)
        if (!closed && desired != null && !ignoreAutomaticCallbacks()) beginClick()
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

    private fun clearMotion() {
        preparedId?.let(releaseColdTail)
        preparedId = null
        clearWait()
        motion?.let { it.removeAllListeners(); it.removeAllUpdateListeners(); it.cancel() }
        motion = null
        mounted = false
        loadingSince = 0L
        hideLoading()
        UiPageMotion.apply(content, 1f)
        outgoing?.remove()
        outgoing = null
        restoreAccessibility?.let {
            content.removeOnItemTouchListener(blockPagerTouches)
            content.importantForAccessibility = it
        }
        restoreAccessibility = null
        tabs.manualCentering = false
    }

    private fun clearWait() {
        waiting?.let(pager::removeCallbacks)
        waiting = null
        firstDraw?.removeListener()
        firstDraw = null
    }

    private fun showLoading() {
        if (waitingIndicator != null || !UiPageMotion.enabled(pager.context)) return
        val size = (36 * pager.resources.displayMetrics.density).roundToInt()
        val indicator = ProgressBar(pager.context, null, android.R.attr.progressBarStyleSmall)
        val spec = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)
        indicator.measure(spec, spec)
        val left = (pager.width - size) / 2
        val top = (pager.height - size) / 2
        indicator.layout(left, top, left + size, top + size)
        pager.overlay.add(indicator)
        waitingIndicator = indicator
    }

    private fun hideLoading() {
        waitingIndicator?.let { pager.overlay.remove(it) }
        waitingIndicator = null
    }

    override fun onPageScrolled(position: Int, offset: Float, pixels: Int) {
        if (closed || clicking || ignoreAutomaticCallbacks()) return
        val start = tabs.selectionScrollX(position)
        val end = tabs.selectionScrollX(position + 1)
        tabs.scrollTo((start + (end - start) * offset).roundToInt(), 0)
        tabs.followSwipe(position, offset, stretch = true)
    }

    override fun onPageSelected(position: Int) {
        if (!closed && !clicking && !ignoreAutomaticCallbacks() && position == pager.currentItem &&
            pager.scrollState == ViewPager2.SCROLL_STATE_IDLE
        ) settle(position)
    }

    override fun onPageScrollStateChanged(state: Int) {
        if (closed || clicking) return
        if (state == ViewPager2.SCROLL_STATE_DRAGGING) onDragStarted()
        if (ignoreAutomaticCallbacks()) return
        if (state == ViewPager2.SCROLL_STATE_IDLE) {
            settle(pager.currentItem)
            if (desired != null) beginClick()
        }
    }

    fun close() {
        closed = true
        pager.removeCallbacks(dispatchRequest)
        requestPosted = false
        desired = null
        clearMotion()
        targetId = null
    }

    private companion object {
        const val FIRST_FRAME_TIMEOUT_MS = 8_000L
        const val SHOW_LOADING_AFTER_MS = 80L
        const val READY_POLL_MS = 32L
    }
}
