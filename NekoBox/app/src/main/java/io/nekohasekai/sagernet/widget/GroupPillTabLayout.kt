package io.nekohasekai.sagernet.widget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import androidx.core.content.ContextCompat
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import com.google.android.material.tabs.TabLayout
import io.nekohasekai.sagernet.R

/** One scrolling track with one indicator painted behind the tab labels. */
class GroupPillTabLayout @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = R.attr.tabStyle,
) : TabLayout(context, attrs, defStyleAttr) {
    var manualCentering = false
    internal var drawLeavingPills: ((Canvas) -> Unit)? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val surface = ContextCompat.getColor(context, R.color.pre26_card_surface)
    private val accent = context.obtainStyledAttributes(intArrayOf(R.attr.colorMaterial300)).let {
        try { it.getColor(0, android.graphics.Color.BLACK) } finally { it.recycle() }
    }
    private val track = RectF()
    private val path = Path()
    private val indicator = RectF()
    private val swipeEnd = RectF()
    private val animationStart = RectF()
    private var activeTab: Tab? = null
    private var boldLabel: GroupTabPill? = null
    private var swipeTab: Tab? = null
    private var swipeFraction = 0f
    private var motionFraction = 1f
    private var selectionAnimator: ValueAnimator? = null

    internal fun settleSelection(position: Int) {
        stopSelectionAnimation()
        activeTab = getTabAt(position)
        swipeTab = null
        showSelectedLabel(activeTab)
        invalidate()
    }

    internal fun followSwipe(position: Int, offset: Float) {
        stopSelectionAnimation()
        activeTab = getTabAt(position)
        swipeTab = if (offset > 0f) getTabAt(position + 1) else null
        swipeFraction = offset
        showSelectedLabel(if (offset >= .5f) swipeTab ?: activeTab else activeTab)
        invalidate()
    }

    internal fun animateSelection(position: Int, duration: Long) {
        val target = getTabAt(position) ?: return
        if (target === activeTab && swipeTab == null) return
        val hasStart = indicatorBounds()
        if (hasStart) animationStart.set(indicator)
        settleSelection(position)
        if (!hasStart) return
        motionFraction = 0f
        selectionAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = duration
            interpolator = FastOutSlowInInterpolator()
            addUpdateListener {
                motionFraction = it.animatedFraction
                invalidate()
            }
            start()
        }
    }

    private fun stopSelectionAnimation() {
        selectionAnimator?.cancel()
        selectionAnimator = null
        motionFraction = 1f
    }

    private fun showSelectedLabel(tab: Tab?) {
        val label = tab?.customView as? GroupTabPill
        if (boldLabel === label) return
        boldLabel?.showSelected(false)
        label?.showSelected(true)
        boldLabel = label
    }

    private fun bounds(tab: Tab?, out: RectF): Boolean {
        val label = tab?.customView as? GroupTabPill ?: return false
        val view = tab.view
        val row = getChildAt(0)
        if (view.parent !== row || label.width <= 0 || label.height <= 0) return false
        val center = row.left + view.x + label.left + label.width / 2f
        val y = row.top + view.top + label.top + label.height / 2f
        val halfWidth = label.selectionWidth() / 2f
        // Fit the selected corners inside the outer capsule even at either end.
        val halfHeight = label.height / 2f
        out.set(center - halfWidth, y - halfHeight, center + halfWidth, y + halfHeight)
        return true
    }

    private fun indicatorBounds(): Boolean {
        if (!bounds(activeTab, indicator)) return false
        if (bounds(swipeTab, swipeEnd)) {
            interpolate(indicator, swipeEnd, swipeFraction, indicator)
        } else if (motionFraction < 1f) {
            interpolate(animationStart, indicator, motionFraction, indicator)
        }
        return true
    }

    private fun interpolate(start: RectF, end: RectF, fraction: Float, out: RectF) {
        fun mix(a: Float, b: Float) = a + (b - a) * fraction
        out.set(mix(start.left, end.left), mix(start.top, end.top),
            mix(start.right, end.right), mix(start.bottom, end.bottom))
    }

    override fun dispatchDraw(canvas: Canvas) {
        val row = getChildAt(0)
        val stripSave = canvas.save()
        if (tabCount > 0 && row.width > 0 && row.height > 0) {
            // Keep the outer capsule stationary when the labels overflow the viewport.
            val left = maxOf(row.left, scrollX + paddingLeft)
            val right = minOf(row.right, scrollX + width - paddingRight)
            track.set(left.toFloat(), row.top.toFloat(), right.toFloat(), row.bottom.toFloat())
            val radius = track.height() / 2f
            paint.color = surface
            canvas.drawRoundRect(track, radius, radius, paint)
            path.rewind()
            path.addRoundRect(track, radius, radius, Path.Direction.CW)
            canvas.clipPath(path)
            if (indicatorBounds()) {
                paint.color = accent
                val selectionRadius = indicator.height() / 2f
                canvas.drawRoundRect(indicator, selectionRadius, selectionRadius, paint)
            }
        }
        super.dispatchDraw(canvas)
        canvas.restoreToCount(stripSave)
        // Children are in strip coordinates. Ghosts use viewport coordinates so
        // they can still draw past the new strip edge after deleting the last tab.
        drawLeavingPills?.let { draw ->
            val save = canvas.save()
            canvas.translate(scrollX.toFloat(), 0f)
            canvas.clipRect(0, 0, width, height)
            draw(canvas)
            canvas.restoreToCount(save)
        }
    }

    override fun onDetachedFromWindow() {
        stopSelectionAnimation()
        super.onDetachedFromWindow()
    }

    // Separate from click centering: a tab rebuild must also reject animator/property
    // writes and HorizontalScrollView's computeScroll (which bypasses scrollTo).
    private var lockedScrollX: Int? = null
    internal val isViewportLocked get() = lockedScrollX != null

    internal fun lockViewport(scrollX: Int, position: Int) {
        lockedScrollX = scrollX
        stopScrollAnimations(position)
        restoreViewport()
    }

    internal fun restoreViewport() {
        lockedScrollX?.let { super.scrollTo(it, 0) }
    }

    /** Retarget after measuring the new strip, without starting another scroller. */
    internal fun updateLockedViewport(scrollX: Int) {
        lockedScrollX = scrollX
        restoreViewport()
    }

    internal fun unlockViewport() {
        if (lockedScrollX == null) return
        // Cancel again before releasing: callbacks during layout may have tried to
        // start a smooth scroll even though its frames were held by computeScroll.
        stopScrollAnimations(selectedTabPosition)
        restoreViewport()
        lockedScrollX = null
    }

    private fun stopScrollAnimations(position: Int) {
        if (position in 0 until tabCount) {
            // Reach Material directly even when a click owns manualCentering. Our
            // scrollTo override holds the snapshot while this cancels its animator.
            super.setScrollPosition(position, 0f, false, false)
        }
        // HorizontalScrollView's smoothScrollBy is final and its scroller private.
        // Two consecutive zero-distance calls enter its public abortAnimation path
        // (the second is inside ANIMATED_SCROLL_GAP), without reflection or a fling
        // that could transfer focus. The viewport lock also guards the first call.
        super.smoothScrollBy(0, 0)
        super.smoothScrollBy(0, 0)
    }

    override fun scrollTo(x: Int, y: Int) {
        if (lockedScrollX == null) super.scrollTo(x, y)
    }

    override fun computeScroll() {
        if (lockedScrollX == null) super.computeScroll()
    }

    override fun setScrollPosition(position: Int, offset: Float, updateSelectedText: Boolean) {
        if (!manualCentering && !isViewportLocked) super.setScrollPosition(position, offset, updateSelectedText)
    }
    override fun setScrollPosition(position: Int, offset: Float, updateSelectedText: Boolean,
                                   updateIndicator: Boolean) {
        if (!manualCentering && !isViewportLocked) super.setScrollPosition(position, offset, updateSelectedText, updateIndicator)
    }
    override fun selectTab(tab: Tab?, updateIndicator: Boolean) {
        // Preserve selected Tab metadata/callbacks, but do not launch a competing scroll animator.
        if (isViewportLocked && tab != null && tab.position == selectedTabPosition) return
        super.selectTab(tab, updateIndicator && !manualCentering && !isViewportLocked)
    }
}
