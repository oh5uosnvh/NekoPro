package io.nekohasekai.sagernet.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.view.View
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.viewpager2.widget.ViewPager2
import io.nekohasekai.sagernet.widget.GroupPillTabLayout
import kotlin.math.roundToInt

/**
 * Clicks retarget the single indicator immediately. The pager keeps its staged,
 * seam-free card slide, finishing the in-flight page before opening a queued one.
 * Manual swipes interpolate the same indicator using the pager's offset.
 */
internal class GroupPageTransition(
    private val pager: ViewPager2,
    private val tabs: GroupPillTabLayout,
    private val ids: () -> List<Long>,
    private val onSettled: (Int) -> Unit,
    private val ignoreAutomaticCallbacks: () -> Boolean,
    private val onDragStarted: () -> Unit = {},
    private val isReady: () -> Boolean = { true },
) : ViewPager2.OnPageChangeCallback() {
    private var desired: Long? = null
    private var slide: ValueAnimator? = null
    private var centre: ObjectAnimator? = null
    private var outgoing: BitmapDrawable? = null
    private var readyFrames = 0
    private var closed = false
    var clicking = false
        private set

    private fun contentLayer(): View? = pager.getChildAt(0)

    private fun resetCardLayer() {
        contentLayer()?.alpha = 1f
        contentLayer()?.translationX = 0f
    }

    private fun cancelSlide() {
        slide?.removeAllListeners(); slide?.removeAllUpdateListeners(); slide?.cancel(); slide = null
        outgoing?.let { pager.overlay.remove(it) }; outgoing = null
        resetCardLayer()
    }

    private fun cancelMotion() {
        centre?.cancel(); centre = null
        cancelSlide()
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
        readyFrames = 0
        centreTab(target) { startSelection(target) }
    }

    private fun startSelection(target: Int) {
        if (closed || !clicking) return
        val toRight = target > pager.currentItem
        val visualRight = toRight xor (pager.layoutDirection == View.LAYOUT_DIRECTION_RTL)
        beginCardSlide(target, visualRight)
    }

    private fun beginCardSlide(target: Int, toRight: Boolean) {
        val snapshot = captureOutgoing()
        if (snapshot == null) {
            // No bitmap (zero-size pager): hard-cut instead of risking a blank frame.
            pager.setCurrentItem(target, false)
            resetCardLayer()
            finishSelection(target)
            return
        }
        outgoing = snapshot.also { pager.overlay.add(it) }
        val content = contentLayer()
        // 1 → 3: group 1's cards travel right while group 3's cards enter from the left
        // edge moving right; mirror for the reverse. Full pager width, no alpha changes.
        val slideFrom = (if (toRight) -1f else 1f) * pager.width
        content?.translationX = slideFrom
        pager.setCurrentItem(target, false)
        readyFrames = 0
        waitForIncoming(target, content, slideFrom, toRight)
    }

    private fun waitForIncoming(target: Int, content: View?, slideFrom: Float, toRight: Boolean) {
        if (!clicking || closed) return
        if (!isReady() && ++readyFrames < 180) {
            pager.postOnAnimation { waitForIncoming(target, content, slideFrom, toRight) }
            return
        }
        val width = pager.width
        val height = pager.height
        val direction = if (toRight) 1 else -1
        slide = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = CARD_SLIDE_MS
            interpolator = FastOutSlowInInterpolator()
            addUpdateListener {
                val progress = it.animatedValue as Float
                // Rigid strip: the snapshot's trailing edge and the incoming page's
                // leading edge share the same seam coordinate at every frame.
                val drift = (direction * width * progress).roundToInt()
                outgoing?.setBounds(drift, 0, width + drift, height)
                content?.translationX = slideFrom + drift
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    slide = null
                    outgoing?.let { d -> pager.overlay.remove(d) }; outgoing = null
                    resetCardLayer()
                    finishSelection(target)
                }
            })
            start()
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

    private fun captureOutgoing(): BitmapDrawable? {
        if (pager.width <= 0 || pager.height <= 0) return null
        // At most one viewport snapshot. Skip the snapshot on very large windows.
        if (pager.width.toLong() * pager.height > 4_200_000L) return null
        val bitmap = try { Bitmap.createBitmap(pager.width, pager.height, Bitmap.Config.ARGB_8888) }
            catch (_: OutOfMemoryError) { return null }
        Canvas(bitmap).also { pager.draw(it) }
        return BitmapDrawable(pager.resources, bitmap).apply {
            setBounds(0, 0, pager.width, pager.height)
            alpha = 255
        }
    }

    private fun centreTab(position: Int, after: () -> Unit = {}) {
        tabs.manualCentering = true
        val tab = tabs.getTabAt(position)?.view
        if (tab == null || tabs.width == 0) { after(); return }
        val content = tabs.getChildAt(0)
        val max = (content.width - tabs.width).coerceAtLeast(0)
        val destination = (tab.left + tab.width / 2 - tabs.width / 2).coerceIn(0, max)
        centre?.cancel()
        centre = ObjectAnimator.ofInt(tabs, "scrollX", tabs.scrollX, destination).apply {
            duration = TAB_CENTRE_MS
            interpolator = FastOutSlowInInterpolator()
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) { centre = null; after() }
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
