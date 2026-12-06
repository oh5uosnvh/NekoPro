package io.nekohasekai.sagernet.widget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import com.google.android.material.tabs.TabLayout
import io.nekohasekai.sagernet.R
import kotlin.math.roundToInt

/** One scrolling track with one indicator painted behind the tab labels. */
class GroupPillTabLayout @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = R.attr.tabStyle,
) : TabLayout(context, attrs, defStyleAttr) {
    var manualCentering = false
    internal var fillShortGroupRow = false
    internal var fadeAtDropdown = false
    internal var onGroupTap: ((Int) -> Unit)? = null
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
    private var stretchSwipe = false
    private var motionFraction = 1f
    private var selectionAnimator: ValueAnimator? = null

    internal fun settleSelection(position: Int) {
        stopSelectionAnimation()
        activeTab = getTabAt(position)
        swipeTab = null
        showSelectedLabel(activeTab)
        invalidate()
    }

    internal fun followSwipe(position: Int, offset: Float, stretch: Boolean = false) {
        stopSelectionAnimation()
        activeTab = getTabAt(position)
        swipeTab = if (offset > 0f) getTabAt(position + 1) else null
        swipeFraction = offset
        stretchSwipe = stretch
        showSelectedLabel(if (offset >= .5f) swipeTab ?: activeTab else activeTab)
        invalidate()
    }

    /** The configuration pager owns the clock; the Tools strip keeps its local animator. */
    internal fun beginPageSelection(from: Int, to: Int) {
        stopSelectionAnimation()
        activeTab = getTabAt(from)
        swipeTab = getTabAt(to)
        stretchSwipe = true
        renderPageSelection(0f)
    }

    internal fun renderPageSelection(progress: Float) {
        swipeFraction = progress
        showSelectedLabel(if (progress >= .5f) swipeTab ?: activeTab else activeTab)
        invalidate()
    }

    internal fun selectionScrollX(position: Int): Int {
        val view = getTabAt(position)?.view ?: return scrollX
        val row = getChildAt(0)
        val range = scrollRange()
        if (fillShortGroupRow && range > 0) {
            // End tabs align with the physical edge; only interior tabs try to center.
            val rtl = row.layoutDirection == LAYOUT_DIRECTION_RTL
            if (position == 0) return if (rtl) range else 0
            if (position == tabCount - 1) return if (rtl) 0 else range
        }
        val viewport = width - paddingLeft - paddingRight
        return (row.left - paddingLeft + view.left + (view.width - viewport) / 2f)
            .roundToInt().coerceIn(0, range)
    }

    internal fun scrollRange(): Int =
        (getChildAt(0).width - (width - paddingLeft - paddingRight)).coerceAtLeast(0)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val row = getChildAt(0) as? LinearLayout
        if (!fillShortGroupRow || row == null) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        // Keep Material from equalizing widths after we assign the real slots.
        if (tabGravity != GRAVITY_START) tabGravity = GRAVITY_START
        if (row.paddingLeft != 0 || row.paddingRight != 0) row.setPadding(0, row.paddingTop, 0, row.paddingBottom)
        val gravity = (if (row.childCount == 1) Gravity.CENTER_HORIZONTAL else Gravity.START) or Gravity.CENTER_VERTICAL
        row.gravity = gravity
        for (index in 0 until row.childCount) {
            val child = row.getChildAt(index)
            val params = child.layoutParams as LinearLayout.LayoutParams
            if (params.width == WRAP_CONTENT && params.weight == 0f) continue
            params.width = WRAP_CONTENT
            params.weight = 0f
            child.forceLayout()
            row.forceLayout()
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val viewport = measuredWidth - paddingLeft - paddingRight
        val used = (0 until row.childCount).sumOf { row.getChildAt(it).measuredWidth }
        if (row.childCount > 1 && used < viewport) {
            val spare = viewport - used
            for (index in 0 until row.childCount) {
                val child = row.getChildAt(index)
                (child.layoutParams as LinearLayout.LayoutParams).width = child.measuredWidth +
                    spare / row.childCount + if (index < spare % row.childCount) 1 else 0
                child.forceLayout()
            }
            row.forceLayout()
            row.measure(MeasureSpec.makeMeasureSpec(viewport, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(row.measuredHeight, MeasureSpec.EXACTLY))
        }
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
            interpolate(indicator, swipeEnd, swipeFraction, indicator, stretchSwipe)
        } else if (motionFraction < 1f) {
            interpolate(animationStart, indicator, motionFraction, indicator)
        }
        return true
    }

    private fun interpolate(start: RectF, end: RectF, fraction: Float, out: RectF, stretch: Boolean = false) {
        val rightward = end.centerX() > start.centerX()
        // The leading edge grows first and the trailing edge catches up. Cap the
        // extra width: distant taps should not fill the entire scrolling track.
        val envelope = if (stretch) 4f * fraction * (1f - fraction) else 0f
        val extra = minOf(start.height() * .40f, kotlin.math.abs(end.centerX() - start.centerX()) * .15f) * envelope
        fun mix(a: Float, b: Float) = a + (b - a) * fraction
        out.set(mix(start.left, end.left) - extra * if (rightward) .35f else .65f,
            mix(start.top, end.top), mix(start.right, end.right) + extra * if (rightward) .65f else .35f,
            mix(start.bottom, end.bottom))
    }

    override fun dispatchDraw(canvas: Canvas) {
        val row = getChildAt(0)
        if (tabCount == 0 || row.height <= 0 || width <= paddingLeft + paddingRight) {
            super.dispatchDraw(canvas)
            return
        }
        // The shell stays fixed while the real tabs scroll behind it.
        track.set((scrollX + paddingLeft).toFloat(), row.top.toFloat(),
            (scrollX + width - paddingRight).toFloat(), row.bottom.toFloat())
        val radius = track.height() / 2f
        paint.color = surface
        canvas.drawRoundRect(track, radius, radius, paint)

        val stripSave = canvas.save()
        path.rewind()
        path.addRoundRect(track, radius, radius, Path.Direction.CW)
        canvas.clipPath(path)
        if (indicatorBounds()) {
            paint.color = accent
            val selectionRadius = indicator.height() / 2f
            canvas.drawRoundRect(indicator, selectionRadius, selectionRadius, paint)
        }
        super.dispatchDraw(canvas)
        // Departing labels use viewport coordinates but share the shell's clip.
        drawLeavingPills?.let { draw ->
            val labelsSave = canvas.save()
            canvas.translate(scrollX.toFloat(), 0f)
            draw(canvas)
            canvas.restoreToCount(labelsSave)
        }
        canvas.restoreToCount(stripSave)
        if (fadeAtDropdown) drawDropdownEdge(canvas)
    }

    private fun drawDropdownEdge(canvas: Canvas) {
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val extent = resources.displayMetrics.density * 32f
        val remaining = if (rtl) scrollX else scrollRange() - scrollX
        if (remaining <= 0) return
        val strength = (remaining / extent).coerceIn(0f, 1f)
        val page = ContextCompat.getColor(context, R.color.surge_canvas)
        val edge = if (rtl) track.left else track.right
        val inner = edge + (if (rtl) extent else -extent).coerceIn(-track.width(), track.width())
        paint.shader = LinearGradient(inner, 0f, edge, 0f, page and 0x00FFFFFF,
            (page and 0x00FFFFFF) or ((strength * 255).roundToInt() shl 24), Shader.TileMode.CLAMP)
        canvas.drawRect(minOf(inner, edge), track.top, maxOf(inner, edge), track.bottom, paint)
        paint.shader = null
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
        // TabView.performClick selects itself after any OnClickListener. The pager,
        // not Material's private animator, must commit selection after the card slide.
        val request = onGroupTap
        if (updateIndicator && tab != null && request != null) {
            request(tab.position)
            return
        }
        // Preserve selected Tab metadata/callbacks, but do not launch a competing scroll animator.
        if (isViewportLocked && tab != null && tab.position == selectedTabPosition) return
        super.selectTab(tab, updateIndicator && !manualCentering && !isViewportLocked)
    }
}
