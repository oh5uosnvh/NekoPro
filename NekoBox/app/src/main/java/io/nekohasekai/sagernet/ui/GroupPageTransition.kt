package io.nekohasekai.sagernet.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.viewpager2.widget.ViewPager2
import io.nekohasekai.sagernet.widget.GroupPillTabLayout

/**
 * Clicks retarget the indicator and request the new page without capturing a bitmap.
 * Manual swipes interpolate the same indicator using the pager's offset.
 */
internal class GroupPageTransition(
    private val pager: ViewPager2,
    private val tabs: GroupPillTabLayout,
    private val ids: () -> List<Long>,
    private val onSettled: (Int) -> Unit,
    private val ignoreAutomaticCallbacks: () -> Boolean,
    private val onDragStarted: () -> Unit = {},
) : ViewPager2.OnPageChangeCallback() {
    private var desired: Long? = null
    private var centre: ObjectAnimator? = null
    private var closed = false
    var clicking = false
        private set

    private fun cancelMotion() {
        centre?.removeAllListeners()
        centre?.cancel(); centre = null
    }

    fun request(groupId: Long) {
        val target = ids().indexOf(groupId)
        if (target < 0) return
        if (pager.scrollState != ViewPager2.SCROLL_STATE_DRAGGING) {
            tabs.animateSelection(target, CARD_SLIDE_MS)
        }
        desired = groupId
        if (!clicking && pager.scrollState != ViewPager2.SCROLL_STATE_DRAGGING) beginClick()
    }

    private fun beginClick() {
        val groupId = desired ?: return
        val target = ids().indexOf(groupId)
        if (target < 0) { desired = null; return }
        tabs.animateSelection(target, CARD_SLIDE_MS)
        desired = null
        if (target == pager.currentItem) {
            tabs.manualCentering = false
            return
        }
        clicking = true
        centreTab(target)
        pager.setCurrentItem(target, false)
        pager.postOnAnimation {
            if (!closed && clicking) finishSelection(target)
        }
    }


    private fun finishSelection(target: Int) {
        clicking = false
        val tab = tabs.getTabAt(target)
        if (tab != null && !tab.isSelected) tabs.selectTab(tab, false)
        for (position in 0 until tabs.tabCount) {
            tabs.getTabAt(position)?.view?.isSelected = position == target
        }
        tabs.manualCentering = false
        onSettled(target)
        if (desired != null) beginClick()
    }


    private fun centreTab(position: Int) {
        tabs.manualCentering = true
        val tab = tabs.getTabAt(position)?.view
        if (tab == null || tabs.width == 0) return
        val content = tabs.getChildAt(0)
        val max = (content.width - tabs.width).coerceAtLeast(0)
        val destination = (tab.left + tab.width / 2 - tabs.width / 2).coerceIn(0, max)
        cancelMotion()
        centre = ObjectAnimator.ofInt(tabs, "scrollX", tabs.scrollX, destination).apply {
            duration = TAB_CENTRE_MS
            interpolator = FastOutSlowInInterpolator()
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) { centre = null }
            })
            start()
        }
    }

    override fun onPageScrolled(position: Int, offset: Float, pixels: Int) {
        if (clicking || ignoreAutomaticCallbacks()) return
        tabs.followSwipe(position, offset)
    }

    override fun onPageSelected(position: Int) {
        if (!clicking && !ignoreAutomaticCallbacks() && position == pager.currentItem &&
            pager.scrollState == ViewPager2.SCROLL_STATE_IDLE
        ) {
            tabs.settleSelection(position)
            onSettled(position)
        }
    }

    override fun onPageScrollStateChanged(state: Int) {
        if (state == ViewPager2.SCROLL_STATE_DRAGGING) onDragStarted()
        if (ignoreAutomaticCallbacks()) return
        if (state == ViewPager2.SCROLL_STATE_DRAGGING) {
            tabs.manualCentering = false
            if (clicking) {
                clicking = false
                desired = null
                cancelMotion()
                tabs.settleSelection(pager.currentItem)
            }
        }
        if (state == ViewPager2.SCROLL_STATE_IDLE && !clicking) {
            onSettled(pager.currentItem)
            if (desired != null) beginClick() else tabs.settleSelection(pager.currentItem)
        }
    }

    fun close() {
        closed = true; desired = null; clicking = false; cancelMotion()
        tabs.manualCentering = false
    }

    private companion object {
        const val TAB_CENTRE_MS = 180L
        const val CARD_SLIDE_MS = 400L
    }
}
