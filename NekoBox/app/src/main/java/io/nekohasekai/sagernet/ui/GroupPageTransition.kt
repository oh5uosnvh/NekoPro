package io.nekohasekai.sagernet.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.os.SystemClock
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toDrawable
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.viewpager2.widget.ViewPager2
import io.nekohasekai.sagernet.R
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
    private var origin = -1
    private var motion: ValueAnimator? = null
    private var outgoing: BitmapDrawable? = null
    private var resumeInput: Boolean? = null
    private var loadDeadline = 0L
    private var waiting: Runnable? = null
    private var closed = false
    private var settledPosition = -1
    private var useLivePager = false
    private val clicking get() = targetId != null
    internal val isActive get() = clicking
    private val content get() = pager.getChildAt(0)

    // Multiple taps delivered before the next display frame have no visible intermediate
    // state. Resolve just the last ID before taking a snapshot or attaching a cold page.
    private var requestPosted = false
    private val dispatchRequest = Runnable {
        requestPosted = false
        val id = desired
        if (closed || ignoreAutomaticCallbacks() || id == null || id !in ids()) {
            desired = null
        } else if (!clicking) {
            if (pager.scrollState == ViewPager2.SCROLL_STATE_IDLE) beginClick()
        } else if (id == targetId) desired = null
        else if (motion == null) {
            if (outgoing != null) showIncoming(id)
            else if (useLivePager) {
                clearMotion()
                targetId = null
                beginClick()
            }
        }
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
        useLivePager = abs(target - origin) == 1
        resumeInput = pager.isUserInputEnabled
        pager.isUserInputEnabled = false
        tabs.manualCentering = true
        if (!useLivePager) outgoing = captureOutgoing()?.also { pager.overlay.add(it) }
        showIncoming(groupId)
    }

    private fun showIncoming(groupId: Long) {
        val target = ids().indexOf(groupId)
        if (target < 0) return
        desired = null
        targetId?.takeIf { it != groupId }?.let(releaseColdTail)
        targetId = groupId
        waiting?.let(pager::removeCallbacks)
        preparePage(groupId, !useLivePager)
        if (!useLivePager) {
            // Park the live view behind the outgoing overlay until its first cards have laid out.
            if (outgoing != null) content.translationX = direction(target) * pager.width.toFloat()
            pager.setCurrentItem(target, false)
        }
        if (!useLivePager && outgoing == null) {
            // If capture is unavailable, keep the immediate pager and tab changes paired.
            finish(target)
            return
        }
        loadDeadline = SystemClock.uptimeMillis() + FIRST_FRAME_TIMEOUT_MS
        waiting = Runnable { waitForIncoming(groupId, target) }.also { pager.postOnAnimation(it) }
    }

    private fun waitForIncoming(groupId: Long, target: Int) {
        waiting = null
        if (closed || targetId != groupId) return
        // The ready callback may precede a newer tap's dispatch in this frame.
        // Don't start an obsolete slide (and block retargeting for its duration).
        if (requestPosted && desired != null && desired != groupId) {
            waiting = Runnable { waitForIncoming(groupId, target) }.also { pager.postOnAnimation(it) }
            return
        }
        if (!isPageReady(groupId) || tabs.isLayoutRequested || (!useLivePager && pager.currentItem != target)) {
            if (SystemClock.uptimeMillis() >= loadDeadline) {
                // A genuinely stuck load must not snap to a blank target. The old
                // page remains selected; a later tap can retry it.
                if (pager.currentItem != origin) pager.setCurrentItem(origin, false)
                if (outgoing == null || !pager.isLayoutRequested) finish(origin)
                else waiting = Runnable { finish(origin) }.also { pager.postOnAnimation(it) }
            } else waiting = Runnable { waitForIncoming(groupId, target) }.also { pager.postOnAnimation(it) }
            return
        }
        if (origin == target) {
            finish(target)
            return
        }
        // clearMotion releases the tail after the slide (also on cancel/timeout).
        // Publishing more adapter batches here competes with every animation frame.
        if (useLivePager && (pager.width <= 0 || !pager.beginFakeDrag())) {
            pager.setCurrentItem(target, false)
            finish(target)
            return
        }
        val snapshot = outgoing
        val width = pager.width
        val height = pager.height
        val direction = direction(target)
        val startScroll = tabs.scrollX
        val endScroll = tabs.selectionScrollX(target)
        var lastDrag = 0f
        tabs.beginPageSelection(origin, target)
        motion = ValueAnimator.ofFloat(0f, 1f).also { animator ->
            animator.duration = SLIDE_MS
            animator.interpolator = FastOutSlowInInterpolator()
            animator.addUpdateListener {
                val progress = it.animatedValue as Float
                if (width != pager.width || height != pager.height) {
                    finish(target)
                    return@addUpdateListener
                }
                if (useLivePager) {
                    // The two hot pages are already attached. Move them natively,
                    // using the same fraction as the label instead of copying pixels.
                    val drag = -direction * width * progress
                    pager.fakeDragBy(drag - lastDrag)
                    lastDrag = drag
                } else if (snapshot != null) {
                    // Exactly one width apart; both edges share the same seam.
                    val drift = (-direction * width * progress).roundToInt()
                    snapshot.setBounds(drift, 0, width + drift, height)
                    content.translationX = (drift + direction * width).toFloat()
                    pager.invalidate()
                }
                tabs.scrollTo((startScroll + (endScroll - startScroll) * progress).roundToInt(), 0)
                tabs.renderPageSelection(progress)
            }
            animator.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = finish(target)
            })
        }
        motion?.start()
    }

    private fun direction(target: Int): Int =
        if ((target > origin) xor (pager.layoutDirection == View.LAYOUT_DIRECTION_RTL)) 1 else -1

    private fun finish(target: Int) {
        clearMotion()
        if (pager.currentItem != target || pager.scrollState != ViewPager2.SCROLL_STATE_IDLE)
            pager.setCurrentItem(target, false)
        // Always finalize a requested transition, including a timeout back to the origin.
        settledPosition = -1
        targetId = null
        settle(target)
        if (desired != null && !ignoreAutomaticCallbacks()) beginClick()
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
        targetId?.let(releaseColdTail)
        waiting?.let(pager::removeCallbacks)
        waiting = null
        motion?.let { it.removeAllListeners(); it.removeAllUpdateListeners(); it.cancel() }
        motion = null
        if (pager.isFakeDragging) pager.endFakeDrag()
        outgoing?.let { pager.overlay.remove(it) }
        outgoing = null
        content.translationX = 0f
        resumeInput?.let { pager.isUserInputEnabled = it }
        resumeInput = null
        tabs.manualCentering = false
    }

    private fun captureOutgoing(): BitmapDrawable? {
        val width = pager.width
        val height = pager.height
        if (width <= 0 || height <= 0) return null
        val scale = minOf(1.0, kotlin.math.sqrt(MAX_SNAPSHOT_PIXELS.toDouble() / (width.toLong() * height)))
        val bitmap = try {
            Bitmap.createBitmap((width * scale).toInt().coerceAtLeast(1),
                (height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        } catch (_: OutOfMemoryError) { return null }
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(ContextCompat.getColor(pager.context, R.color.surge_canvas))
            canvas.scale(bitmap.width.toFloat() / width, bitmap.height.toFloat() / height)
            pager.draw(canvas)
        } catch (_: RuntimeException) {
            // A hardware-only image cannot be captured by the software Canvas.
            // Preserve navigation without crashing or allocating a second screenshot.
            bitmap.recycle()
            return null
        }
        return bitmap.toDrawable(pager.resources).apply {
            setFilterBitmap(true)
            setBounds(0, 0, width, height)
        }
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
        const val SLIDE_MS = 400L
        const val FIRST_FRAME_TIMEOUT_MS = 8_000L
        const val MAX_SNAPSHOT_PIXELS = 1_250_000L
    }
}
